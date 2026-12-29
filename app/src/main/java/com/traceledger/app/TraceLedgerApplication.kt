package com.traceledger.app

import android.app.Application
import com.traceledger.app.data.remote.ExchangeRateStore
import com.traceledger.app.domain.parser.RuleBasedPaymentParser
import com.traceledger.app.sync.LedgerSyncManager
import com.traceledger.app.capture.CaptureCoordinator
import com.traceledger.app.capture.ocr.MlKitLocalOcrProcessor
import com.traceledger.app.capture.screenshot.ScreenshotAutoObserver
import com.traceledger.app.data.local.AiConfigStore
import com.traceledger.app.data.local.CloudStore
import com.traceledger.app.data.local.ThemePresetStore
import com.traceledger.app.data.local.TraceLedgerDatabase
import com.traceledger.app.data.remote.PrivacyGuardedAiClient
import com.traceledger.app.data.repository.RoomLedgerRepository
import com.traceledger.app.domain.repository.LedgerRepository

/**
 * TraceLedger 应用级容器（Broker-Replica 单一事实源挂载点）。
 * 统一挂载：Room 仓储、多通道捕获协调器、离线 ML Kit OCR、截屏自动监听与强制脱敏 AI 代理客户端。
 */
class TraceLedgerApplication : Application() {

    lateinit var ledgerRepository: LedgerRepository
        private set

    lateinit var captureCoordinator: CaptureCoordinator
        private set

    internal val exchangeRates by lazy { ExchangeRateStore.create(this) }
    internal val paymentParser by lazy { RuleBasedPaymentParser(rates = exchangeRates) }
    val cloudStore by lazy { CloudStore(this) }
    internal lateinit var ledgerSync: LedgerSyncManager
        private set

    lateinit var aiConfigStore: AiConfigStore
        private set

    lateinit var privacyGuardedAiClient: PrivacyGuardedAiClient
        private set

    lateinit var localOcrProcessor: MlKitLocalOcrProcessor
        private set

    lateinit var screenshotAutoObserver: ScreenshotAutoObserver
        private set

    lateinit var themePresetStore: ThemePresetStore
        private set

    override fun onCreate() {
        super.onCreate()
        val database = TraceLedgerDatabase.getInstance(this)
        ledgerRepository = RoomLedgerRepository(database)
        themePresetStore = ThemePresetStore(this)
        aiConfigStore = AiConfigStore(this)
        privacyGuardedAiClient = PrivacyGuardedAiClient(
            configStore = aiConfigStore,
            cloudStore = cloudStore,
            rates = exchangeRates,
            repository = ledgerRepository
        )
        captureCoordinator = CaptureCoordinator(
            appContext = this,
            repository = ledgerRepository,
            parser = paymentParser,
            prepareRates = { exchangeRates.prepareForCapture() },
            isRefundAutoOffsetEnabled = { themePresetStore.refundAutoOffsetEnabled.value },
            shouldIgnoreZeroFareRides = { themePresetStore.ignoreZeroFareRides.value },
            aiFallbackParser = { event -> privacyGuardedAiClient.parseUnmatchedCapture(event) }
        ).apply {
            autoCaptureEnabled = themePresetStore.autoCaptureEnabled.value
            overlayConfirmEnabled = themePresetStore.overlayConfirmEnabled.value
        }
        localOcrProcessor = MlKitLocalOcrProcessor()
        screenshotAutoObserver = ScreenshotAutoObserver(
            appContext = this,
            ocrProcessor = localOcrProcessor,
            captureCoordinator = captureCoordinator
        )
        screenshotAutoObserver.startIfPermitted()
        ledgerSync = LedgerSyncManager(this, database, ledgerRepository, cloudStore)
        ledgerSync.start()
    }
}
