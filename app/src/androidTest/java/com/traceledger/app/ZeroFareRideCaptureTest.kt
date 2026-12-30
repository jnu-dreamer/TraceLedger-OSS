package com.traceledger.app

import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.traceledger.app.capture.CaptureCoordinator
import com.traceledger.app.data.local.ThemePresetStore
import com.traceledger.app.data.local.TraceLedgerDatabase
import com.traceledger.app.data.repository.RoomLedgerRepository
import com.traceledger.app.domain.backup.LedgerSync
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.parser.ReceiptOcrParser
import com.traceledger.app.domain.rules.ZeroFareRideRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 用独立偏好文件、内存 Room 和合成通知及截图文本验证捕获与备份边界。 */
@RunWith(AndroidJUnit4::class)
class ZeroFareRideCaptureTest {
    @Test
    fun togglingSkipsNewCapturesWithoutChangingHistoryOrSyncSnapshot() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val testId = "zero_fare_ride_test_${System.nanoTime()}"
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(testId, mode)
        }
        val db = Room.inMemoryDatabaseBuilder(app, TraceLedgerDatabase::class.java).build()
        try {
            val store = ThemePresetStore(isolated)
            val repo = RoomLedgerRepository(db)
            val coordinator = CaptureCoordinator(
                appContext = app,
                repository = repo,
                shouldIgnoreZeroFareRides = { store.ignoreZeroFareRides.value }
            )
            val notice = RawCaptureEvent(
                CaptureChannel.NOTIFICATION, "com.eg.android.AlipayGphone", "交易提醒",
                "你在哈啰出行有一笔0.00元的免密/自动扣款支付", 60_000L
            )
            val screenshot = checkNotNull(ReceiptOcrParser().parseOcrLines(
                listOf("账单详情", "哈啰出行", "-0.00", "自动扣款成功", "商品说明", "哈啰单车卡抵扣骑行费用", "付款方式", "微信零钱"),
                nowMillis = 360_000L
            ))
            runBlocking {
                assertFalse(store.ignoreZeroFareRides.value)
                coordinator.processEvent(notice, showOverlay = false)
                val before = repo.exportBackupPayload()
                assertEquals(1, before.transactions.size)
                assertEquals(1, before.captureTraces.size)

                store.setIgnoreZeroFareRides(true)
                val enabled = ThemePresetStore(isolated).ignoreZeroFareRides.value
                assertTrue(enabled)
                val history = repo.getAllTransactionsSnapshot()
                assertTrue(ZeroFareRideRule(enabled).visible(history, repo::captureTraces).isEmpty())
                val skipped = coordinator.processEvent(notice.copy(timestamp = 240_000L), showOverlay = false)
                assertTrue(skipped.ignoredZeroFareRide)
                coordinator.autoCaptureEnabled = false
                assertTrue(coordinator.processParsedDraft(screenshot, showOverlay = false).ignoredZeroFareRide)
                val after = repo.exportBackupPayload()
                assertTrue(LedgerSync.same(before, after))
                assertEquals(before, after.copy(exportedAt = before.exportedAt))

                coordinator.processParsedDraft(screenshot.copy(amountCents = 1L), showOverlay = false)
                assertEquals(listOf(0L, 1L), repo.getAllTransactionsSnapshot().map { it.amountCents }.sorted())
                store.setIgnoreZeroFareRides(false)
                val restored = ZeroFareRideRule(ThemePresetStore(isolated).ignoreZeroFareRides.value)
                assertEquals(history, restored.visible(history, repo::captureTraces))
                coordinator.processParsedDraft(screenshot, showOverlay = false)
                assertEquals(3, repo.getAllTransactionsSnapshot().size)
            }
        } finally {
            db.close()
            app.deleteSharedPreferences(testId)
        }
    }
}
