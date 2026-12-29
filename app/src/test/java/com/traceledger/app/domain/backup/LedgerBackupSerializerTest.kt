package com.traceledger.app.domain.backup

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class LedgerBackupSerializerTest {

    @Test
    fun `encodeJson and decodeJson roundtrip preserves all tables`() {
        val payload = LedgerBackupPayload(
            schemaVersion = 1,
            exportedAt = 1765334400000L,
            accounts = listOf(
                Account(id = 1L, name = "微信零钱", type = AccountType.WECHAT, balanceCents = 86500L).toBackupDto()
            ),
            categories = listOf(
                Category(id = 2L, name = "饮品", type = TransactionType.EXPENSE, iconKey = "coffee").toBackupDto()
            ),
            budgets = listOf(BackupBudgetDto(id = 1L, categoryId = null, limitCents = 300000L)),
            transactions = listOf(
                Transaction(
                    id = 10L,
                    amountCents = 1850L,
                    type = TransactionType.EXPENSE,
                    categoryId = 2L,
                    accountId = 1L,
                    merchant = "霸王茶姬",
                    tagsCsv = "待报销",
                    occurredAt = 1765334400000L,
                    sourceChannel = CaptureChannel.NOTIFICATION,
                    affectsBalance = false
                ).toBackupDto()
            ),
            captureTraces = listOf(
                CaptureTrace(
                    id = 5L,
                    transactionId = 10L,
                    channel = CaptureChannel.NOTIFICATION,
                    packageName = "com.tencent.mm",
                    sanitizedSnippet = "实付 18.50",
                    capturedAt = 1765334400000L,
                    ruleId = "wx_1",
                    rawEvidence = "【工商银行】尾号4359支出19.99美元"
                ).toBackupDto()
            ),
            merchantRules = listOf(
                MerchantRule(id = 1L, merchantKeyword = "霸王茶姬", categoryId = 2L, hitCount = 3, updatedAt = 1765334400000L).toBackupDto()
            ),
            recurringBills = listOf(
                RecurringBill(
                    id = 1L,
                    name = "校园网",
                    amountCents = 3000L,
                    categoryId = 2L,
                    accountId = 1L,
                    dayOfMonth = 10,
                    createdAt = 1765334400000L
                ).toBackupDto()
            )
        )

        val json = LedgerBackupSerializer.encodeJson(payload)
        val decoded = LedgerBackupSerializer.decodeJson(json).getOrThrow()

        assertEquals(payload.accounts.size, decoded.accounts.size)
        assertEquals("霸王茶姬", decoded.transactions.first().merchant)
        assertEquals("待报销", decoded.transactions.first().tagsCsv)
        assertEquals(false, decoded.transactions.first().affectsBalance)
        assertEquals("【工商银行】尾号4359支出19.99美元", decoded.captureTraces.first().rawEvidence)
        assertEquals("霸王茶姬", decoded.merchantRules.first().merchantKeyword)
        assertEquals("校园网", decoded.recurringBills.first().name)
    }

    @Test
    fun `decodeJson rejects invalid json or corrupted enum`() {
        assertTrue(LedgerBackupSerializer.decodeJson("").isFailure)
        assertTrue(LedgerBackupSerializer.decodeJson("{not-json").isFailure)
        val badEnum = """{"schemaVersion":1,"exportedAt":1,"accounts":[{"id":1,"name":"A","type":"BAD_TYPE","balanceCents":0}]}"""
        assertTrue(LedgerBackupSerializer.decodeJson(badEnum).isFailure)
    }

    @Test
    fun `exportTransactionsCsv starts with UTF8 BOM and escapes commas and quotes`() {
        val accounts = listOf(Account(id = 1L, name = "微信零钱", type = AccountType.WECHAT, balanceCents = 100L))
        val categories = listOf(Category(id = 1L, name = "餐饮", type = TransactionType.EXPENSE, iconKey = "dining"))
        val txs = listOf(
            Transaction(
                id = 1L,
                amountCents = 1850L,
                type = TransactionType.EXPENSE,
                categoryId = 1L,
                accountId = 1L,
                merchant = "测试,商户\"一号\"",
                note = "加冰\n少糖",
                tagsCsv = "待报销",
                occurredAt = 1765334400000L
            )
        )

        val csv = LedgerBackupSerializer.exportTransactionsCsv(txs, accounts, categories, ZoneId.of("Asia/Shanghai"))
        assertTrue(csv.startsWith("\uFEFF日期时间,类型,商户,分类,金额(元),账户,标签,备注,来源"))
        assertTrue(csv.contains("\"测试,商户\"\"一号\"\"\""))
        assertTrue(csv.contains("18.50"))
    }
}
