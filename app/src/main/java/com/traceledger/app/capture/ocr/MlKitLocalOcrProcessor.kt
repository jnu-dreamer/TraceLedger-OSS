package com.traceledger.app.capture.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.ReceiptOcrParser
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 原始行始终来自首轮整图识别，复核意见只进入草稿。 */
data class OcrRecognitionResult(
    val rawLines: List<String>,
    val isPaymentScreenshot: Boolean,
    val parsedDraft: ParsedDraft?
)

/** L3 离线识别。整图只解码一次，商户复核只读取原位图中的一行。 */
class MlKitLocalOcrProcessor(
    private val receiptParser: ReceiptOcrParser = ReceiptOcrParser()
) {
    private val recognitionLock = Mutex()

    /** 同一实例串行处理手动与自动识别，限制同时存活的截图数量。 */
    suspend fun recognizeFromUri(
        context: Context,
        imageUri: Uri,
        requirePaymentFeature: Boolean = false
    ): OcrRecognitionResult = withContext(Dispatchers.IO) {
        recognitionLock.withLock {
            val source = ImageDecoder.createSource(context.contentResolver, imageUri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(MerchantReview.sampleSize(info.size.width, info.size.height))
            }
            try {
                TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()).use {
                    recognize(it, bitmap, requirePaymentFeature)
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private suspend fun recognize(
        recognizer: TextRecognizer,
        bitmap: Bitmap,
        automatic: Boolean
    ): OcrRecognitionResult {
        val text = recognizer.read(bitmap)
        val statusBarCutY = min(bitmap.height * 0.048f, bitmap.width * 0.10f)
        val rows = sortLinesInReadingOrder(text.textBlocks.flatMap { it.lines }.filter { line ->
            line.text.isNotBlank() && (line.boundingBox?.centerY() ?: Int.MAX_VALUE) >= statusBarCutY
        })
        val lines = rows.map { it.text.trim() }
        val payment = receiptParser.isLikelyPaymentScreenshot(lines)
        if (automatic && !payment) return OcrRecognitionResult(lines, false, null)

        val first = receiptParser.parseForReview(lines)
        val draft = first?.draft
        val row = first?.merchantLineIndex?.let(rows::getOrNull)
        val box = row?.boundingBox
        if (draft == null || row == null || box == null || box.isEmpty ||
            !MerchantReview.shouldCheck(draft.merchant, row.confidence, automatic, payment)
        ) {
            return OcrRecognitionResult(lines, payment, draft)
        }

        val checks = MerchantReview.checks(draft.merchant) { height ->
            val crop = merchantCrop(bitmap, box, height) ?: return@checks null
            try {
                val line = recognizer.read(crop).textBlocks.flatMap { it.lines }.singleOrNull()
                line?.let { receiptParser.checkedName(draft.merchant, it.text.trim()) }
            } finally {
                crop.recycle()
            }
        }
        val reviewed = if (checks.isEmpty()) draft else {
            receiptParser.parseForReview(lines, draft.occurredAt, merchantChecks = checks)?.draft ?: draft
        }
        return OcrRecognitionResult(lines, payment, reviewed)
    }

    /** 直接将原图的商户区域绘制到有上限的小图，留白防止字形被边框截断。 */
    private fun merchantCrop(source: Bitmap, box: Rect, textHeight: Int): Bitmap? {
        val region = Rect(box)
        val margin = box.height() / 3
        region.inset(-margin, -margin)
        if (!region.intersect(0, 0, source.width, source.height)) return null
        val scale = minOf(96f / box.height(), 1536f / region.width(), 192f / region.height()) * (textHeight / 96f)
        val width = (region.width() * scale).roundToInt()
        val height = (region.height() * scale).roundToInt()
        if (min(width, height) < 32) return null
        val crop = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(crop).drawBitmap(source, region, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        return crop
    }

    /** ML Kit 任务无法随协程取消。等到任务完成再回收输入，取消后不再启动下一轮。 */
    private suspend fun TextRecognizer.read(bitmap: Bitmap): Text {
        currentCoroutineContext().ensureActive()
        val result = suspendCoroutine<Text> { continuation ->
            process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                when {
                    task.isCanceled -> continuation.resumeWithException(CancellationException())
                    task.isSuccessful -> continuation.resume(task.result)
                    else -> continuation.resumeWithException(task.exception ?: IllegalStateException("本地识别失败"))
                }
            }
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    /** 按坐标聚合视觉行，保留每个识别结果的边界和置信度。 */
    private fun sortLinesInReadingOrder(rawLines: List<Text.Line>): List<Text.Line> {
        val sorted = rawLines.sortedBy { it.boundingBox?.centerY() ?: Int.MAX_VALUE }
        val rows = mutableListOf<MutableList<Text.Line>>()
        for (line in sorted) {
            val row = rows.lastOrNull()
            val anchor = row?.first()?.boundingBox
            val box = line.boundingBox
            if (row != null && anchor != null && box != null &&
                abs(box.centerY() - anchor.centerY()) <= min(anchor.height(), box.height()).coerceAtLeast(12) * 0.55f
            ) {
                row.add(line)
            } else {
                rows.add(mutableListOf(line))
            }
        }
        return rows.flatMap { row -> row.sortedBy { it.boundingBox?.left ?: 0 } }
    }
}
