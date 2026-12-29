package com.traceledger.app.domain.rules

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParseResult
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.parser.ReceiptOcrParser
import com.traceledger.app.domain.parser.RuleBasedPaymentParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 以解析器实际产生的商户、商品和抵扣说明验证捕获与历史流水的判断一致。 */
class ZeroFareRideRuleTest {
    private val enabled = ZeroFareRideRule(enabled = true)
    private val notification = RawCaptureEvent(
        CaptureChannel.NOTIFICATION, "com.eg.android.AlipayGphone", "交易提醒",
        "你在哈啰出行有一笔0.00元的免密/自动扣款支付，点击领取38个支付红包", 671800L
    )

    @Test
    fun alipayAutoDebitIsOptInAndHistoryIsReversible() = runTest {
        val draft = (RuleBasedPaymentParser().parse(notification) as ParseResult.Matched).draft
        val original = listOf(draft.asTransaction().copy(id = 1L), draft.asTransaction().copy(id = 2L, amountCents = 1L))
        assertFalse(ZeroFareRideRule().ignores(draft))
        assertTrue(enabled.ignores(draft))
        val visible = enabled.visible(original) { id ->
            assertEquals(1L, id)
            listOf(draft.trace(id))
        }
        assertEquals(listOf(2L), visible.map { it.id })
        val restored = ZeroFareRideRule().visible(original) { error("关闭时无需读取溯源") }
        assertEquals(listOf(1L, 2L), restored.map { it.id })
    }

    @Test
    fun ocrCardDeductionIsARideEvenWhenOrderPriceIsPositive() {
        val draft = checkNotNull(ReceiptOcrParser().parseOcrLines(listOf(
            "账单详情", "哈啰出行", "-0.00", "自动扣款成功", "骑行费用免密支付",
            "订单金额", "2.80", "哈啰骑行卡", "-2.80", "商品说明", "哈啰单车卡抵扣骑行费用"
        )))
        assertTrue(enabled.ignores(draft))
        assertTrue(enabled.ignores(draft.asTransaction()))
    }

    @Test
    fun explicitNonRideNotificationOverridesGenericZeroPaymentNote() = runTest {
        for (product in listOf("购买骑行月卡", "顺风车", "打车", "普通商品")) {
            val event = notification.copy(content = "你在哈啰出行有一笔0.00元的${product}支付")
            val draft = (RuleBasedPaymentParser().parse(event) as ParseResult.Matched).draft
            assertFalse(product, enabled.ignores(draft))
            val history = listOf(draft.asTransaction())
            assertEquals(product, history, enabled.visible(history) { listOf(draft.trace(it)) })
        }
    }

    @Test
    fun rideNamesAndCardUseMayAppearOnlyInTheProductField() {
        for (product in listOf("哈啰单车", "哈啰骑行", "青桔单车骑行", "美团单车骑行支付", "共享电单车骑行订单")) {
            val draft = expense("星渡商户", "$product · 0元全额抵扣")
            assertTrue(product, enabled.ignores(draft))
            assertTrue(product, enabled.ignores(draft.asTransaction()))
        }
    }

    @Test
    fun rideFeeWordsInsideCouponsOrMembershipsAreNotActualTrips() {
        for (product in listOf("单车骑行费抵扣券", "骑行费用优惠券", "骑行费月卡", "骑行费保险", "骑行卡抵扣券")) {
            assertFalse(product, enabled.ignores(expense("哈啰单车", product)))
        }
    }

    @Test
    fun recognizesDedicatedMerchantsAndRideProductsOnOtherPlatforms() {
        for ((merchant, note) in listOf(
            "哈啰单车" to "", "哈罗助力车" to "0元全额抵扣", "青桔单车" to "",
            "美团单车" to "月卡抵扣", "滴滴出行" to "青桔单车骑行订单",
            "美团湾畔商户" to "共享单车骑行费", "支付宝消费" to "哈啰单车卡抵扣骑行费用",
            "哈啰出行" to "原价 ¥2.80 · 哈啰骑行卡 -¥2.80", "霁穗校园出行" to "助力车骑行费"
        )) {
            val draft = expense(merchant, note)
            assertTrue("$merchant $note", enabled.ignores(draft))
            assertTrue("$merchant $note", enabled.ignores(draft.asTransaction()))
        }
    }

    @Test
    fun onlyExactZeroExpensesQualify() {
        val ride = expense("哈啰单车", "骑行费")
        for (cents in listOf(-1L, 1L, 180L, Long.MAX_VALUE)) {
            assertFalse(enabled.ignores(ride.copy(amountCents = cents)))
            assertFalse(enabled.ignores(ride.asTransaction().copy(amountCents = cents)))
        }
        for (type in listOf(TransactionType.INCOME, TransactionType.REFUND, TransactionType.TRANSFER)) {
            assertFalse(enabled.ignores(ride.copy(type = type)))
            assertFalse(enabled.ignores(ride.asTransaction().copy(type = type)))
        }
    }

    @Test
    fun keepsPassSalesOtherProductsAndAmbiguousTransport() {
        for ((merchant, note) in listOf(
            "哈啰单车" to "购买骑行月卡", "青桔单车" to "单车卡续费",
            "美团单车" to "骑行卡 28 天", "哈啰出行" to "哈啰单车月卡 · 0元全额抵扣",
            "哈啰出行" to "顺风车订单", "哈啰出行" to "打车免密支付", "哈啰出行" to "",
            "哈啰单车" to "押金", "哈啰单车" to "骑行费退款", "哈啰单车" to "转账",
            "峰帆骑行装备店" to "骑行服", "枫穗商城" to "共享单车坐垫", "哈啰便利店" to "免密支付",
            "地铁" to "免密/卡券 0 元实付", "美团" to "外卖 · 0元全额抵扣",
            "交通出行" to "免密支付", "晴禾便利店" to "骑行优惠券"
        )) {
            val draft = expense(merchant, note)
            assertFalse("$merchant $note", enabled.ignores(draft))
            assertFalse("$merchant $note", enabled.ignores(draft.asTransaction()))
        }
    }

    @Test
    fun categoryTagsAndPromotionalTextAreNotRideEvidence() {
        val draft = expense("晴禾便利店", "").copy(
            rawEvidence = "支付成功，可领取哈啰单车骑行费抵扣券", sanitizedSnippet = "哈啰单车骑行费明细"
        )
        assertFalse(enabled.ignores(draft))
        assertFalse(enabled.ignores(draft.asTransaction().copy(tagsCsv = "哈啰单车,骑行费")))
    }

    private fun expense(merchant: String, note: String) = ParsedDraft(
        0L, TransactionType.EXPENSE, merchant, "交通", note = note,
        sourceChannel = CaptureChannel.CSV_IMPORT, sourcePackage = "csv.import",
        ruleId = "test", occurredAt = 671800L, sanitizedSnippet = ""
    )

    private fun ParsedDraft.asTransaction() = Transaction(
        amountCents = amountCents, type = type, categoryId = 1L, accountId = 1L,
        merchant = merchant, note = note, occurredAt = occurredAt, sourceChannel = sourceChannel
    )

    private fun ParsedDraft.trace(id: Long) = CaptureTrace(
        transactionId = id, channel = sourceChannel, packageName = sourcePackage,
        sanitizedSnippet = sanitizedSnippet, capturedAt = occurredAt, ruleId = ruleId, rawEvidence = rawEvidence
    )
}
