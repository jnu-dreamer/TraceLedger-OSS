package com.traceledger.app.ui

import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.*
import org.junit.Test

class LedgerQueryTest {
    @Test fun filterIncludesEndpointsAndRejectsInvalidInput() {
        val range = LedgerRange("0.01", "50")
        assertTrue(range.accepts(1))
        assertTrue(range.accepts(5000))
        assertFalse(range.accepts(5001))
        assertFalse(range.accepts(0))
        assertTrue(LedgerRange("", "0").accepts(0))
        assertTrue(LedgerRange("90071992547409.93", "").accepts(9007199254740993L))
        assertFalse(LedgerRange("90071992547409.93", "").accepts(9007199254740992L))
        assertNotNull(LedgerRange("10", "2").error)
        for (bad in listOf("-1", "0.001", "1e3", "92233720368547758.08")) {
            assertNotNull(LedgerRange(bad, "").error)
            assertFalse(LedgerRange(bad, "").accepts(0))
        }
    }

    @Test fun equalAmountsUseNewestThenIdAcrossDates() {
        fun tx(id: Long, amount: Long, at: Long) = Transaction(id, amount, TransactionType.EXPENSE,
            1, 1, merchant = "", occurredAt = at)
        val rows = listOf(tx(1, 500, 5), tx(2, 500, 9), tx(3, 500, 9), tx(4, 0, 10))
        fun ids(order: SearchSortOrder) = rows.sortedWith(order.comparator()).map { it.id }
        assertEquals(listOf(3L,2L,1L,4L), ids(SearchSortOrder.AMOUNT_DESC))
        assertEquals(listOf(4L,3L,2L,1L), ids(SearchSortOrder.AMOUNT_ASC))
        assertEquals(listOf(1L,2L,3L,4L), ids(SearchSortOrder.OLDEST))
    }
}
