package com.traceledger.app.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.capture.accessibility.PaymentAccessibilityService
import com.traceledger.app.capture.notification.PaymentNotificationListenerService
import com.traceledger.app.capture.permission.PermissionHealthChecker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.traceSwitchColors
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.model.CaptureChannel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val AuditTimeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

/**
 * L2 专项下钻页：OnePlus 12 (ColorOS) 权限健康体检中心 + 规则与跨通道去重模拟测试沙盒。
 */
@Composable
fun CaptureCenterScreen(
    state: LedgerUiState,
    onSimulateEvent: (CaptureChannel, String, String, String) -> Unit,
    onToggleScreenshotAuto: (Boolean) -> Unit,
    onMediaPermissionGranted: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val context = LocalContext.current
    val app = context.applicationContext as? TraceLedgerApplication
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var health by remember { mutableStateOf(PermissionHealthChecker.inspect(context)) }
    val listenerConnected by PaymentNotificationListenerService.isServiceConnected.collectAsState()
    val accessibilityConnected by PaymentAccessibilityService.isServiceConnected.collectAsState()
    val lastSelfTestPassedAt by PaymentNotificationListenerService.lastSelfTestPassedAt.collectAsState()
    val autoCaptureEnabled by (app?.themePresetStore?.autoCaptureEnabled?.collectAsState() ?: remember { mutableStateOf(true) })
    val overlayConfirmEnabled by (app?.themePresetStore?.overlayConfirmEnabled?.collectAsState() ?: remember { mutableStateOf(true) })
    val foregroundKeepAliveEnabled by (app?.themePresetStore?.foregroundKeepAliveEnabled?.collectAsState() ?: remember { mutableStateOf(true) })
    val accessibilityCaptureEnabled by (app?.themePresetStore?.accessibilityCaptureEnabled?.collectAsState() ?: remember { mutableStateOf(false) })
    var reconnecting by remember { mutableStateOf(false) }
    var selfTesting by remember { mutableStateOf(false) }
    var selfTestMessage by remember { mutableStateOf<String?>(null) }
    var showTests by remember { mutableStateOf(false) }
    var customInput by remember {
        mutableStateOf("你在哈啰出行有一笔0.00元的免密/自动扣款支付，点击领取10个支付...")
    }

    fun launchNotificationSelfTest() {
        if (selfTesting) return
        scope.launch {
            selfTesting = true
            selfTestMessage = "正在发送系统测试通知..."
            val sentAt = System.currentTimeMillis()
            val posted = PaymentNotificationListenerService.postSelfTestNotification(context)
            if (!posted) {
                selfTestMessage = "测试通知发送失败，请检查通知权限"
                selfTesting = false
                return@launch
            }
            var passed = false
            repeat(12) {
                delay(200L)
                val ts = PaymentNotificationListenerService.lastSelfTestPassedAt.value
                if (ts != null && ts >= sentAt) {
                    passed = true
                    return@repeat
                }
            }
            selfTestMessage = if (passed) {
                "实测畅通（已收到系统回调）"
            } else {
                "未收到系统回调，请关闭再重开通知使用权"
            }
            selfTesting = false
        }
    }

    val mediaPermissions = if (Build.VERSION.SDK_INT >= 34) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    } else arrayOf(PermissionHealthChecker.mediaImagesPermissionName())
    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        health = PermissionHealthChecker.inspect(context)
        if (health.mediaImagesGranted) {
            onMediaPermissionGranted()
        } else if (Build.VERSION.SDK_INT >= 34 && result[Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED] == true) {
            Toast.makeText(context, "仅授权部分照片，无法自动读取新截图。可手动选图识别。", Toast.LENGTH_LONG).show()
        }
    }

    val postNotifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchNotificationSelfTest()
        } else {
            selfTestMessage = "未授予发送通知权限，请到应用信息里打开通知"
        }
    }

    // 从系统设置返回时自动重新体检权限状态
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                health = PermissionHealthChecker.inspect(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DetailPage("自动记账与权限", onBack, modifier) {

        // OnePlus 12 / ColorOS 权限体检面板
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "系统权限",
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                GroupedSurfaceCard {
                    PermissionItemRow(
                        title = "通知读取权限",
                        subtitle = if (health.notificationListenerGranted && !listenerConnected) {
                            "已授权，尚未连接。可重连或重新授权"
                        } else {
                            "自动捕获动账通知"
                        },
                        needsAttention = health.notificationListenerGranted && !listenerConnected && !reconnecting,
                        statusLabel = when {
                            !health.notificationListenerGranted -> "去开启"
                            listenerConnected -> "监听中"
                            reconnecting -> "重连中..."
                            else -> "点击重连"
                        },
                        onAction = {
                            if (!health.notificationListenerGranted || listenerConnected) {
                                PermissionHealthChecker.openNotificationListenerSettings(context)
                            } else if (!reconnecting) {
                                scope.launch {
                                    reconnecting = true
                                    app?.captureCoordinator?.recordExternalAudit(
                                        sourcePackage = "system.listener",
                                        outcome = "正在重连通知监听",
                                        detail = "已触发系统组件重绑，请稍候..."
                                    )
                                    PaymentNotificationListenerService.forceRebindService(context)
                                    var connected = false
                                    repeat(10) {
                                        delay(200L)
                                        if (PaymentNotificationListenerService.isServiceConnected.value) {
                                            connected = true
                                            return@repeat
                                        }
                                    }
                                    reconnecting = false
                                    if (connected) {
                                        app?.captureCoordinator?.recordExternalAudit(
                                            sourcePackage = "system.listener",
                                            outcome = "通知监听重连成功",
                                            detail = "系统已恢复监听绑定",
                                            isMerged = true
                                        )
                                        Toast.makeText(context, "通知监听已恢复连接", Toast.LENGTH_SHORT).show()
                                    } else {
                                        app?.captureCoordinator?.recordExternalAudit(
                                            sourcePackage = "system.listener",
                                            outcome = "系统未自动重连",
                                            detail = "已跳转通知使用权设置，请重拨开关激活"
                                        )
                                        Toast.makeText(
                                            context,
                                            "请关闭再重新打开 TraceLedger 通知使用权开关",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        PermissionHealthChecker.openNotificationListenerSettings(context)
                                    }
                                }
                            }
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    PermissionItemRow(
                        title = "通知自检",
                        subtitle = selfTestMessage ?: if (lastSelfTestPassedAt != null) {
                            "上次自检通过，通道畅通"
                        } else {
                            "发一条系统测试通知验证真实监听"
                        },
                        statusLabel = if (selfTesting) "检测中..." else "立即检测",
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !PermissionHealthChecker.isPostNotificationsGranted(context)
                            ) {
                                postNotifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                launchNotificationSelfTest()
                            }
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    PermissionItemRow(
                        title = "快捷确认悬浮窗",
                        subtitle = if (health.overlayGranted) {
                            "点击可前往系统关闭或调整悬浮窗权限"
                        } else {
                            "记账后弹出确认浮层"
                        },
                        statusLabel = if (health.overlayGranted) "已开启 · 管理" else "去开启",
                        onAction = { PermissionHealthChecker.openOverlaySettings(context) }
                    )
                    InsetDivider(startIndent = 16.dp)
                    PermissionItemRow(
                        title = "忽略电池优化",
                        subtitle = if (health.batteryOptimizationIgnored) {
                            "已允许后台运行，点击前往应用耗电管理可关闭"
                        } else {
                            "点击申请允许后台运行，在系统弹窗中确认"
                        },
                        statusLabel = if (health.batteryOptimizationIgnored) "已开启 · 管理" else "去开启",
                        onAction = { PermissionHealthChecker.openBatterySettings(context) }
                    )
                    InsetDivider(startIndent = 16.dp)
                    PermissionItemRow(
                        title = "无障碍权限",
                        subtitle = if (health.accessibilityGranted) {
                            "捕获红包/转账/支付完成页，点击前往系统开关"
                        } else {
                            "补充无通知红包与转账，需先在应用信息放行受限制设置"
                        },
                        statusLabel = when {
                            !health.accessibilityGranted -> "去开启"
                            accessibilityConnected -> "已启用 · 管理"
                            else -> "已授权 · 管理"
                        },
                        onAction = { PermissionHealthChecker.openAccessibilitySettings(context) }
                    )
                    InsetDivider(startIndent = 16.dp)
                    PermissionItemRow(
                        title = "截图读取权限",
                        subtitle = if (health.mediaImagesGranted) {
                            "点击前往系统应用权限可关闭照片与视频访问"
                        } else {
                            "识别微信/支付宝支付截屏"
                        },
                        statusLabel = if (health.mediaImagesGranted) "已开启 · 管理" else "去开启",
                        onAction = {
                            if (!health.mediaImagesGranted) {
                                mediaPermLauncher.launch(mediaPermissions)
                            } else {
                                PermissionHealthChecker.openAppDetailsSettings(context)
                            }
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .applePressable(enableHaptic = true) {
                                PermissionHealthChecker.openColorOsAutoStartSettings(context)
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "后台运行与自启动",
                                style = TraceTypography.bodyPrimary,
                                color = colors.inkPrimary
                            )
                            Text(
                                text = "部分系统需允许自启动，并在最近任务中锁定智溯记账",
                                style = TraceTypography.metaCaption,
                                color = colors.inkSecondary
                            )
                        }
                        Icon(
                            imageVector = TraceIcons.ChevronRight,
                            contentDescription = null,
                            tint = colors.inkMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    InsetDivider(startIndent = 16.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .applePressable(enableHaptic = true) {
                                PermissionHealthChecker.openAppDetailsSettings(context)
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "无法开启通知权限？",
                                style = TraceTypography.bodyPrimary,
                                color = colors.inkPrimary
                            )
                            Text(
                                text = "Android 14/15 侧载安装需先点右上角三点 →「允许受限制的设置」",
                                style = TraceTypography.metaCaption,
                                color = colors.inkSecondary
                            )
                        }
                        Icon(
                            imageVector = TraceIcons.ChevronRight,
                            contentDescription = null,
                            tint = colors.inkMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // App 内置自动记账开关（可随时在应用内一键开启或关闭，无需反复撤销系统权限）
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "记账方式",
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                GroupedSurfaceCard {
                    CaptureFeatureSwitchRow(
                        title = "自动监听通知记账",
                        subtitle = "关闭后停止入库微信/支付宝/短信动账通知",
                        checked = autoCaptureEnabled,
                        onCheckedChange = { enable ->
                            app?.themePresetStore?.setAutoCaptureEnabled(enable)
                            app?.captureCoordinator?.autoCaptureEnabled = enable
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    CaptureFeatureSwitchRow(
                        title = "快捷确认悬浮窗",
                        subtitle = "关闭后自动静默入账，不再弹出底部浮层",
                        checked = overlayConfirmEnabled,
                        onCheckedChange = { enable ->
                            app?.themePresetStore?.setOverlayConfirmEnabled(enable)
                            app?.captureCoordinator?.overlayConfirmEnabled = enable
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    CaptureFeatureSwitchRow(
                        title = "系统截屏自动记账",
                        subtitle = "仅识别含账单特征的截图",
                        checked = state.screenshotAutoEnabled && health.mediaImagesGranted,
                        onCheckedChange = { enable ->
                            if (enable && !health.mediaImagesGranted) {
                                onToggleScreenshotAuto(true)
                                mediaPermLauncher.launch(mediaPermissions)
                            } else {
                                onToggleScreenshotAuto(enable)
                            }
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    CaptureFeatureSwitchRow(
                        title = "无障碍页面识别（红包/转账/支付页）",
                        subtitle = "仅限微信与支付宝，纯本地读取，默认关闭",
                        checked = accessibilityCaptureEnabled,
                        onCheckedChange = { enable ->
                            app?.themePresetStore?.setAccessibilityCaptureEnabled(enable)
                            if (enable && !health.accessibilityGranted) {
                                Toast.makeText(
                                    context,
                                    "请前往系统无障碍 → 已下载应用中开启 TraceLedger",
                                    Toast.LENGTH_LONG
                                ).show()
                                PermissionHealthChecker.openAccessibilitySettings(context)
                            }
                        }
                    )
                    InsetDivider(startIndent = 16.dp)
                    CaptureFeatureSwitchRow(
                        title = "后台常驻通知",
                        subtitle = "帮助维持后台监听，可在系统中隐藏通知",
                        checked = foregroundKeepAliveEnabled,
                        onCheckedChange = { enable ->
                            app?.themePresetStore?.setForegroundKeepAliveEnabled(enable)
                            PaymentNotificationListenerService.refreshKeepAliveState()
                        }
                    )
                }
            }
        }

        item {
            PreferenceSection("诊断工具") {
                PreferenceLine(
                    "识别与去重测试", { showTests = !showTests },
                    hint = "模拟支付通知和短信，测试记录可能写入账本",
                    expanded = showTests
                )
                if (showTests) {
                    InsetDivider(startIndent = 16.dp)
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SandboxButton(
                                label = "① 微信通知 ¥2.00",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onSimulateEvent(
                                        CaptureChannel.NOTIFICATION,
                                        "com.tencent.mm",
                                        "微信支付",
                                        "[38条]微信支付: 已扣费¥2.00"
                                    )
                                }
                            )
                            SandboxButton(
                                label = "② 支付宝 0元免密",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onSimulateEvent(
                                        CaptureChannel.NOTIFICATION,
                                        "com.eg.android.AlipayGphone",
                                        "交易提醒",
                                        "你在哈啰出行有一笔0.00元的免密/自动扣款支付，点击领取10个支付..."
                                    )
                                }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SandboxButton(
                                label = "③ 支付宝退款 ¥59.9",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onSimulateEvent(
                                        CaptureChannel.NOTIFICATION,
                                        "com.eg.android.AlipayGphone",
                                        "支付宝",
                                        "你在麦当劳有一笔59.90元的消费退款成功"
                                    )
                                }
                            )
                            SandboxButton(
                                label = "④ 银行短信 ¥23.5",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onSimulateEvent(
                                        CaptureChannel.SMS,
                                        "com.oplus.mms",
                                        "95500",
                                        "【银行通知】您尾号1234卡快捷支付人民币23.50元"
                                    )
                                }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SandboxButton(
                                label = "⑤ 验证码防误记",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onSimulateEvent(
                                        CaptureChannel.SMS,
                                        "com.oplus.mms",
                                        "95555",
                                        "验证码 482910，您正在消费验证，请勿泄露"
                                    )
                                }
                            )
                        }

                        OutlinedTextField(
                            value = customInput,
                            onValueChange = { customInput = it },
                            singleLine = false,
                            maxLines = 3,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.accentTeal,
                                unfocusedBorderColor = colors.hairline,
                                focusedTextColor = colors.inkPrimary,
                                unfocusedTextColor = colors.inkPrimary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.primaryCtaBg)
                                .applePressable(enableHaptic = true) {
                                    onSimulateEvent(
                                        CaptureChannel.SMS,
                                        "com.oplus.mms",
                                        "自定义测试",
                                        customInput
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "运行自定义文本解析测试",
                                style = TraceTypography.sectionLabel,
                                color = colors.primaryCtaText
                            )
                        }
                    }
                }
            }
        }

        // 实时捕获与防误记日志
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "最近捕获日志 (${state.recentCaptureAudits.size})",
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                GroupedSurfaceCard {
                    if (state.recentCaptureAudits.isEmpty()) {
                        Text(
                            text = "暂无捕获日志",
                            style = TraceTypography.metaCaption,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    } else {
                        state.recentCaptureAudits.take(8).forEachIndexed { idx, entry ->
                            if (idx > 0) InsetDivider(startIndent = 16.dp)
                            val tStr = Instant.ofEpochMilli(entry.timestamp)
                                .atZone(ZoneId.systemDefault())
                                .toLocalTime()
                                .format(AuditTimeFmt)
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = entry.outcome,
                                        style = TraceTypography.sectionLabel,
                                        color = if (entry.isMerged) colors.accentTeal else colors.inkPrimary
                                    )
                                    Text(
                                        text = tStr,
                                        style = TraceTypography.monoCaption,
                                        color = colors.inkSecondary
                                    )
                                }
                                Text(
                                    text = entry.detail,
                                    style = TraceTypography.metaCaption,
                                    color = colors.inkSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionItemRow(
    title: String,
    subtitle: String,
    statusLabel: String,
    needsAttention: Boolean = false,
    onAction: () -> Unit
) {
    val colors = LocalTraceColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .applePressable(enableHaptic = true, onClick = onAction)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(text = title, style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
            Text(text = subtitle, style = TraceTypography.metaCaption, color = colors.inkSecondary)
        }
        Text(
            text = statusLabel,
            style = TraceTypography.sectionLabel,
            color = if (needsAttention) colors.warningRed else colors.accentTeal,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun CaptureFeatureSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = LocalTraceColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = title,
                style = TraceTypography.bodyPrimary,
                color = colors.inkPrimary
            )
            Text(
                text = subtitle,
                style = TraceTypography.metaCaption,
                color = colors.inkSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = traceSwitchColors()
        )
    }
}

@Composable
private fun SandboxButton(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalTraceColors.current
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceSub)
            .applePressable(enableHaptic = true, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = TraceTypography.sectionLabel,
            color = colors.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
