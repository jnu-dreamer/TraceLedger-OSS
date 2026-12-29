package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.TransactionType
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * 周期性固定账单与订阅调度器（纯 Kotlin，支持月末闰年自动对齐）。
 */
object RecurringBillScheduler {

    /**
     * 返回指定年月实际生效的扣款日（例如设为 31 号在 2 月自动对齐到 28/29 号）。
     */
    fun effectiveDayInMonth(dayOfMonth: Int, ym: YearMonth): Int =
        dayOfMonth.coerceIn(1, ym.lengthOfMonth())

    /**
     * 判断订阅项当前是否已到达扣款日且本月尚未入账。
     */
    fun isDueNow(bill: RecurringBill, today: LocalDate): Boolean {
        if (!bill.enabled) return false
        val currentYm = YearMonth.from(today)
        if (bill.lastPostedYm == currentYm.toString()) return false
        return today.dayOfMonth >= effectiveDayInMonth(bill.dayOfMonth, currentYm)
    }

    /**
     * 计算距离下一次扣款日还剩多少天（已到期待入账返回 0；本月已入账则计算到下月扣款日天数）。
     */
    fun daysUntilNextDue(bill: RecurringBill, today: LocalDate): Int {
        if (isDueNow(bill, today)) return 0
        val currentYm = YearMonth.from(today)
        val currentDueDate = currentYm.atDay(effectiveDayInMonth(bill.dayOfMonth, currentYm))
        if (bill.lastPostedYm != currentYm.toString() && !today.isAfter(currentDueDate)) {
            return ChronoUnit.DAYS.between(today, currentDueDate).toInt().coerceAtLeast(0)
        }
        val nextYm = currentYm.plusMonths(1)
        val nextDueDate = nextYm.atDay(effectiveDayInMonth(bill.dayOfMonth, nextYm))
        return ChronoUnit.DAYS.between(today, nextDueDate).toInt().coerceAtLeast(1)
    }

    /**
     * 汇总所有已启用的月固定刚性支出金额（分）。
     */
    fun monthlyFixedExpenseCents(bills: List<RecurringBill>): Long =
        bills.filter { it.enabled && it.type == TransactionType.EXPENSE }
            .sumOf { it.amountCents }
}
