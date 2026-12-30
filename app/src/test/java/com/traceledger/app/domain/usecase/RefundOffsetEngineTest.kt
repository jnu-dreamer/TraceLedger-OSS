package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.RecordStatus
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

    @Test
    fun refundPrefixPreservesShopNameBeforeBranchNormalization() {
        val other = sampleExpense(201, 2940, "北园文具店", baseTime - 30_000)
        val own = sampleExpense(202, 2940, "南园面包店（大学店）")
        for (name in listOf("退款-南园面包店", " 退回-南园面包店 ", "退款 南园面包店")) {
            val found = RefundOffsetEngine.findBestOriginalExpense(2940, name, baseTime, listOf(other, own))
            assertEquals(name, 202L, found?.id)
        }
    }

    @Test
    fun equalAmountAtAnotherMerchantDoesNotEraseAnExpense() {
        val other = sampleExpense(301, 2940, "南园文具店")
        assertNull(RefundOffsetEngine.findBestOriginalExpense(2940, "退款-南园面包店", baseTime, listOf(other)))
    }

    @Test
    fun unknownOrPlaceholderMerchantKeepsRefundSeparate() {
        val expense = sampleExpense(302, 1800, "饮品")
        for (name in listOf("", "退款-", "微信退款", "支付宝退款", "退回-微信消费")) {
            assertNull(RefundOffsetEngine.findBestOriginalExpense(1800, name, baseTime, listOf(expense)))
        }
    }

    @Test
    fun ambiguousSameShopPurchasesRequireManualReviewInEitherOrder() {
        val first = sampleExpense(401, 1800, "南园面包店")
        val next = sampleExpense(402, 1800, "南园面包店", baseTime - 45_000)
        for (orders in listOf(listOf(first, next), listOf(next, first))) {
            for (amount in listOf(1800L, 500L)) {
                assertNull(RefundOffsetEngine.findBestOriginalExpense(amount, "退回-南园面包店", baseTime, orders))
            }
        }
    }

    @Test
    fun exactPaymentWinsOverPartialCandidateAndUniquePartialStillMatches() {
        val large = sampleExpense(501, 2600, "东湖食堂", baseTime - 12_000)
        val original = sampleExpense(502, 1500, "东湖食堂")
        assertEquals(502L, RefundOffsetEngine.findBestOriginalExpense(
            1500, "退回-东湖食堂", baseTime, listOf(large, original)
        )?.id)
        assertEquals(501L, RefundOffsetEngine.findBestOriginalExpense(
            900, "退款-东湖食堂", baseTime, listOf(large)
        )?.id)
    }

    @Test
    fun pendingOrUnpostedOriginalMustNotBeCancelled() {
        val expense = sampleExpense(600, 1800, "青松书店")
        for (candidate in listOf(expense.copy(status = RecordStatus.PENDING), expense.copy(affectsBalance = false))) {
            assertNull(RefundOffsetEngine.findBestOriginalExpense(1800, "退款-青松书店", baseTime, listOf(candidate)))
        }
    }

    @Test
    fun explicitBranchCannotBeOffsetAgainstAnotherBranch() {
        val other = sampleExpense(601, 1800, "青松书店（北门店）")
        assertNull(RefundOffsetEngine.findBestOriginalExpense(
            1800, "退回-青松书店（南门店）", baseTime, listOf(other)
        ))
    }
}
