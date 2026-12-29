package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MonthlyOutlookTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2024, 2, 10)
    private fun expense(day: Int, cents: Long = 1000L) = Transaction(
        id = day.toLong(), amountCents = cents, type = TransactionType.EXPENSE, categoryId = 1,
        accountId = 1, merchant = "模拟", occurredAt = today.withDayOfMonth(day).atStartOfDay(zone).toInstant().toEpochMilli()
    )
    private val rows = listOf(expense(1), expense(5), expense(9))
    private fun analyze(items: List<Transaction> = rows, budget: Long = 8000L, asOf: LocalDate = today) =
        MonthlyOutlook.analyze(items, budget, asOf, zone)

    @Test fun leapMonthAndProjectedOverrun() {
        val value = analyze()
        assertEquals(8700L, value.projectedCents)
        assertEquals(3, value.activeDays)
        assertEquals(10, value.elapsedDays)
        assertEquals(29, value.monthDays)
        assertEquals(BudgetState.PROJECTED_OVER, value.state)
    }
    @Test fun restrictsDatesStatusesAndFlows() {
        val extra = listOf(expense(11), expense(2).copy(occurredAt = 0),
            expense(3).copy(status = RecordStatus.PENDING), expense(4).copy(type = TransactionType.TRANSFER),
            expense(6).copy(type = TransactionType.INCOME), expense(7, 250).copy(type = TransactionType.REFUND))
        val result = analyze(rows + extra)
        assertEquals(2750L, result.netCents)
        assertEquals(7975L, result.projectedCents)
        assertEquals(BudgetState.WITHIN, result.state)
    }
    @Test fun preventsEarlySparseAndClosedMonthPredictions() {
        assertNull(analyze(List(8) { expense(1) }).projectedCents)
        assertNull(analyze((1..5).map { expense(it) }, asOf = today.withDayOfMonth(6)).projectedCents)
        assertNull(analyze(asOf = today.withDayOfMonth(29)).projectedCents)
        assertEquals(BudgetState.UNSET, analyze(budget = 0).state)
    }
    @Test fun overLimitHasPriorityAndNegativeSpendIsSuppressed() {
        assertEquals(BudgetState.OVER, analyze(budget = 2999).state)
        assertEquals(BudgetState.REACHED, analyze(budget = 3000).state)
        val refunded = analyze(rows + expense(8, 4200).copy(type = TransactionType.REFUND))
        assertEquals(0L, refunded.netCents)
        assertNull(refunded.projectedCents)
    }
    @Test fun roundsInCentsAndDoesNotOverflow() {
        assertEquals(9L, analyze((1..3).map { expense(it, 1) }).projectedCents)
        assertNull(analyze(rows + expense(8, Long.MAX_VALUE)).projectedCents)
        assertEquals(Long.MAX_VALUE, analyze(rows + expense(8, Long.MAX_VALUE)).netCents)
    }
}
