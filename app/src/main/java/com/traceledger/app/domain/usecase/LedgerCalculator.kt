package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.CategoryBreakdown
import com.traceledger.app.domain.model.MonthlySummary
import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType

/**
 * 纯 Kotlin 财务聚合计算器（零 Android 依赖，便于高覆盖率 JVM 单元测试）。
 *
 * 业务规则：
 * 1. TRANSFER（账户间内部转账）绝不计入月度支出或收入；
 * 2. REFUND（退款/AA 回款）从当月总支出中抵扣，得出真实净支出 netExpenseCents；
 * 3. Safe-to-Spend（每日安全可用额度）= max(0, 预算余额) / 本月剩余天数。
 */
object LedgerCalculator {

    fun calculateMonthlySummary(
        transactions: List<Transaction>,
        monthlyBudgetCents: Long,
        remainingDaysInMonth: Int
    ): MonthlySummary {
        var grossExpense = 0L
        var expenseCount = 0L
        var refund = 0L
        var income = 0L

        for (tx in transactions) {
            if (tx.status != RecordStatus.CONFIRMED) continue
            when (tx.type) {
                TransactionType.EXPENSE -> {
                    grossExpense += tx.amountCents
                    if (tx.amountCents > 0L) expenseCount++
                }
                TransactionType.REFUND -> refund += tx.amountCents
                TransactionType.INCOME -> income += tx.amountCents
                TransactionType.TRANSFER -> Unit // 内部划转不计收支
            }
        }

        val netExpense = (grossExpense - refund).coerceAtLeast(0L)
        val balance = income - netExpense
        val usedRatio = if (monthlyBudgetCents > 0L) {
            (netExpense.toFloat() / monthlyBudgetCents.toFloat()).coerceIn(0f, 1.5f)
        } else {
            0f
        }
        val budgetRemaining = (monthlyBudgetCents - netExpense).coerceAtLeast(0L)
        val safeDays = remainingDaysInMonth.coerceAtLeast(1)
        val dailySafe = if (monthlyBudgetCents > 0L) budgetRemaining / safeDays else 0L

        return MonthlySummary(
            grossExpenseCents = grossExpense,
            refundCents = refund,
            netExpenseCents = netExpense,
            incomeCents = income,
            balanceCents = balance,
            budgetLimitCents = monthlyBudgetCents,
            budgetUsedRatio = usedRatio,
            dailySafeToSpendCents = dailySafe,
            // 笔均展示实际支付金额，只统计正支出。按分四舍五入，不用浮点。
            averageExpenseCents = if (expenseCount == 0L) null else grossExpense / expenseCount +
                (if (grossExpense % expenseCount * 2 >= expenseCount) 1L else 0L)
        )
    }

    /**
     * 按支出分类聚合占比（按金额降序排列）。时间复杂度 O(N + C log C)。
     */
    fun calculateExpenseBreakdown(
        transactions: List<Transaction>,
        categories: List<Category>
    ): List<CategoryBreakdown> {
        val catMap = categories.associateBy { it.id }
        val sums = linkedMapOf<Long, Long>()
        val payments = transactions.asSequence()
            .filter { it.type == TransactionType.EXPENSE && it.status == RecordStatus.CONFIRMED }
            .associateBy { it.id }
        // Room 通常按时间倒序返回，必须先汇总有符号金额，再处理分类净额下限。
        for (tx in transactions) {
            if (tx.status != RecordStatus.CONFIRMED) continue
            val category = when (tx.type) {
                TransactionType.EXPENSE -> tx.categoryId
                TransactionType.REFUND -> payments[tx.linkedTransactionId]?.categoryId ?: tx.categoryId
                else -> continue
            }
            val delta = if (tx.type == TransactionType.REFUND) -tx.amountCents else tx.amountCents
            sums[category] = (sums[category] ?: 0L) + delta
        }
        val totalExpense = sums.values.sumOf { it.coerceAtLeast(0L) }
        if (totalExpense <= 0L) return emptyList()

        return sums.entries
            .filter { it.value > 0L }
            .sortedByDescending { it.value }
            .map { (catId, amount) ->
                val cat = catMap[catId]
                CategoryBreakdown(
                    categoryId = catId,
                    categoryName = cat?.name ?: "未分类",
                    iconKey = cat?.iconKey ?: "shopping",
                    totalCents = amount,
                    ratio = amount.toFloat() / totalExpense.toFloat()
                )
            }
    }

    /**
     * 计算净资产（活跃账户余额之和；信用卡待还以负数余额表达）。
     */
    fun calculateNetWorthCents(accounts: List<Account>): Long =
        accounts.filter { !it.isArchived }.sumOf { it.balanceCents }
}
