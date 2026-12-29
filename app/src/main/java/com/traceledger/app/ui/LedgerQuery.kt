package com.traceledger.app.ui

import com.traceledger.app.domain.model.Transaction

/** 账单页和全局搜索共用同一排序规则。同额交易先显示较新的，毫秒相同时再按主键区分。 */
internal fun SearchSortOrder.comparator(): Comparator<Transaction> {
    val recent = compareByDescending<Transaction> { it.occurredAt }.thenByDescending { it.id }
    return when (this) {
        SearchSortOrder.NEWEST -> recent
        SearchSortOrder.OLDEST -> recent.reversed()
        SearchSortOrder.AMOUNT_ASC -> compareBy<Transaction> { it.amountCents }.then(recent)
        SearchSortOrder.AMOUNT_DESC -> compareByDescending<Transaction> { it.amountCents }.then(recent)
    }
}

/** 金额上下限均包含端点。空白表示无限制，拒绝溢出及分以下精度。 */
internal class LedgerRange(low: String, high: String) {
    private fun cents(text: String): Long? {
        if (!text.matches(Regex("""[0-9]{1,19}(\.[0-9]{1,2})?"""))) return null
        return try {
            text.toBigDecimal().movePointRight(2).longValueExact()
        } catch (_: ArithmeticException) { null }
    }
    private val min = if (low.isBlank()) 0L else cents(low.trim())
    private val max = if (high.isBlank()) Long.MAX_VALUE else cents(high.trim())
    val error = when {
        min == null || max == null -> "请输入有效的非负金额，最多两位小数"
        min > max -> "最低金额不能超过最高金额"
        else -> null
    }
    fun accepts(amount: Long) = min != null && max != null && amount in min..max
}
