package com.traceledger.app.capture.permission

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.traceledger.app.capture.accessibility.PaymentAccessibilityService
import com.traceledger.app.capture.notification.PaymentNotificationListenerService

/**
 * OnePlus 12 (ColorOS) 专属权限健康体检状态快照。
 */
data class PermissionHealthState(
    val notificationListenerGranted: Boolean = false,
    val overlayGranted: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val mediaImagesGranted: Boolean = false,
    val accessibilityGranted: Boolean = false
) {
    val coreAutoCaptureReady: Boolean
        get() = notificationListenerGranted

    val allHealthy: Boolean
        get() = notificationListenerGranted && overlayGranted && batteryOptimizationIgnored
}

object PermissionHealthChecker {

    fun inspect(context: Context): PermissionHealthState = PermissionHealthState(
        notificationListenerGranted = isNotificationListenerEnabled(context),
        overlayGranted = Settings.canDrawOverlays(context),
        batteryOptimizationIgnored = isIgnoringBatteryOptimizations(context),
        mediaImagesGranted = isMediaImagesGranted(context),
        accessibilityGranted = isAccessibilityServiceEnabled(context)
    )

    fun mediaImagesPermissionName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun isMediaImagesGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, mediaImagesPermissionName()) == PackageManager.PERMISSION_GRANTED

    fun isPostNotificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        if (NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) {
            return true
        }
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            .orEmpty()
        val expected = ComponentName(context, PaymentNotificationListenerService::class.java).flattenToString()
        val shortExpected = ComponentName(context, PaymentNotificationListenerService::class.java).flattenToShortString()
        return enabled.split(':').any { it == expected || it == shortExpected || it.contains(context.packageName) }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun openNotificationListenerSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openOverlaySettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openBatterySettings(context: Context) {
        if (!isIgnoringBatteryOptimizations(context)) {
            // 仅由用户点击权限页发起，是否允许由系统弹窗确认。
            val request = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", context.packageName, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(request) }.isSuccess) return

            // 部分系统没有单应用授权页，回退至系统列表。
            val settings = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(settings) }.isSuccess) {
                return
            }
        }
        // 已允许后台运行或系统未提供该列表时，保留应用详情页的耗电管理入口。
        openAppDetailsSettings(context)
    }

    /**
     * 打开应用详情页，方便 OnePlus 12 (Android 14/15) 点击右上角三点「允许受限制的设置」。
     */
    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /**
     * 尝试打开 OnePlus / OPPO ColorOS 自启动管理页面，不可用时优雅回退至应用详情页。
     */
    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val full = ComponentName(context, PaymentAccessibilityService::class.java).flattenToString()
        val short = ComponentName(context, PaymentAccessibilityService::class.java).flattenToShortString()
        return enabled.split(':').any { it == full || it == short || it.contains("PaymentAccessibilityService") }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openColorOsAutoStartSettings(context: Context) {
        val candidates = listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
        )
        for (cn in candidates) {
            val intent = Intent().apply {
                component = cn
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return
            }
        }
        openAppDetailsSettings(context)
    }
}
