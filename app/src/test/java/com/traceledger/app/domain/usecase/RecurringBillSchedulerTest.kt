package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class RecurringBillSchedulerTest {

    @Test
    fun `effectiveDayInMonth clamps day 31 to february length`() {
        assertEquals(28, RecurringBillScheduler.effectiveDayInMonth(31, YearMonth.of(2025, 2)))
        assertEquals(29, RecurringBillScheduler.effectiveDayInMonth(31, YearMonth.of(2024, 2)))
        assertEquals(30, RecurringBillScheduler.effectiveDayInMonth(31, YearMonth.of(2026, 4)))
    }

    @Test
    fun `isDueNow and daysUntilNextDue handle posted and unposted states`() {
        val bill = RecurringBill(
            id = 1L,
            name = "校园网月租",
            amountCents = 3000L,
            type = TransactionType.EXPENSE,
            categoryId = 6L,
            accountId = 2L,
            dayOfMonth = 10,
            lastPostedYm = "",
            enabled = true,
            createdAt = 1L
        )

        assertTrue(RecurringBillScheduler.isDueNow(bill, LocalDate.of(2026, 12, 10)))
        assertEquals(0, RecurringBillScheduler.daysUntilNextDue(bill, LocalDate.of(2026, 12, 10)))

        val posted = bill.copy(lastPostedYm = "2026-12")
        assertFalse(RecurringBillScheduler.isDueNow(posted, LocalDate.of(2026, 12, 10)))
        assertEquals(31, RecurringBillScheduler.daysUntilNextDue(posted, LocalDate.of(2026, 12, 10)))

        assertEquals(5, RecurringBillScheduler.daysUntilNextDue(bill, LocalDate.of(2026, 12, 5)))
    }

    @Test
    fun `monthlyFixedExpenseCents counts enabled expenses only`() {
        val bills = listOf(
            RecurringBill(1L, "校园网", 3000L, TransactionType.EXPENSE, 6L, 1L, 10, enabled = true, createdAt = 1L),
            RecurringBill(2L, "视频会员", 1500L, TransactionType.EXPENSE, 4L, 1L, 18, enabled = false, createdAt = 1L),
            RecurringBill(3L, "兼职补贴", 50000L, TransactionType.INCOME, 7L, 1L, 28, enabled = true, createdAt = 1L)
        )
        assertEquals(3000L, RecurringBillScheduler.monthlyFixedExpenseCents(bills))
    }
}
