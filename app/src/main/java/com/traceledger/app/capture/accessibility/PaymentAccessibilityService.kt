package com.traceledger.app.capture.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.domain.parser.AccessibilityPageParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 可选严格白名单无障碍页面自动捕获服务（默认关闭）：
 * - 系统层 packageNames 与服务内白名单双重隔离，仅监听微信与支付宝；
 * - 全程仅在内存读取可见非密码节点文本，绝不读取输入框密码、绝不点击、绝不上传页面文本；
 * - 命中完成态结果页（支付成功 / 红包领取 / 转账收款）后接入 CaptureCoordinator 统一去重与 L0 确认。
 */
class PaymentAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val recentSignatures = ConcurrentHashMap<String, Long>()
    private var debounceJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isServiceConnected.value = true
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        _isServiceConnected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _isServiceConnected.value = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        debounceJob?.cancel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val app = application as? TraceLedgerApplication ?: return
        if (!app.themePresetStore.accessibilityCaptureEnabled.value) return
        if (!app.captureCoordinator.autoCaptureEnabled) return

        val pkg = event?.packageName?.toString() ?: return
        if (pkg !in AccessibilityPageParser.ALLOWED_PACKAGES) return

        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(350L)
            val root = runCatching { rootInActiveWindow }.getOrNull() ?: return@launch
            val texts = try {
                collectVisibleTexts(root)
            } finally {
                @Suppress("DEPRECATION")
                runCatching { root.recycle() }
            }
            if (texts.isEmpty()) return@launch

            val draft = AccessibilityPageParser.parse(
                packageName = pkg,
                rawTexts = texts,
                timestamp = System.currentTimeMillis()
            ) ?: return@launch

            // 120 秒冷却去重：防止停留在同一个红包/支付结果页时重复触发
            val sig = "$pkg|${draft.type.name}|${draft.amountCents}|${draft.merchant}"
            val now = System.currentTimeMillis()
            val lastSeen = recentSignatures[sig]
            if (lastSeen != null && now - lastSeen < 120_000L) {
                return@launch
            }
            recentSignatures[sig] = now
            if (recentSignatures.size > 64) {
                recentSignatures.entries.removeIf { now - it.value > 180_000L }
            }

            app.captureCoordinator.processParsedDraft(draft)
        }
    }

    private fun collectVisibleTexts(root: AccessibilityNodeInfo): List<String> {
        val collected = ArrayList<String>(48)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 180) {
            val node = queue.removeFirst()
            visited++

            val shouldSkip = node.isPassword || !node.isVisibleToUser
            if (!shouldSkip) {
                val txt = node.text?.toString()?.trim().orEmpty()
                if (txt.isNotEmpty()) collected += txt
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (desc.isNotEmpty() && desc != txt) collected += desc

                val childCount = node.childCount
                for (i in 0 until childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.addLast(child)
                }
            }
            if (node != root) {
                @Suppress("DEPRECATION")
                runCatching { node.recycle() }
            }
        }
        while (queue.isNotEmpty()) {
            val leftover = queue.removeFirst()
            if (leftover != root) {
                @Suppress("DEPRECATION")
                runCatching { leftover.recycle() }
            }
        }
        return collected
    }

    companion object {
        private val _isServiceConnected = MutableStateFlow(false)
        val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()
    }
}
