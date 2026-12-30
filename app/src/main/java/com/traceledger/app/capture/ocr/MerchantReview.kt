package com.traceledger.app.capture.ocr

import kotlinx.coroutines.CancellationException

/** 决定是否局部复核，并控制首轮解码的像素预算。 */
internal object MerchantReview {
    /** 中文短名即使整行置信度高，仍可能存在单字误读。零分也可能表示模型未提供置信度。 */
    fun shouldCheck(name: String, confidence: Float, automatic: Boolean, payment: Boolean): Boolean {
        if (!automatic) return true
        if (!payment) return false
        val shortChineseName = name.length <= 8 && name.any { it in '一'..'鿿' }
        return shortChineseName || (confidence > 0f && confidence < 0.85f)
    }

    /** 首次复核无分歧时立即停止。第二次失败也保留第一次的异读，取消信号继续上抛。 */
    suspend fun checks(original: String, read: suspend (Int) -> String?): List<String> {
        val results = mutableListOf<String>()
        for (height in listOf(96, 44)) {
            val name = try {
                read(height)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                break
            }
            if (name == null || name == original) break
            results.add(name)
        }
        return results
    }

    /** 在分配位图前限制长边和总像素数，用 Long 防止超长截图的面积溢出。 */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (true) {
            val w = (width.toLong() + sample - 1) / sample
            val h = (height.toLong() + sample - 1) / sample
            if (maxOf(w, h) <= 8192 && w * h <= 6_000_000) return sample
            sample *= 2
        }
    }
}
