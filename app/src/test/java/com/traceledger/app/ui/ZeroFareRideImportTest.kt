package com.traceledger.app.ui

import com.traceledger.app.domain.importer.BillCsvImporter
import com.traceledger.app.domain.importer.BillImportPreview
import com.traceledger.app.domain.importer.BillPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用虚构账单检查零元骑行筛选、重复计数和导入选择。 */
class ZeroFareRideImportTest {
    private val original = BillCsvImporter().parseCsv(
        """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2035-06-17 06:42:19,交通出行,弦月出行,/,单车卡抵扣本次骑行费用,支出,0.00,余额,交易成功,cycle,,/
            2035-06-17 07:15:08,交通出行,青桔单车,/,单车畅享月卡,支出,0.00,余额,交易成功,month,,/
            2035-06-17 08:27:46,交通出行,弦月出行,/,骑行服务费,支出,0.07,余额,交易成功,fare,,/
            2035-06-17 10:09:34,交通出行,风叶百货铺,/,自行车透气坐垫,支出,0.00,余额,交易成功,goods,,/
            2035-06-17 12:38:57,退款,弦月出行,/,骑行服务费,收入,0.00,余额,退款成功,back,,/
            2035-06-17 15:21:39,交通出行,弦月出行,/,骑行服务费,不计收支,0.00,余额,交易成功,move,,/
            2035-06-17 19:14:28,交通出行,弦月出行,/,骑行服务费,收入,0.00,余额,交易成功,bonus,,/
        """.trimIndent()
    )

    @Test
    fun alipayPreservesSourceRowsAndRecomputesActionableCounts() {
        val raw = BillImportUiState(preview = original)
        val ui = raw.withRidePreference(true)
        val preview = checkNotNull(ui.preview)
        assertEquals(1, ui.ignoredZeroFareRideCount)
        assertEquals(7, preview.totalDataRows)
        assertEquals(6, preview.rows.size)
        assertEquals(original.previewId, preview.previewId)
        assertEquals(listOf("month", "fare", "goods", "back", "bonus"),
            preview.filterReadyToImport(false, false).map { it.rawOrderId })
        assertEquals(1, preview.neutralTransferCount())
        assertEquals(original.rows.drop(1), preview.rows)
        assertEquals(7, raw.withRidePreference(false).preview!!.rows.size)
    }

    @Test
    fun wechatSkipsOnlyRideFeesAndNeverCountsIgnoredDuplicatesTwice() {
        val source = BillCsvImporter().parseCsv(
            """
                交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
                2035-08-23 09:18:27,商户消费,美团平台商户,共享单车骑行费结算,支出,0.00,零钱,支付成功,pedal,,/
                2035-08-23 09:19:06,商户消费,美团平台商户,共享单车骑行费结算,支出,0.00,零钱,支付成功,pedal,,/
                2035-08-23 11:52:41,商户消费,美团平台商户,风芦便当外卖,支出,0.00,零钱,支付成功,meal,,/
                2035-08-23 11:53:12,商户消费,美团平台商户,风芦便当外卖,支出,0.00,零钱,支付成功,meal,,/
            """.trimIndent()
        )
        val ui = BillImportUiState(preview = source).withRidePreference(true)
        val preview = checkNotNull(ui.preview)
        assertEquals(BillPlatform.WECHAT, preview.platform)
        assertEquals(2, ui.ignoredZeroFareRideCount)
        assertEquals(1, preview.duplicateCount())
        assertEquals("meal", preview.filterReadyToImport(true, true).single().rawOrderId)
        assertEquals(2, source.duplicateCount())
    }

    @Test
    fun confirmHonorsOnlySelectedVisibleRowsInTheSameBatch() {
        val (freeTrip, monthlyCard, paidTrip, purchase) = original.rows
        val batch = original.copy(
            platform = BillPlatform.SMS_HISTORY,
            rows = listOf(freeTrip.copy(needsReview = true), monthlyCard.copy(isDuplicate = true),
                paidTrip.copy(mergeTargetId = 853L), purchase.copy(needsReview = true))
        )
        val ui = BillImportUiState(preview = batch).withRidePreference(true)
        val shown = checkNotNull(ui.preview)
        assertEquals(1, shown.rows.count { it.needsReview })
        assertEquals(1, shown.mergeCount())
        val keys = setOf(freeTrip.selectionKey(), monthlyCard.selectionKey(), purchase.selectionKey())
        assertEquals("goods", ui.selectedRows(batch.previewId, keys).single().rawOrderId)
        assertTrue(ui.selectedRows(batch.previewId + 1, keys).isEmpty())
        assertTrue(ui.selectedRows(batch.previewId, emptySet()).isEmpty())
        assertEquals(853L, ui.selectedRows(batch.previewId, setOf(paidTrip.selectionKey())).single().mergeTargetId)
    }

    @Test
    fun allIgnoredMeansNoInsertsOrMergesEvenForPriorSelections() {
        val freeTrip = original.rows.first()
        val batch = BillImportPreview(
            platform = BillPlatform.SMS_HISTORY, fileName = "SMS-fixture", totalDataRows = 2,
            rows = listOf(freeTrip, freeTrip.copy(sourceRow = 20, mergeTargetId = 864L)),
            skippedClosedCount = 0, skippedInvalidCount = 0
        )
        val ui = BillImportUiState(preview = batch).withRidePreference(true)
        assertEquals(2, ui.ignoredZeroFareRideCount)
        assertTrue(ui.preview!!.rows.isEmpty())
        assertTrue(ui.selectedRows(batch.previewId, batch.rows.map { it.selectionKey() }.toSet()).isEmpty())
    }
}
