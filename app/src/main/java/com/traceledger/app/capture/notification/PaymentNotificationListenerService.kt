package com.traceledger.app.capture.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.traceledger.app.MainActivity
import com.traceledger.app.R
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.capture.overlay.CaptureOverlayService
import com.traceledger.app.capture.permission.PermissionHealthChecker
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.RawCaptureEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * L1 主力自动采集通道：Android 系统通知栏监听服务。
 *
 * 同时覆盖：
 * 1. 支付与银行 App 推送（微信、支付宝、云闪付、招行/工行/建行/农行/中行、京东/美团等）；
 * 2. 系统短信 App 通知（ColorOS 短信 com.oplus.mms / 原生 com.android.mms），
 *    无需申请高危 RECEIVE_SMS 权限即可稳定捕获银行动账短信。
 */
class PaymentNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val smsPackages = setOf(
        "com.android.mms",
        "com.oplus.mms",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging"
    )

    private val dedupLock = Any()
    private val recentNotifFingerprints = object : LinkedHashMap<String, Long>(140, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 120
    }
    private val recentSbnPostTimes = object : LinkedHashMap<String, Long>(140, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 120
    }
    private var lastWeChatOrderMerchant: Pair<String, Long>? = null

    private val amountHintRegex = Regex("""\d+(?:\.\d{1,2})?\s*(?:元|块)|[¥￥]\s*\d+(?:\.\d{1,2})?""")
    private val paymentActionHintRegex = Regex("""已扣费|已扣款|已支付|已付款|付款|支付|扣款|扣费|退款|退回|收款|到账|入账|消费""")
    private val weChatOrderNoticeRegex = Regex("""订单完成|订单支付|核销成功|取餐|扣款成功|扣费成功""")
    private val weChatPayActionNoMerchantRegex = Regex("""已扣费|已扣款|已支付|已付款|扣款|扣费""")

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        syncForegroundKeepAlive()
        return START_STICKY
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        _isServiceConnected.value = true
        (application as? TraceLedgerApplication)?.screenshotAutoObserver?.startIfPermitted()
        syncForegroundKeepAlive()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _isServiceConnected.value = false
        requestRebindService(this)
    }

    fun syncForegroundKeepAlive() {
        val enabled = (application as? TraceLedgerApplication)
            ?.themePresetStore
            ?.foregroundKeepAliveEnabled
            ?.value ?: true
        if (!enabled) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            return
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            KEEP_ALIVE_CHANNEL_ID,
            "后台自动记账守护",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "保持微信/支付宝/银行短信监听在后台常驻，可在系统通知设置中静默折叠"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
        val launchIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, KEEP_ALIVE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("TraceLedger 自动记账守护中")
            .setContentText("实时监听微信/支付宝/银行动账通知")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(KEEP_ALIVE_NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(KEEP_ALIVE_NOTIFY_ID, notification)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (!_isServiceConnected.value) {
            _isServiceConnected.value = true
        }

        val isSelfTest = pkg == packageName && sbn.tag == SELF_TEST_TAG
        if (pkg == packageName && !isSelfTest) return

        if (isSelfTest) {
            _lastSelfTestPassedAt.value = System.currentTimeMillis()
            runCatching { cancelNotification(sbn.key) }
            (application as? TraceLedgerApplication)?.captureCoordinator?.recordExternalAudit(
                sourcePackage = "system.selftest",
                outcome = "系统通知回环自检通过",
                detail = "已真实收到状态栏回调，监听服务运行正常",
                isMerged = true
            )
            CaptureOverlayService.showConfirmation(
                context = applicationContext,
                transactionId = -1L,
                merchant = "通知监听自检通过",
                accountName = "系统状态栏回调正常",
                amountCents = 1L,
                type = TransactionType.EXPENSE,
                isMerged = true
            )
            return
        }

        val notification = sbn.notification ?: return
        // 过滤常驻保活通知（如支付宝「骑行中」实时活动条）
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val (title, body) = extractBestTitleAndBody(extras)
        if (title.isEmpty() && body.isEmpty()) return

        val combinedForCheck = "$title $body"
        // 若为系统/微信折叠分组汇总壳通知且未包含任何金额数字，过滤避免误记；若已携带具体金额则放行
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 &&
            !amountHintRegex.containsMatchIn(combinedForCheck)
        ) {
            return
        }

        val now = System.currentTimeMillis()
        val sbnKey = sbn.key
        val sbnPostTime = sbn.postTime.takeIf { it > 0L } ?: now
        var fallbackMerchant: String? = null

        synchronized(dedupLock) {
            if (!sbnKey.isNullOrBlank()) {
                val prevPostTime = recentSbnPostTimes[sbnKey]
                if (prevPostTime != null && prevPostTime == sbnPostTime) {
                    return
                }
                recentSbnPostTimes[sbnKey] = sbnPostTime
            }

            val dedupKey = "$pkg|$title|$body"
            val lastSeen = recentNotifFingerprints[dedupKey]
            if (lastSeen != null && (now - lastSeen) <= DEDUP_WINDOW_MS) {
                return
            }
            recentNotifFingerprints[dedupKey] = now

            // 微信服务通知同秒商户辅助缓存：先捕捉独立商户服务通知（如「简单购智能货柜：订单完成通知」），供同秒无商户的「微信支付：已扣费¥2.00」补全
            if (pkg == WECHAT_PKG) {
                if (title.isNotEmpty() &&
                    title !in WECHAT_SYSTEM_TITLES &&
                    !title.contains("群") &&
                    weChatOrderNoticeRegex.containsMatchIn(body) &&
                    !amountHintRegex.containsMatchIn(body)
                ) {
                    lastWeChatOrderMerchant = title to now
                } else if ((title == "微信支付" || body.contains("微信支付")) &&
                    weChatPayActionNoMerchantRegex.containsMatchIn(body) &&
                    !body.contains("向") &&
                    !body.contains("在")
                ) {
                    val cached = lastWeChatOrderMerchant
                    if (cached != null && (now - cached.second) <= WECHAT_ORDER_MERCHANT_TTL_MS) {
                        fallbackMerchant = cached.first
                        lastWeChatOrderMerchant = null
                    }
                }
            }
        }

        val channel = if (pkg in smsPackages) CaptureChannel.SMS else CaptureChannel.NOTIFICATION
        val event = RawCaptureEvent(
            channel = channel,
            sourcePackage = pkg,
            title = title,
            content = body,
            timestamp = sbnPostTime
        )

        val app = application as? TraceLedgerApplication ?: return
        serviceScope.launch {
            app.captureCoordinator.processEvent(event, fallbackMerchant = fallbackMerchant)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBestTitleAndBody(extras: Bundle): Pair<String, String> {
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val normalText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()

        val candidates = mutableListOf<String>()
        if (bigText.isNotEmpty()) candidates.add(bigText)
        if (normalText.isNotEmpty()) candidates.add(normalText)

        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.let { lines ->
                if (lines.isNotEmpty()) {
                    val paymentLine = lines.lastOrNull {
                        amountHintRegex.containsMatchIn(it) && paymentActionHintRegex.containsMatchIn(it)
                    } ?: lines.lastOrNull { amountHintRegex.containsMatchIn(it) } ?: lines.last()
                    candidates.add(paymentLine)
                }
            }

        val messagesRaw = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (messagesRaw != null && messagesRaw.isNotEmpty()) {
            val msgTexts = messagesRaw.mapNotNull { item ->
                (item as? Bundle)?.getCharSequence("text")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }
            if (msgTexts.isNotEmpty()) {
                val paymentMsg = msgTexts.lastOrNull {
                    amountHintRegex.containsMatchIn(it) && paymentActionHintRegex.containsMatchIn(it)
                } ?: msgTexts.lastOrNull { amountHintRegex.containsMatchIn(it) } ?: msgTexts.last()
                candidates.add(paymentMsg)
            }
        }

        val bestBody = candidates.maxByOrNull { text ->
            var score = 0
            if (amountHintRegex.containsMatchIn(text)) score += 1000
            if (paymentActionHintRegex.containsMatchIn(text)) score += 500
            score + text.length.coerceAtMost(300)
        }.orEmpty()

        return title to bestBody
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        _isServiceConnected.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val WECHAT_PKG = "com.tencent.mm"
        private const val DEDUP_WINDOW_MS = 60_000L
        private const val WECHAT_ORDER_MERCHANT_TTL_MS = 10_000L
        private const val AUTO_HEAL_COOLDOWN_MS = 15_000L
        private val WECHAT_SYSTEM_TITLES = setOf("微信支付", "微信", "微信团队")

        const val SELF_TEST_TAG = "traceledger_listener_self_test"
        const val SELF_TEST_CHANNEL_ID = "traceledger_self_test_channel"
        const val SELF_TEST_NOTIFY_ID = 90520
        const val KEEP_ALIVE_CHANNEL_ID = "traceledger_keep_alive_channel"
        const val KEEP_ALIVE_NOTIFY_ID = 90521

        @Volatile
        private var activeInstance: PaymentNotificationListenerService? = null

        @Volatile
        private var lastAutoHealMs: Long = 0L

        private val _isServiceConnected = MutableStateFlow(false)
        val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

        private val _lastSelfTestPassedAt = MutableStateFlow<Long?>(null)
        val lastSelfTestPassedAt: StateFlow<Long?> = _lastSelfTestPassedAt.asStateFlow()

        fun refreshKeepAliveState() {
            activeInstance?.syncForegroundKeepAlive()
        }

        suspend fun autoHealBindIfNeeded(context: Context) {
            val appCtx = context.applicationContext
            if (!PermissionHealthChecker.isNotificationListenerEnabled(appCtx)) return
            if (_isServiceConnected.value) return

            val now = System.currentTimeMillis()
            if (now - lastAutoHealMs < AUTO_HEAL_COOLDOWN_MS) return

            // 先给系统自然重连 1.2 秒窗口，若仍未连上则自动触发强重绑
            delay(1_200L)
            if (_isServiceConnected.value || !PermissionHealthChecker.isNotificationListenerEnabled(appCtx)) return

            lastAutoHealMs = System.currentTimeMillis()
            (appCtx as? TraceLedgerApplication)?.captureCoordinator?.recordExternalAudit(
                sourcePackage = "system.listener",
                outcome = "启动自动重连监听",
                detail = "检测到监听休眠，已自动触发系统重绑"
            )
            forceRebindService(appCtx)
        }

        fun requestRebindService(context: Context) {
            runCatching {
                requestRebind(ComponentName(context, PaymentNotificationListenerService::class.java))
            }
        }

        /**
         * ColorOS / Android 14+ 覆盖安装后仅调用 requestRebind 往往无效；
         * 通过 PackageManager 切换组件状态（DISABLED -> ENABLED，DONT_KILL_APP）触发系统 NotificationManagerService 立刻重新绑定。
         */
        fun forceRebindService(context: Context) {
            val component = ComponentName(context, PaymentNotificationListenerService::class.java)
            val pm = context.packageManager
            runCatching {
                pm.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
                pm.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
            runCatching { requestRebind(component) }
        }

        /**
         * 发出一条带专属 Tag 的真实状态栏通知，触发系统级回调以实测监听链路是否真正畅通（不会写入账本数据库）。
         */
        fun postSelfTestNotification(context: Context): Boolean {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false
            val channel = NotificationChannel(
                SELF_TEST_CHANNEL_ID,
                "通知监听回环自检",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "用于离线验证系统通知监听是否正常工作"
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
            val notification = NotificationCompat.Builder(context, SELF_TEST_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("微信支付")
                .setContentText("[自检]微信支付: 已扣费¥0.01")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()
            return runCatching {
                nm.notify(SELF_TEST_TAG, SELF_TEST_NOTIFY_ID, notification)
            }.isSuccess
        }
    }
}
