package com.traceledger.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.traceledger.app.capture.notification.PaymentNotificationListenerService
import com.traceledger.app.capture.permission.PermissionHealthChecker
import com.traceledger.app.ui.LedgerViewModel
import com.traceledger.app.ui.LedgerViewModelFactory
import com.traceledger.app.ui.TraceLedgerApp
import com.traceledger.app.capture.sms.SmsInboxHistoryScanner
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var pendingSharedImageUri by mutableStateOf<Uri?>(null)
    private var pendingJoin by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) consumeLaunch(intent)

        val app = application as TraceLedgerApplication
        setContent {
            val viewModel: LedgerViewModel = viewModel(
                factory = LedgerViewModelFactory(
                    repository = app.ledgerRepository,
                    captureCoordinator = app.captureCoordinator,
                    aiConfigStore = app.aiConfigStore,
                    cloudStore = app.cloudStore,
                    aiClient = app.privacyGuardedAiClient,
                    ocrProcessor = app.localOcrProcessor,
                    screenshotAutoObserver = app.screenshotAutoObserver,
                    smsHistoryScanner = SmsInboxHistoryScanner(app.paymentParser),
                    themePresetStore = app.themePresetStore
                )
            )
            TraceLedgerApp(
                viewModel = viewModel,
                sharedImageUri = pendingSharedImageUri,
                onConsumedSharedImage = { pendingSharedImageUri = null },
                joinLink = pendingJoin,
                onConsumedJoin = { pendingJoin = null }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        val app = application as? TraceLedgerApplication ?: return
        app.exchangeRates.refresh()
        app.screenshotAutoObserver.startIfPermitted()
        lifecycleScope.launch {
            PaymentNotificationListenerService.autoHealBindIfNeeded(applicationContext)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeLaunch(intent)
    }

    private fun consumeLaunch(incoming: Intent) {
        if (incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        extractSharedImage(incoming)?.let {
            pendingSharedImageUri = it
            incoming.removeExtra(Intent.EXTRA_STREAM)
            incoming.clipData = null
        }
        receiveJoin(incoming)
    }

    private fun receiveJoin(incoming: Intent) {
        if (incoming.action != Intent.ACTION_VIEW || incoming.scheme != "traceledger") return
        pendingJoin = incoming.dataString?.takeIf { it.length <= 512 }
        incoming.data = null
    }

    @Suppress("DEPRECATION")
    private fun extractSharedImage(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("image/") != true) {
            return null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }
}
