package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class SpendingClustersTest {
    private fun rows(amounts: List<Long>) = amounts.mapIndexed { i, amount ->
        Transaction(i + 1L, amount, TransactionType.EXPENSE, 1, 1, merchant = "样例", occurredAt = i.toLong())
    }
    private val regular = rows(listOf(100L, 110, 120, 1000, 1010, 1020, 5000, 5100, 5200))

    /** 与 Web 的固定样本一致。无效金额、退款和待确认记录不能凑足九笔。 */
    @Test
    fun eightPositiveExpensesStayBelowTheMinimum() {
        val sample = rows(listOf(100L, 100, 100, 100, 100, 201, 201, 201, 0, -1))
        val refund = sample.first().copy(id = 11, type = TransactionType.REFUND)
        val pending = sample.first().copy(id = 12, status = RecordStatus.PENDING)
        assertNull(SpendingClusters.analyze(sample + refund + pending))
    }

    /** 四分位距为 101 分，偏高边界为 352.5 分。 */
    @Test
    fun oddInterquartileRangeFlagsOnlyTheFirstCentAboveTheFence() {
        val sample = rows(listOf(353L, 100, 201, 100, 352, 201, 100, 201, 100, 100))
        val pattern = SpendingClusters.analyze(sample)!!
        assertEquals(
            listOf(
                SpendingBand(100, 5, 100, 100, 28),
                SpendingBand(201, 3, 201, 201, 33),
                SpendingBand(352, 2, 352, 353, 39)
            ),
            pattern.bands
        )
        assertEquals(listOf(1L), pattern.unusualIds)
    }

    /** 单笔均在 Long 范围内，合计超出 Long 时仍能区分 10% 边界两侧的一分钱。 */
    @Test
    fun tenPercentBoundaryIsInclusiveForMergingAndStrictForAlerts() {
        val base = 8_000_000_000_000_000_000L
        val limit = 8_800_000_000_000_000_000L
        val common = List(8) { base }
        val atLimit = SpendingClusters.analyze(rows(common + limit))!!
        assertEquals(listOf(SpendingBand(base, 9, base, limit, 100)), atLimit.bands)
        assertEquals(0, atLimit.unusualCount)

        val nextCent = limit + 1L
        val above = SpendingClusters.analyze(rows(common + nextCent))!!
        assertEquals(
            listOf(
                SpendingBand(base, 8, base, base, 88),
                SpendingBand(nextCent, 1, nextCent, nextCent, 12)
            ),
            above.bands
        )
        assertEquals(listOf(9L), above.unusualIds)
    }

    @Test fun shareOfSpendIsSeparateFromFrequencyAndUsesPositivePaymentsOnly() {
        val pattern = SpendingClusters.analyze(regular)!!
        assertEquals(listOf(2, 16, 82), pattern.bands.map { it.spendingPercent })
        assertEquals(5000L, pattern.bands.last().minCents)
        assertEquals(5200L, pattern.bands.last().maxCents)
    }

    @Test fun similarPricesDoNotManufactureSeparateHabitsOrOneCentAlerts() {
        val flat = SpendingClusters.analyze(rows(List(19) { 1000L } + 1001L))!!
        assertEquals(0, flat.unusualCount)
        assertEquals(1, flat.bands.size)
        val near = SpendingClusters.analyze(rows((1000L..1014L).toList()))!!
        assertEquals(1, near.bands.size)
        val book = SpendingClusters.analyze(rows((1000L..1100L step 10).toList() + 26000L))!!
        assertEquals(listOf(11, 1), book.bands.map { it.count })
        assertEquals(listOf(1050L, 26000L), book.bands.map { it.medianCents })
        assertEquals(1, book.unusualCount)
    }

    @Test fun aFrequentLowPriceDoesNotHideTheMiddleBand() {
        val values = (388L..412L).toList() + (1796L..1803L).toList() + 7000L
        val pattern = SpendingClusters.analyze(rows(values))!!
        assertEquals(listOf(25, 8, 1), pattern.bands.map { it.count })
        assertEquals(listOf(400L, 1799L, 7000L), pattern.bands.map { it.medianCents })
    }

    @Test fun tinySampleSuppressed() = assertNull(SpendingClusters.analyze(regular.take(5)))
    @Test fun repeatedPriceHasNoFalseGroups() = assertNull(SpendingClusters.analyze(rows(List(25) { 900L })))
    @Test fun naturalBandsSeparated() = assertEquals(listOf(110L, 1010L, 5100L), SpendingClusters.analyze(regular)!!.bands.map { it.medianCents })
    @Test fun preservesCount() = assertEquals(listOf(3, 3, 3), SpendingClusters.analyze(regular)!!.bands.map { it.count })
    @Test fun deterministicAcrossInputOrder() = assertEquals(SpendingClusters.analyze(regular), SpendingClusters.analyze(regular.reversed()))
    @Test fun excludeNonSpendAndPending() {
        val extra = regular.map { it.copy(type = TransactionType.INCOME) } +
            regular.map { it.copy(type = TransactionType.TRANSFER) } +
            regular.map { it.copy(status = RecordStatus.PENDING) } + rows(List(10) { 0L })
        assertEquals(SpendingClusters.analyze(regular), SpendingClusters.analyze(regular + extra))
    }
    @Test fun noOutliersForOrdinaryVariation() = assertEquals(0, SpendingClusters.analyze(regular)!!.unusualCount)
    @Test fun flagsIsolatedLargePayment() = assertEquals(1, SpendingClusters.analyze(regular + rows(listOf(99999)))!!.unusualCount)
    @Test fun highlightsOnlyConfirmedOutliersWithStableIds() {
        val unusual = regular.first().copy(id = 22, amountCents = 99999L)
        val extra = unusual.copy(id = 23, status = RecordStatus.PENDING)
        val pattern = SpendingClusters.analyze(regular + unusual + extra)!!
        assertEquals(listOf(22L), pattern.unusualIds)
        assertEquals(1, pattern.unusualCount)
    }
    @Test fun onlyTwoDistinctAmounts() = assertEquals(2, SpendingClusters.analyze(rows(List(10) { if (it % 2 == 0) 10L else 100L }))!!.bands.size)
}
