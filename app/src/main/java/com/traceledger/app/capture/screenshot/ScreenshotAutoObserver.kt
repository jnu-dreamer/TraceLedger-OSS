package com.traceledger.app.capture.screenshot

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.traceledger.app.capture.CaptureCoordinator
import com.traceledger.app.capture.ocr.MlKitLocalOcrProcessor
import com.traceledger.app.capture.permission.PermissionHealthChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * L3 截屏自动监听引擎（适配 OnePlus 12 / ColorOS）。
 *
 * 工作机制：
 * 1. 注册 MediaStore.Images.Media ContentObserver 监听系统相册新增图片；
 * 2. 过滤 IS_PENDING=0（避免读到半张图）且路径位于 Screenshots / 截屏 目录、生成于 15 秒内的新图；
 * 3. 调用 Google ML Kit 中文离线 OCR + ReceiptOcrParser.isLikelyPaymentScreenshot 强门控；
 * 4. 仅当确认为支付账单截图时自动入库（复用去重引擎）并弹出 L0 极客石墨 4 秒确认悬浮窗。
 */
class ScreenshotAutoObserver(
    private val appContext: Context,
    private val ocrProcessor: MlKitLocalOcrProcessor,
    private val captureCoordinator: CaptureCoordinator
) {
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val processedIds = Collections.synchronizedSet(LinkedHashSet<Long>())

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    @Volatile
    private var registered = false

    private val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (!_enabled.value || !captureCoordinator.autoCaptureEnabled) return
            if (!PermissionHealthChecker.isMediaImagesGranted(appContext)) return
            scope.launch {
                // 等待 ColorOS 完成截图文件落盘，避免读取到空帧
                delay(450L)
                inspectLatestScreenshot()
            }
        }
    }

    fun setEnabled(enable: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enable).apply()
        _enabled.value = enable
        if (enable) {
            startIfPermitted()
        } else {
            stop()
        }
    }

    fun startIfPermitted() {
        if (!_enabled.value || registered) return
        if (!PermissionHealthChecker.isMediaImagesGranted(appContext)) return
        runCatching {
            appContext.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                contentObserver
            )
            registered = true
        }
    }

    fun stop() {
        if (!registered) return
        runCatching {
            appContext.contentResolver.unregisterContentObserver(contentObserver)
        }
        registered = false
    }

    private suspend fun inspectLatestScreenshot() {
        if (!_enabled.value || !captureCoordinator.autoCaptureEnabled) return
        val candidate = queryNewestScreenshot() ?: return
        if (!processedIds.add(candidate.mediaId)) return
        if (processedIds.size > 40) {
            processedIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        }

        val ocr = runCatching {
            ocrProcessor.recognizeFromUri(
                context = appContext,
                imageUri = candidate.uri,
                requirePaymentFeature = true
            )
        }.onFailure { err ->
            captureCoordinator.recordExternalAudit(
                sourcePackage = "ocr.screenshot",
                outcome = "截屏识别异常",
                detail = err.message ?: "无法读取截屏图像"
            )
        }.getOrNull() ?: return

        if (ocr.isPaymentScreenshot && ocr.parsedDraft == null) {
            captureCoordinator.recordExternalAudit(
                sourcePackage = "ocr.screenshot",
                outcome = "截屏识别未解析",
                detail = ocr.rawLines.take(4).joinToString(" / ").ifBlank { "无有效文本行" }
            )
            return
        }

        if (!_enabled.value || !captureCoordinator.autoCaptureEnabled) return
        val draft = ocr.parsedDraft ?: return
        val result = captureCoordinator.processParsedDraft(draft, showOverlay = true)
        if (result.outcome == com.traceledger.app.capture.OCR_REVIEW_NEEDED) {
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    appContext, "截图未入账，请在「截图记账」中选图核对", android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private data class ScreenshotEntry(val mediaId: Long, val uri: Uri)

    private fun queryNewestScreenshot(): ScreenshotEntry? {
        val projection = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.RELATIVE_PATH)
            add(MediaStore.Images.Media.IS_PENDING)
        }.toTypedArray()

        val cutoffSec = (System.currentTimeMillis() / 1000L) - 15L
        val selection = "${MediaStore.Images.Media.DATE_ADDED} >= ?"
        val selectionArgs = arrayOf(cutoffSec.toString())
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        return runCatching {
            appContext.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val relPathCol = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                val pendingCol = cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)

                while (cursor.moveToNext()) {
                    if (pendingCol >= 0 && cursor.getInt(pendingCol) != 0) continue
                    val name = cursor.getString(nameCol).orEmpty().lowercase()
                    val relPath = if (relPathCol >= 0) cursor.getString(relPathCol).orEmpty().lowercase() else ""
                    val isScreenshot = relPath.contains("screenshot") ||
                        relPath.contains("截屏") ||
                        name.contains("screenshot") ||
                        name.contains("screen_capture") ||
                        name.contains("截屏")
                    if (!isScreenshot) continue

                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    return@use ScreenshotEntry(id, uri)
                }
                null
            }
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "traceledger_screenshot_auto"
        private const val KEY_ENABLED = "auto_screenshot_ocr_enabled"
    }
}
