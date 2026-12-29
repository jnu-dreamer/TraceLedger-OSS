package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class BudgetState { UNSET, WITHIN, PROJECTED_OVER, REACHED, OVER }

/** 当月已确认交易的本地统计，不持久化推算值。 */
data class MonthlyOutlook(
    val activeDays: Int, val netCents: Long, val projectedCents: Long?, val state: BudgetState,
    val elapsedDays: Int, val monthDays: Int
) {
    companion object {
        /** 按月内已过自然日线性外推，至少 7 天且 3 个支付日，末日和负净额不预测。 */
        fun analyze(rows: List<Transaction>, budget: Long, today: LocalDate, zone: ZoneId): MonthlyOutlook {
            val days = mutableSetOf<Int>()
            val start = today.withDayOfMonth(1)
            var net = BigInteger.ZERO
            for (row in rows) {
                if (row.status != RecordStatus.CONFIRMED || row.amountCents <= 0L) continue
                val date = Instant.ofEpochMilli(row.occurredAt).atZone(zone).toLocalDate()
                if (date < start || date > today) continue
                when (row.type) {
                    TransactionType.EXPENSE -> {
                        days.add(date.dayOfMonth)
                        net += row.amountCents.toBigInteger()
                    }
                    TransactionType.REFUND -> net -= row.amountCents.toBigInteger()
                    else -> Unit
                }
            }
            net = net.max(BigInteger.ZERO)
            val day = today.dayOfMonth
            val length = today.lengthOfMonth()
            val max = Long.MAX_VALUE.toBigInteger()
            val projected = if (day in 7 until length && days.size >= 3 && net.signum() > 0) {
                val estimate = (net * length.toBigInteger() + (day / 2).toBigInteger()) / day.toBigInteger()
                estimate.takeIf { it <= max }?.toLong()
            } else null
            val state = when {
                budget <= 0 -> BudgetState.UNSET
                net > budget.toBigInteger() -> BudgetState.OVER
                net == budget.toBigInteger() -> BudgetState.REACHED
                projected != null && projected > budget -> BudgetState.PROJECTED_OVER
                else -> BudgetState.WITHIN
            }
            return MonthlyOutlook(days.size, net.min(max).toLong(), projected, state, day, length)
        }
    }
}
