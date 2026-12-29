package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * LedgerCalculator 财务聚合、退款冲抵、转账剔除与 Safe-to-Spend 单元测试。
 */
class LedgerCalculatorTest {

    @Test
    fun calculateMonthlySummary_excludesTransferAndOffsetsRefund() {
        val txs = listOf(
            Transaction(amountCents = 10_000L, type = TransactionType.EXPENSE, categoryId = 1L, accountId = 1L, merchant = "网购", occurredAt = 1L),
            Transaction(amountCents = 3_000L, type = TransactionType.REFUND, categoryId = 1L, accountId = 1L, merchant = "部分退款", occurredAt = 2L),
            Transaction(amountCents = 50_000L, type = TransactionType.TRANSFER, categoryId = 8L, accountId = 1L, targetAccountId = 2L, merchant = "内部转账", occurredAt = 3L),
            Transaction(amountCents = 20_000L, type = TransactionType.INCOME, categoryId = 7L, accountId = 2L, merchant = "津贴", occurredAt = 4L),
            // 待确认账单不应计入已确认汇总
            Transaction(amountCents = 9_999L, type = TransactionType.EXPENSE, categoryId = 1L, accountId = 1L, merchant = "待确认", occurredAt = 5L, status = RecordStatus.PENDING)
        )

        val summary = LedgerCalculator.calculateMonthlySummary(
            transactions = txs,
            monthlyBudgetCents = 37_000L,
            remainingDaysInMonth = 10
        )

        assertEquals(10_000L, summary.grossExpenseCents)
        assertEquals(10_000L, summary.averageExpenseCents)
        assertEquals(3_000L, summary.refundCents)
        assertEquals(7_000L, summary.netExpenseCents)
        assertEquals(20_000L, summary.incomeCents)
        assertEquals(13_000L, summary.balanceCents)
        // 剩余预算 37,000 - 7,000 = 30,000 分 / 10 天 = 3,000 分/天
        assertEquals(3_000L, summary.dailySafeToSpendCents)
    }

    @Test
    fun calculateMonthlySummary_clampsSafeToSpendAtZeroWhenOverBudget() {
        val txs = listOf(
            Transaction(amountCents = 50_000L, type = TransactionType.EXPENSE, categoryId = 1L, accountId = 1L, merchant = "超支测试", occurredAt = 1L)
        )

        val summary = LedgerCalculator.calculateMonthlySummary(
            transactions = txs,
            monthlyBudgetCents = 30_000L,
            remainingDaysInMonth = 0 // 边界测试：剩余 0 天不得除零崩溃
        )

        assertEquals(0L, summary.dailySafeToSpendCents)
        assertEquals(1.5f, summary.budgetUsedRatio, 0.001f)
    }

    @Test
    fun calculateExpenseBreakdown_sortsDescendingAndOffsetsCategoryRefund() {
        val categories = listOf(
            Category(id = 1L, name = "餐饮", type = TransactionType.EXPENSE, iconKey = "dining"),
            Category(id = 2L, name = "日用", type = TransactionType.EXPENSE, iconKey = "shopping")
        )
        val txs = listOf(
            Transaction(amountCents = 6_000L, type = TransactionType.EXPENSE, categoryId = 1L, accountId = 1L, merchant = "食堂", occurredAt = 1L),
            Transaction(amountCents = 5_000L, type = TransactionType.EXPENSE, categoryId = 2L, accountId = 1L, merchant = "京东", occurredAt = 2L),
            Transaction(amountCents = 1_000L, type = TransactionType.REFUND, categoryId = 2L, accountId = 1L, merchant = "京东退款", occurredAt = 3L)
        )

        val breakdown = LedgerCalculator.calculateExpenseBreakdown(txs, categories)
        assertEquals(2, breakdown.size)
        assertEquals("餐饮", breakdown[0].categoryName)
        assertEquals(6_000L, breakdown[0].totalCents)
        assertEquals(0.6f, breakdown[0].ratio, 0.001f)
        assertEquals("日用", breakdown[1].categoryName)
        assertEquals(4_000L, breakdown[1].totalCents)
        assertEquals(0.4f, breakdown[1].ratio, 0.001f)
    }

    @Test
    fun averageUsesPositiveConfirmedExpensesOnly() {
        val payment = Transaction(amountCents = 100, type = TransactionType.EXPENSE, categoryId = 1,
            accountId = 1, merchant = "样例", occurredAt = 1)
        val rows = listOf(payment, payment.copy(amountCents = 101), payment.copy(amountCents = 0),
            payment.copy(type = TransactionType.INCOME), payment.copy(type = TransactionType.REFUND))
        assertEquals(101L, LedgerCalculator.calculateMonthlySummary(rows, 500, 1).averageExpenseCents)
        assertEquals(null, LedgerCalculator.calculateMonthlySummary(emptyList(), 500, 1).averageExpenseCents)
    }

    @Test
    fun newestRefundFirstDoesNotInflateBreakdown() {
        val payment = Transaction(id = 10, amountCents = 1600, type = TransactionType.EXPENSE, categoryId = 1,
            accountId = 1, merchant = "样例食堂", occurredAt = 1)
        val refund = payment.copy(id = 11, amountCents = 250, type = TransactionType.REFUND, occurredAt = 2)
        val rows = listOf(refund, payment)
        val result = LedgerCalculator.calculateExpenseBreakdown(rows, emptyList())
        assertEquals(1350L, result.single().totalCents)
        assertEquals(result, LedgerCalculator.calculateExpenseBreakdown(rows.reversed(), emptyList()))
    }

    @Test
    fun refundsUseLinkedCategoryBeforeFallback() {
        val payment = Transaction(id = 10, amountCents = 1600, type = TransactionType.EXPENSE, categoryId = 1,
            accountId = 1, merchant = "样例食堂", occurredAt = 1)
        val refund = payment.copy(id = 11, amountCents = 250, type = TransactionType.REFUND, categoryId = 4,
            linkedTransactionId = 10)
        val rows = listOf(payment, refund)
        assertEquals(1350L, LedgerCalculator.calculateExpenseBreakdown(rows, emptyList()).single().totalCents)
    }

    @Test
    fun calculateNetWorthCents_includesCreditDebtAndSkipsArchivedAccounts() {
        val accounts = listOf(
            Account(id = 1L, name = "借记卡", type = AccountType.DEBIT_CARD, balanceCents = 100_000L),
            Account(id = 2L, name = "信用卡", type = AccountType.CREDIT_CARD, balanceCents = -25_000L),
            Account(id = 3L, name = "已归档旧卡", type = AccountType.DEBIT_CARD, balanceCents = 999_999L, isArchived = true)
        )

        assertEquals(75_000L, LedgerCalculator.calculateNetWorthCents(accounts))
    }
}
