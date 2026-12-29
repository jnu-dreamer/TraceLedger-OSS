package com.traceledger.app.capture.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.traceledger.app.capture.permission.PermissionHealthChecker

/**
 * 手机重启或覆盖安装新版 APK 后，自动尝试恢复 NotificationListenerService 系统绑定。
 */
class ListenerKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (PermissionHealthChecker.isNotificationListenerEnabled(ctx)) {
                PaymentNotificationListenerService.forceRebindService(ctx)
            }
        }
    }
}
