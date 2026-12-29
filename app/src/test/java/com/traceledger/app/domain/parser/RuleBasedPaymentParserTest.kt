package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 防误记预过滤与多渠道正则规则解析引擎单元测试（覆盖微信/支付宝/云闪付/银行短信/退款/验证码噪声）。
 */
class RuleBasedPaymentParserTest {

    private val parser = RuleBasedPaymentParser()

    private fun alipay(content: String) = RawCaptureEvent(
        channel = CaptureChannel.NOTIFICATION, sourcePackage = "com.eg.android.AlipayGphone",
        title = "交易提醒", content = content, timestamp = 8500L
    )

    private fun meituan(content: String) = alipay(content).copy(
        sourcePackage = "com.sankuai.meituan", title = "订单提醒"
    )

    @Test
    fun pendingOrdersCannotBecomeExpensesAfterRemovingRewards() {
        for (event in listOf(
            alipay("你有一笔43.00元的待支付订单，立即领取7元优惠券。"),
            alipay("订单金额43元，尚未付款，领7元支付红包"),
            alipay("请在18分钟内支付43元").copy(title = "订单待支付"),
            meituan("原价126元，待支付金额94元"),
            meituan("实付金额94元，支付失败")
        )) {
            assertTrue(event.content, parser.parse(event) is ParseResult.FilteredNoise)
        }
    }

    @Test
    fun uncollectedAndFailedDebitsAreNotTransactions() {
        for (text in listOf(
            "你有一笔43.00元的支出，实际未扣款，领7元红包",
            "本次尚未扣费43元", "你有一笔43元的待扣款订单",
            "扣款43元失败，请重试", "订单金额43元，支付未完成",
            "你有一笔43元的订单，未成功扣款", "退款失败，原订单43元"
        )) {
            assertTrue(text, parser.parse(alipay(text)) is ParseResult.FilteredNoise)
        }
    }

    @Test
    fun spendingThresholdsAndRewardAmountsAloneAreNotPayments() {
        for (text in listOf(
            "支付满126元，立即领取7元优惠券。",
            "消费满126元可领32元支付红包", "满76元可用，领取7元支付红包",
            "原价126元，领32元支付红包", "领取最高32元支付红包"
        )) {
            assertTrue(text, parser.parse(alipay(text).copy(title = "支付宝")) !is ParseResult.Matched)
        }
    }

    @Test
    fun conditionalSpendAndInstantSavingsAreNotPaidAmounts() {
        for (text in listOf(
            "消费126元即可领32元支付红包", "支付满126元立减32元",
            "支付满126元减32元，领取7元红包", "下单支付76元可领取16元优惠券"
        )) {
            assertTrue(text, parser.parse(alipay(text)) is ParseResult.FilteredNoise)
        }
    }

    @Test
    fun processingAndPaymentRequestsDoNotConfirmADebit() {
        for (text in listOf(
            "本次交易未发生扣款，订单金额43元", "订单金额43元，支付处理中",
            "有一笔43元的订单，请尽快支付", "你有一笔43元的订单，扣款未成功"
        )) {
            assertTrue(text, parser.parse(alipay(text)) is ParseResult.FilteredNoise)
        }
    }

    @Test
    fun actualPaymentLabelWinsOverCloserPriceOrDiscount() {
        for (event in listOf(
            meituan("原价126.00元，实付金额94.00元"),
            meituan("原价126元，优惠32元，实付金额：￥94.00，余额518元"),
            meituan("订单金额126元，实际支付人民币94元，已省32元"),
            alipay("原价126元，实付金额为94元，领7元支付红包"),
            alipay("你有一笔126元的消费，优惠32元，实付金额94元")
        )) {
            val draft = (parser.parse(event) as ParseResult.Matched).draft
            assertEquals(event.content, 9400L, draft.amountCents)
            assertEquals(event.content, TransactionType.EXPENSE, draft.type)
            assertTrue(draft.rawEvidence.contains(event.content))
        }
    }

    @Test
    fun completedPaymentsSurviveOfferAndStatusFiltering() {
        for (text in listOf(
            "实际支付94元可领32元支付红包",
            "支付成功94元，领32元支付红包",
            "已支付94元，下一单支付满126元减32元",
            "已付款94元，另有一笔待付款订单"
        )) {
            val result = parser.parse(alipay(text))
            assertTrue(text, result is ParseResult.Matched)
            val draft = (result as ParseResult.Matched).draft
            assertEquals(text, TransactionType.EXPENSE, draft.type)
            assertEquals(text, 9400L, draft.amountCents)
        }
    }

    @Test
    fun completedRefundsAndReceiptsKeepTheirOwnAmounts() {
        for ((text, type) in listOf(
            "支付失败，已原路退回94元" to TransactionType.REFUND,
            "按原价94元退款成功" to TransactionType.REFUND,
            "退款成功94元，原订单实付金额126元" to TransactionType.REFUND,
            "收款到账94元，订单实付金额126元" to TransactionType.INCOME,
            "支付失败，已退回94元" to TransactionType.REFUND,
            "收款到账94元，另有一笔待支付订单" to TransactionType.INCOME
        )) {
            val result = parser.parse(alipay(text))
            assertTrue(text, result is ParseResult.Matched)
            val draft = (result as ParseResult.Matched).draft
            assertEquals(text, type, draft.type)
            assertEquals(text, 9400L, draft.amountCents)
        }
    }

    @Test fun actualExpenseWinsOverRewardAndEvidenceIsKept() {
        for (text in listOf(
            "你有一笔43.00元的支出，领7元小荷包支付红包。",
            "您有一笔 43.00 元的支出，领取518元支付红包。",
            "你有一笔43.00元的支出，立即领取7元优惠券。",
            "你有一笔43.00元的支出，余额674.00元",
            "你有一笔43.00元的支出,可领7元红包"
        )) {
            val bill = (parser.parse(alipay(text)) as ParseResult.Matched).draft
            assertEquals(text, 4300L, bill.amountCents)
            assertEquals(TransactionType.EXPENSE, bill.type)
            assertTrue(bill.rawEvidence.contains(text))
        }
    }

    @Test fun rewardAloneCannotPostAndRealRefundStillWins() {
        for (text in listOf("领7元小荷包支付红包。", "支付成功，领7元小荷包支付红包。",
            "验证码842715，你有一笔43.00元的支出，领7元红包", "你有一笔43.00元的支出失败，领7元红包")) {
            assertTrue(text, parser.parse(alipay(text)) !is ParseResult.Matched)
        }
        val refund = (parser.parse(alipay("你有一笔43.00元的退款，领7元支付红包。")) as ParseResult.Matched).draft
        assertEquals(4300L, refund.amountCents)
        assertEquals(TransactionType.REFUND, refund.type)
    }

    @Test
    fun parse_filtersVerificationCodesMarketingAndAggregatedNotifications() {
        val otp = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95555",
            content = "【招商银行】验证码395724，您正在进行快捷支付23.60元交易，请勿转发。",
            timestamp = 35200L
        )
        assertTrue(parser.parse(otp) is ParseResult.FilteredNoise)

        val coupon = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            title = "支付宝",
            content = "您领取的满47减8元满减券即将过期，记得用券消费！",
            timestamp = 38400L
        )
        assertTrue(parser.parse(coupon) is ParseResult.FilteredNoise)

        val collapsedWeChat = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            title = "微信支付",
            content = "[8条]微信支付：微信支付凭证",
            timestamp = 41600L
        )
        assertTrue(parser.parse(collapsedWeChat) is ParseResult.FilteredNoise)

        val balanceOnly = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95533",
            content = "您尾号4618账户当前余额为3478.00元。",
            timestamp = 44800L
        )
        assertTrue(parser.parse(balanceOnly) is ParseResult.FilteredNoise)
    }

    @Test
    fun parse_extractsWeChatMerchantAndInfersBeverageCategory() {
        val event = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            title = "微信支付",
            content = "已向霸王茶姬岚汀店付款23.60元",
            timestamp = 641300L
        )
        val res = parser.parse(event) as ParseResult.Matched
        assertEquals(2360L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("霸王茶姬岚汀店", res.draft.merchant)
        assertEquals("饮品", res.draft.suggestedCategoryName)
    }

    @Test
    fun parse_extractsBankSmsCardLast4AndExactCents() {
        val event = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95555",
            content = "您账户尾号6382于08月23日快捷支付人民币74.30元，查询可用额度请登录客户端。",
            timestamp = 647400L
        )
        val res = parser.parse(event) as ParseResult.Matched
        assertEquals(7430L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("6382", res.draft.cardLast4)
    }

    @Test
    fun parse_prioritizesRefundOverExpenseForAlipayAndWeChat() {
        val alipayRefund = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            title = "支付宝",
            content = "退款成功 31.70元 已原路退回至支付宝余额",
            timestamp = 653500L
        )
        val res = parser.parse(alipayRefund) as ParseResult.Matched
        assertEquals(3170L, res.draft.amountCents)
        assertEquals(TransactionType.REFUND, res.draft.type)
    }

    @Test
    fun parse_extractsUnionPayAndBankSalaryIncome() {
        val unionPay = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.unionpay",
            title = "云闪付",
            content = "尾号4618消费人民币62.00元",
            timestamp = 659600L
        )
        val upRes = parser.parse(unionPay) as ParseResult.Matched
        assertEquals(6200L, upRes.draft.amountCents)
        assertEquals("4618", upRes.draft.cardLast4)

        val salary = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95533",
            content = "您尾号4618储蓄卡代发津贴入账人民币685.00元。",
            timestamp = 665700L
        )
        val salRes = parser.parse(salary) as ParseResult.Matched
        assertEquals(68500L, salRes.draft.amountCents)
        assertEquals(TransactionType.INCOME, salRes.draft.type)
        assertEquals("4618", salRes.draft.cardLast4)
    }

    @Test
    fun parse_extractsAlipayZeroAmountAutoDebitNotification() {
        val zeroHelloRide = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            title = "交易提醒",
            content = "你在哈啰出行有一笔0.00元的免密/自动扣款支付，点击领取38个支付...",
            timestamp = 671800L
        )
        val res = parser.parse(zeroHelloRide) as ParseResult.Matched
        assertEquals(0L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("哈啰出行", res.draft.merchant)
        assertEquals("交通", res.draft.suggestedCategoryName)

        // 同秒「共享单车行程结束」提示不重复记账
        val rideEnd = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            title = "共享单车行程结束",
            content = "本次骑行17分46秒，订单总金额0元",
            timestamp = 677900L
        )
        assertTrue(parser.parse(rideEnd) is ParseResult.Unmatched)
    }

    @Test
    fun parse_extractsAlipayYouInMerchantPaidNotification() {
        val mealNotice = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            title = "交易提醒",
            content = "你在麦当劳澄屿店有一笔36.70元的消费",
            timestamp = 684000L
        )
        val res = parser.parse(mealNotice) as ParseResult.Matched
        assertEquals(3670L, res.draft.amountCents)
        assertEquals("麦当劳澄屿店", res.draft.merchant)
        assertEquals("餐饮", res.draft.suggestedCategoryName)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
    }

    @Test
    fun parse_extractsWeChatCollapsedDeductNotification() {
        val deducted = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            title = "微信支付",
            content = "[24条]微信支付: 已扣费¥7.00",
            timestamp = 690100L
        )
        val res = parser.parse(deducted) as ParseResult.Matched
        assertEquals(700L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)

        val paidCollapsed = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            title = "微信支付",
            content = "[7条]微信支付: 已支付¥23.60",
            timestamp = 696200L
        )
        val paidRes = parser.parse(paidCollapsed) as ParseResult.Matched
        assertEquals(2360L, paidRes.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, paidRes.draft.type)

        val weChatRefund = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            title = "微信支付",
            content = "微信支付: 商家已退款¥36.70",
            timestamp = 702300L
        )
        val refRes = parser.parse(weChatRefund) as ParseResult.Matched
        assertEquals(3670L, refRes.draft.amountCents)
        assertEquals(TransactionType.REFUND, refRes.draft.type)
    }

    @Test
    fun parse_semanticFallbackHandlesAmountBeforeVerb() {
        val reversed = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.eg.android.AlipayGphone",
            title = "支付宝",
            content = "67.30元已自动扣除",
            timestamp = 708400L
        )
        val res = parser.parse(reversed) as ParseResult.Matched
        assertEquals(6730L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("semantic_slot_fallback_v1", res.draft.ruleId)
    }

    @Test
    fun parse_semanticFallbackExtractsBankSmsWithoutWeilaoKeywordAndIgnoresBalance() {
        val abcSms = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95599",
            content = "【农业银行】您账号*9326于08月23日完成网银交易，支出人民币372.00元，当前余额为5829.00元。",
            timestamp = 714500L
        )
        val res = parser.parse(abcSms) as ParseResult.Matched
        assertEquals(37200L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("9326", res.draft.cardLast4)
        assertEquals("农业银行", res.draft.merchant)
    }

    @Test
    fun parse_semanticFallbackHandlesUnlistedBankOutOfOrderSms() {
        val jsBank = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95319",
            content = "【江苏银行】08月23日刷卡消费¥53.40，余额6124.90元",
            timestamp = 720600L
        )
        val res = parser.parse(jsBank) as ParseResult.Matched
        assertEquals(5340L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("江苏银行", res.draft.merchant)
    }

    @Test
    fun parse_semanticFallbackRejectsNormalWeChatFriendChat() {
        val chat = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION,
            sourcePackage = "com.tencent.mm",
            title = "祁栎",
            content = "我刚已付款87.60元给你",
            timestamp = 726700L
        )
        assertTrue(parser.parse(chat) is ParseResult.Unmatched)
    }

    @Test
    fun parse_semanticFallbackHandlesCrossBorderFreezeRmbSuffixAndDebitCardLast4() {
        val sms = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "我",
            content = "您的借记卡8146于0817发生全信息无卡消费交易，金额846日元，已冻结41.76人民币。",
            timestamp = 732800L
        )
        val res = parser.parse(sms) as ParseResult.Matched
        assertEquals(4176L, res.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("8146", res.draft.cardLast4)
        assertEquals("银行卡消费", res.draft.merchant)
        assertTrue(res.draft.note.contains("846日元"))
    }

    @Test
    fun parse_filtersBankMarketingReserveFundLoanAndBenefitAds() {
        val reserveFundAd = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95588",
            content = "【云帆银行】我行为您预留一笔246000元储备金，可用于日常消费，回TD退订。",
            timestamp = 738900L
        )
        assertTrue(parser.parse(reserveFundAd) is ParseResult.FilteredNoise)

        val benefitArrivalAd = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95555",
            content = "【招商银行】您的47元权益已到账，点击领取本周专享福利。",
            timestamp = 745000L
        )
        assertTrue(parser.parse(benefitArrivalAd) is ParseResult.FilteredNoise)

        val loanAd = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95599",
            content = "您有一笔172000元借款额度已审批，年利率4.7%，按需申请。",
            timestamp = 751100L
        )
        assertTrue(parser.parse(loanAd) is ParseResult.FilteredNoise)
    }

    @Test
    fun parse_extractsPureForeignCurrencyIcbcSmsAndBracketMerchantWithRawEvidence() {
        val icbcUsdSms = RawCaptureEvent(
            channel = CaptureChannel.SMS,
            sourcePackage = "com.oplus.mms",
            title = "95588",
            content = "您尾号5729信用卡08月23日16:47POS支出(消费FABLEX*LUNAPOD           WESTCOVE ZZ)34.87美元。【工商银行】",
            timestamp = 757200L
        )
        val fx = RuleBasedPaymentParser(rates = com.traceledger.app.core.common.RateLookup { _, _ ->
            com.traceledger.app.core.common.CurrencyQuote(
                "USD", java.time.LocalDate.of(2024, 8, 23), java.math.BigDecimal("7.16")
            )
        })
        val res = fx.parse(icbcUsdSms) as ParseResult.Matched
        assertEquals(TransactionType.EXPENSE, res.draft.type)
        assertEquals("5729", res.draft.cardLast4)
        assertEquals("FABLEX*LUNAPOD", res.draft.merchant)
        assertEquals(24967L, res.draft.amountCents) // 按测试汇率折算后四舍五入到分。
        assertEquals("工商银行", res.draft.paymentMethodHint)
        assertTrue(res.draft.note.contains("34.87美元"))
        assertTrue(res.draft.rawEvidence.contains("5729"))
        assertTrue(res.draft.rawEvidence.contains("FABLEX*LUNAPOD"))
    }
}
