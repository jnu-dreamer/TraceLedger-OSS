package com.traceledger.app.core.common

import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * MoneyFormatter 定点金额解析与格式化单元测试。
 * 重点覆盖浮点精度陷阱（如 19.90 / 0.29 / 1.15）、千分位格式与非法边界输入。
 */
class MoneyFormatterTest {

    @Test
    fun parseYuanToCents_handlesClassicFloatingPointTrapsExactly() {
        assertEquals(1990L, MoneyFormatter.parseYuanToCents("19.90"))
        assertEquals(29L, MoneyFormatter.parseYuanToCents("0.29"))
        assertEquals(115L, MoneyFormatter.parseYuanToCents("1.15"))
        assertEquals(1850L, MoneyFormatter.parseYuanToCents("18.5"))
        assertEquals(123456L, MoneyFormatter.parseYuanToCents("¥1,234.56"))
        assertEquals(-505L, MoneyFormatter.parseYuanToCents("-5.05"))
    }

    @Test
    fun parseYuanToCents_rejectsMalformedOrOverPrecisionInputs() {
        assertNull(MoneyFormatter.parseYuanToCents(""))
        assertNull(MoneyFormatter.parseYuanToCents("   "))
        assertNull(MoneyFormatter.parseYuanToCents("12.345"))
        assertNull(MoneyFormatter.parseYuanToCents("12.3.4"))
        assertNull(MoneyFormatter.parseYuanToCents("abc"))
        assertNull(MoneyFormatter.parseYuanToCents("99999999999999999999"))
    }

    @Test
    fun formatUnsignedAndSigned_alignsCommasAndPadding() {
        assertEquals("0.00", MoneyFormatter.formatUnsigned(0L))
        assertEquals("0.05", MoneyFormatter.formatUnsigned(5L))
        assertEquals("1,738.50", MoneyFormatter.formatUnsigned(173850L))
        assertEquals("1,000,000.00", MoneyFormatter.formatUnsigned(100_000_000L))
        assertEquals("-18.50", MoneyFormatter.formatSigned(-1850L))
        assertEquals("+350.00", MoneyFormatter.formatSigned(35000L))
        assertEquals("350.00", MoneyFormatter.formatSigned(35000L, showPlusForPositive = false))
    }

    @Test
    fun splitFormattedParts_separatesIntegerAndTwoDigitFraction() {
        assertEquals("1,738" to "50", MoneyFormatter.splitFormattedParts(173850L))
        assertEquals("0" to "09", MoneyFormatter.splitFormattedParts(9L))
    }

    @Test
    fun convertCurrencyToCents_usesOnlySuppliedFixedPointRates() {
        assertEquals(14493L, MoneyFormatter.convertCurrencyToCents("19.99", "美元", java.math.BigDecimal("7.25")))
        assertEquals(3456L, MoneyFormatter.convertCurrencyToCents("720", "JPY", java.math.BigDecimal("0.048")))
        assertEquals(9300L, MoneyFormatter.convertCurrencyToCents("100", "HKD", java.math.BigDecimal("0.93")))
        assertNull(MoneyFormatter.convertCurrencyToCents("-5.00", "USD", java.math.BigDecimal.ONE))
        assertEquals(1L, MoneyFormatter.convertCurrencyToCents("0.01", "USD", java.math.BigDecimal("0.5")))
        assertNull(MoneyFormatter.convertCurrencyToCents("1.12", "USD"))
        assertNull(MoneyFormatter.convertCurrencyToCents("1e7", "USD", java.math.BigDecimal.ONE))
        assertNull(MoneyFormatter.convertCurrencyToCents("1,2.34", "EUR", java.math.BigDecimal.TEN))
        assertNull(MoneyFormatter.convertCurrencyToCents("11", "JPY", java.math.BigDecimal.ZERO))
        assertEquals(12345L, MoneyFormatter.convertCurrencyToCents("123.45", "人民币"))
        assertNull(MoneyFormatter.convertCurrencyToCents("10.00", "UNKNOWN"))
    }

    @Test
    fun zeroPaymentsAreNeutralAndMasksDoNotRevealZeroAmounts() {
        for (type in TransactionType.entries) {
            assertEquals("0.00", MoneyFormatter.flow(0L, type))
            assertEquals("¥0.00", MoneyFormatter.flow(0L, type, withSymbol = true))
        }
        assertEquals("-1.50", MoneyFormatter.flow(150L, TransactionType.EXPENSE))
        assertEquals("+¥1.50", MoneyFormatter.flow(150L, TransactionType.REFUND, withSymbol = true))
        assertEquals("-****", MoneyFormatter.flow(0L, TransactionType.EXPENSE, masked = true))
    }
}
