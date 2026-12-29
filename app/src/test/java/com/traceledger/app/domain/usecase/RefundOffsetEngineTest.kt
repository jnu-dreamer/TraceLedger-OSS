package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefundOffsetEngineTest {

    private val baseTime = 1_726_725_600_000L

    private fun sampleExpense(
        id: Long,
        amountCents: Long,
        merchant: String,
        occurredAt: Long = baseTime - 86_400_000L,
        note: String = ""
    ) = Transaction(
        id = id,
        amountCents = amountCents,
        type = TransactionType.EXPENSE,
        categoryId = 1L,
        accountId = 2L,
        merchant = merchant,
        note = note,
        occurredAt = occurredAt
    )

    @Test
    fun `computeOffsetPlan returns FullCancel when refund equals or exceeds original`() {
        val original = sampleExpense(id = 1L, amountCents = 3670L, merchant = "麦当劳澄屿店")
        assertTrue(RefundOffsetEngine.computeOffsetPlan(original, 3670L) is RefundOffsetPlan.FullCancel)
        assertTrue(RefundOffsetEngine.computeOffsetPlan(original, 4120L) is RefundOffsetPlan.FullCancel)
    }

    @Test
    fun `computeOffsetPlan reduces amount and appends deduction note on partial refund`() {
        val original = sampleExpense(id = 1L, amountCents = 12_600L, merchant = "岛帆鲜食铺", note = "午餐备菜")
        val plan = RefundOffsetEngine.computeOffsetPlan(original, 3800L)
        assertTrue(plan is RefundOffsetPlan.PartialReduce)
        val partial = plan as RefundOffsetPlan.PartialReduce
        assertEquals(8800L, partial.remainingAmountCents)
        assertTrue(partial.updatedNote.contains("午餐备菜"))
        assertTrue(partial.updatedNote.contains("38.00"))
    }

    @Test
    fun `findBestOriginalExpense matches same merchant and exact amount first`() {
        val c1 = sampleExpense(id = 35L, amountCents = 2940L, merchant = "栖露茶坊", occurredAt = baseTime - 3_600_000L)
        val c2 = sampleExpense(id = 36L, amountCents = 2940L, merchant = "禾岚面包店 (霁穗大学店)", occurredAt = baseTime - 2L * 86_400_000L)
        val matched = RefundOffsetEngine.findBestOriginalExpense(
            refundAmountCents = 2940L,
            refundMerchant = "退款-禾岚面包店",
            refundOccurredAt = baseTime,
            candidates = listOf(c1, c2)
        )
        assertEquals(36L, matched?.id)
    }

    @Test
    fun `findBestOriginalExpense ignores expenses older than 30 days or smaller than refund`() {
        val tooOld = sampleExpense(id = 1L, amountCents = 5320L, merchant = "秋叶文具行", occurredAt = baseTime - 35L * 86_400_000L)
        val tooSmall = sampleExpense(id = 2L, amountCents = 3180L, merchant = "秋叶文具行", occurredAt = baseTime - 86_400_000L)
        val unmatched = RefundOffsetEngine.findBestOriginalExpense(
            refundAmountCents = 5320L,
            refundMerchant = "秋叶文具行",
            refundOccurredAt = baseTime,
            candidates = listOf(tooOld, tooSmall)
        )
        assertNull(unmatched)
    }
}
