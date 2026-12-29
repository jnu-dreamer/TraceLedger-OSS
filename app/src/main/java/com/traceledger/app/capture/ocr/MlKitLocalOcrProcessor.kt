package com.traceledger.app.capture.ocr

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.ReceiptOcrParser
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.min

data class OcrRecognitionResult(
    val rawLines: List<String>,
    val isPaymentScreenshot: Boolean,
    val parsedDraft: ParsedDraft?
)

/**
 * L3 万能兜底通道：Google ML Kit 中文离线 OCR 识别器。
 * 全程在设备本地完成图像文字提取，无需上传支付截图到任何服务器。
 */
class MlKitLocalOcrProcessor(
    private val receiptParser: ReceiptOcrParser = ReceiptOcrParser()
) {
    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    suspend fun recognizeFromUri(
        context: Context,
        imageUri: Uri,
        requirePaymentFeature: Boolean = false
    ): OcrRecognitionResult {
        val image = InputImage.fromFilePath(context, imageUri)
        val visionText = suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { e ->
                    if (cont.isActive) cont.resumeWithException(e)
                }
        }

        val allLines = visionText.textBlocks.flatMap { it.lines }
        val rawImgHeight = image.height.takeIf { it > 0 }
            ?: allLines.maxOfOrNull { it.boundingBox?.bottom ?: 0 }
            ?: 0
        val statusBarCutY = rawImgHeight * 0.048f

        // 1. 物理裁除顶部系统状态栏区域（时间/网速/VPN/图标误识如「喜A」）
        val filteredLines = allLines.filter { line ->
            val text = line.text.trim()
            if (text.isEmpty()) return@filter false
            val box = line.boundingBox
            if (rawImgHeight > 0 && box != null && box.centerY() < statusBarCutY) {
                return@filter false
            }
            true
        }

        // 2. 按视觉坐标从上到下排序，同行再按从左到右聚类排序（不依赖 ML Kit 文本块分段顺序）
        val lines = sortLinesInReadingOrder(filteredLines)

        val isPayment = receiptParser.isLikelyPaymentScreenshot(lines)
        val draft = if (!requirePaymentFeature || isPayment) {
            receiptParser.parseOcrLines(lines)
        } else {
            null
        }
        return OcrRecognitionResult(
            rawLines = lines,
            isPaymentScreenshot = isPayment,
            parsedDraft = draft
        )
    }

    private fun sortLinesInReadingOrder(rawLines: List<Text.Line>): List<String> {
        if (rawLines.isEmpty()) return emptyList()
        data class IndexedBox(val text: String, val box: Rect?, val centerY: Int, val left: Int, val height: Int)

        val items = rawLines.map { line ->
            val box = line.boundingBox
            IndexedBox(
                text = line.text.trim(),
                box = box,
                centerY = box?.centerY() ?: Int.MAX_VALUE,
                left = box?.left ?: 0,
                height = box?.height()?.coerceAtLeast(12) ?: 24
            )
        }.sortedBy { it.centerY }

        val visualRows = mutableListOf<MutableList<IndexedBox>>()
        for (item in items) {
            val currentRow = visualRows.lastOrNull()
            if (currentRow == null) {
                visualRows.add(mutableListOf(item))
            } else {
                val anchor = currentRow.first()
                val sameRowThreshold = min(anchor.height, item.height) * 0.55f
                if (item.box != null && anchor.box != null && abs(item.centerY - anchor.centerY) <= sameRowThreshold) {
                    currentRow.add(item)
                } else {
                    visualRows.add(mutableListOf(item))
                }
            }
        }

        return visualRows.flatMap { row ->
            row.sortedBy { it.left }.map { it.text }
        }
    }
}
