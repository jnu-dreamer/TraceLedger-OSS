package com.traceledger.app.domain.dedup

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨通道 ±90 秒滑动时间窗去重合并器边界单元测试。
 * 验证：跨通道合并互补字段、超出时间窗不合并、同通道连续两笔同价消费不误合并、方向不同不合并。
 */
class CrossChannelDeduplicatorTest {

    private val deduplicator = CrossChannelDeduplicator(windowMillis = 90_000L)

    private val sampleAccounts = listOf(
        Account(id = 1L, name = "微信零钱", type = AccountType.WECHAT),
        Account(id = 3L, name = "招商银行信用卡", type = AccountType.CREDIT_CARD, cardLast4 = "6382")
    )

    @Test
    fun evaluate_mergesWeChatNotificationAndBankSmsWithinWindowAndEnrichesAccount() {
        val existingWeChat = Transaction(
            id = 721L,
            amountCents = 2360L,
            type = TransactionType.EXPENSE,
            categoryId = 2L,
            accountId = 1L,
            merchant = "霸王茶姬岚汀店",
            occurredAt = 4125000L,
            sourceChannel = CaptureChannel.NOTIFICATION
        )

        val incomingBankSms = ParsedDraft(
            amountCents = 2360L,
            type = TransactionType.EXPENSE,
            merchant = "银行卡消费",
            suggestedCategoryName = "日用",
            cardLast4 = "6382",
            sourceChannel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            ruleId = "bank_sms_expense_v1",
            occurredAt = 4128000L, // +3s
            sanitizedSnippet = "银行短信 尾号6382"
        )

        val decision = deduplicator.evaluate(incomingBankSms, listOf(existingWeChat), sampleAccounts)
        assertTrue(decision is MergeDecision.MergeIntoExisting)
        val merged = decision as MergeDecision.MergeIntoExisting
        assertEquals(721L, merged.existingTransactionId)
        // 用短信卡尾匹配账户，同时保留支付通知中的具体商户。
        assertEquals("霸王茶姬岚汀店", merged.mergedMerchant)
        assertEquals(3L, merged.mergedAccountId)
        assertEquals(0.98f, merged.confidence, 0.001f)
    }

    @Test
    fun evaluate_enrichesGenericBankRecordWhenMerchantNotificationArrivesSecond() {
        val existingBankSms = Transaction(
            id = 722L,
            amountCents = 2790L,
            type = TransactionType.EXPENSE,
            categoryId = 4L,
            accountId = 3L,
            merchant = "银行卡消费",
            occurredAt = 4572000L,
            sourceChannel = CaptureChannel.SMS
        )

        val incomingWeChat = ParsedDraft(
            amountCents = 2790L,
            type = TransactionType.EXPENSE,
            merchant = "瑞幸咖啡微帆店",
            suggestedCategoryName = "饮品",
            cardLast4 = null,
            sourceChannel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            ruleId = "wechat_merchant_pay_v1",
            occurredAt = 4587000L, // +15s
            sanitizedSnippet = "微信通知 瑞幸咖啡微帆店"
        )

        val decision = deduplicator.evaluate(incomingWeChat, listOf(existingBankSms), sampleAccounts)
        val merged = decision as MergeDecision.MergeIntoExisting
        assertEquals("瑞幸咖啡微帆店", merged.mergedMerchant)
        assertEquals(3L, merged.mergedAccountId)
        assertEquals(0.95f, merged.confidence, 0.001f)
    }

    @Test
    fun evaluate_doesNotFalseMergeConsecutiveSameChannelPurchases() {
        // 同一售水机连续两次扫码购买，即使金额一致也应保留两笔。
        val firstWater = Transaction(
            id = 723L,
            amountCents = 400L,
            type = TransactionType.EXPENSE,
            categoryId = 2L,
            accountId = 2L,
            merchant = "栖岛售水机",
            occurredAt = 4852000L,
            sourceChannel = CaptureChannel.NOTIFICATION
        )

        val secondWater = ParsedDraft(
            amountCents = 400L,
            type = TransactionType.EXPENSE,
            merchant = "栖岛售水机",
            suggestedCategoryName = "饮品",
            sourceChannel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            ruleId = "alipay_merchant_pay_v1",
            occurredAt = 4860000L,
            sanitizedSnippet = "支付宝 4.00"
        )

        val decision = deduplicator.evaluate(secondWater, listOf(firstWater), sampleAccounts)
        assertEquals(MergeDecision.CreateNew, decision)
    }

    @Test
    fun evaluate_doesNotMergeOutside90SecondWindowOrOppositeDirection() {
        val oldTx = Transaction(
            id = 724L,
            amountCents = 2360L,
            type = TransactionType.EXPENSE,
            categoryId = 2L,
            accountId = 1L,
            merchant = "栖露茶坊",
            occurredAt = 5253000L,
            sourceChannel = CaptureChannel.NOTIFICATION
        )

        val lateSms = ParsedDraft(
            amountCents = 2360L,
            type = TransactionType.EXPENSE,
            merchant = "银行卡消费",
            suggestedCategoryName = "日用",
            cardLast4 = "6382",
            sourceChannel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            ruleId = "bank_sms_expense_v1",
            occurredAt = 5344000L, // +91s 超出 90s 窗口
            sanitizedSnippet = "逾窗短信"
        )
        assertEquals(MergeDecision.CreateNew, deduplicator.evaluate(lateSms, listOf(oldTx), sampleAccounts))

        val refundSms = lateSms.copy(type = TransactionType.REFUND, occurredAt = 5258000L)
        assertEquals(MergeDecision.CreateNew, deduplicator.evaluate(refundSms, listOf(oldTx), sampleAccounts))
    }

    @Test
    fun matchForImport_mergesCsvImportIntoExistingSmsAndEnrichesMerchantAndFingerprint() {
        val existingSms = Transaction(
            id = 725L,
            amountCents = 3670L,
            type = TransactionType.EXPENSE,
            categoryId = 4L,
            accountId = 3L,
            merchant = "银行卡消费",
            occurredAt = 5749000L,
            sourceChannel = CaptureChannel.SMS
        )
        val csvDraft = ParsedDraft(
            amountCents = 3670L,
            type = TransactionType.EXPENSE,
            merchant = "麦当劳澄屿店",
            suggestedCategoryName = "餐饮",
            dedupFingerprint = "wx:7386",
            sourceChannel = CaptureChannel.CSV_IMPORT,
            sourcePackage = "com.tencent.mm",
            ruleId = "csv_wechat_v2",
            occurredAt = 5769000L,
            sanitizedSnippet = "微信导入 麦当劳澄屿店"
        )

        val decision = deduplicator.matchForImport(csvDraft, listOf(existingSms), sampleAccounts)
        assertTrue(decision is ImportMatchDecision.MergeIntoExisting)
        val merged = decision as ImportMatchDecision.MergeIntoExisting
        assertEquals(725L, merged.existingTransactionId)
        assertEquals("麦当劳澄屿店", merged.mergedMerchant)
        assertEquals("wx:7386", merged.mergedFingerprint)
    }

    @Test
    fun matchForImport_skipsOnlySameOrderId() {
        val existingCsv = Transaction(
            id = 726L,
            amountCents = 2360L,
            type = TransactionType.EXPENSE,
            categoryId = 2L,
            accountId = 1L,
            merchant = "栖露茶坊",
            dedupFingerprint = "wx:mew604",
            occurredAt = 6285000L,
            sourceChannel = CaptureChannel.CSV_IMPORT
        )
        val sameFp = ParsedDraft(
            amountCents = 2360L,
            type = TransactionType.EXPENSE,
            merchant = "栖露茶坊",
            suggestedCategoryName = "饮品",
            dedupFingerprint = "wx:mew604",
            sourceChannel = CaptureChannel.CSV_IMPORT,
            sourcePackage = "com.tencent.mm",
            ruleId = "csv_wechat_v2",
            occurredAt = 6285000L,
            sanitizedSnippet = "再次导入"
        )
        assertTrue(deduplicator.matchForImport(sameFp, listOf(existingCsv), sampleAccounts) is ImportMatchDecision.ExactDuplicate)

        val sameChannel = sameFp.copy(dedupFingerprint = "wx:birch", occurredAt = 6305000L)
        assertEquals(ImportMatchDecision.CreateNew, deduplicator.matchForImport(sameChannel, listOf(existingCsv), sampleAccounts))
    }

    @Test
    fun matchForImport_mergesHistoricalSmsIntoExistingAlipayBillAndPreservesForeignNote() {
        val accountsWithDebitCard = sampleAccounts + Account(
            id = 5L,
            name = "借记卡",
            type = AccountType.DEBIT_CARD,
            cardLast4 = "8146"
        )
        val existingAlipay = Transaction(
            id = 727L,
            amountCents = 4176L,
            type = TransactionType.EXPENSE,
            categoryId = 4L,
            accountId = 1L,
            merchant = "MIRLUX便利店",
            note = "境外扫码支付",
            dedupFingerprint = "ali:kp843",
            occurredAt = 6583000L,
            sourceChannel = CaptureChannel.CSV_IMPORT
        )
        val smsDraft = ParsedDraft(
            amountCents = 4176L,
            type = TransactionType.EXPENSE,
            merchant = "银行卡消费",
            suggestedCategoryName = "日用",
            cardLast4 = "8146",
            note = "外币原额 846日元",
            dedupFingerprint = "sms:47_826364",
            sourceChannel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            ruleId = "semantic_slot_fallback_v1",
            occurredAt = 6588000L,
            sanitizedSnippet = "银行短信 41.76"
        )

        val decision = deduplicator.matchForImport(smsDraft, listOf(existingAlipay), accountsWithDebitCard)
        assertTrue(decision is ImportMatchDecision.MergeIntoExisting)
        val merged = decision as ImportMatchDecision.MergeIntoExisting
        assertEquals(727L, merged.existingTransactionId)
        assertEquals("MIRLUX便利店", merged.mergedMerchant)
        assertEquals(5L, merged.mergedAccountId)
        assertTrue(merged.mergedNote.contains("境外扫码支付"))
        assertTrue(merged.mergedNote.contains("846日元"))
        assertEquals("ali:kp843", merged.mergedFingerprint)
    }

    @Test
    fun planExistingCrossChannelMerges_pairsDifferentChannelsAndSkipsSameChannel() {
        val txs = listOf(
            // 跨渠道重复对（SMS + CSV_IMPORT，30 秒内同金额）：应合并
            Transaction(
                id = 728L,
                amountCents = 5400L,
                type = TransactionType.EXPENSE,
                categoryId = 1L,
                accountId = 3L,
                merchant = "银行卡消费",
                occurredAt = 93850000L,
                sourceChannel = CaptureChannel.SMS
            ),
            Transaction(
                id = 729L,
                amountCents = 5400L,
                type = TransactionType.EXPENSE,
                categoryId = 1L,
                accountId = 1L,
                merchant = "穗禾坊",
                dedupFingerprint = "wx:bay8",
                occurredAt = 93880000L,
                sourceChannel = CaptureChannel.CSV_IMPORT
            ),
            // 同通道连续两笔（10 秒内买两瓶水）：绝不误合并
            Transaction(
                id = 730L,
                amountCents = 400L,
                type = TransactionType.EXPENSE,
                categoryId = 2L,
                accountId = 1L,
                merchant = "栖岛售水机",
                occurredAt = 94850000L,
                sourceChannel = CaptureChannel.NOTIFICATION
            ),
            Transaction(
                id = 731L,
                amountCents = 400L,
                type = TransactionType.EXPENSE,
                categoryId = 2L,
                accountId = 1L,
                merchant = "栖岛售水机",
                occurredAt = 94860000L,
                sourceChannel = CaptureChannel.NOTIFICATION
            )
        )

        val plans = deduplicator.planExistingCrossChannelMerges(txs, sampleAccounts)
        assertEquals(1, plans.size)
        assertEquals(729L, plans[0].keeperId)
        assertEquals(728L, plans[0].absorbedId)
        assertEquals("穗禾坊", plans[0].mergedMerchant)
        assertEquals(3L, plans[0].mergedAccountId)
        assertEquals("wx:bay8", plans[0].mergedFingerprint)
    }
}
