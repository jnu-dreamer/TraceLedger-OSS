package com.traceledger.app.capture.ocr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 检查自动复核范围和截图像素上限，无需 Android 设备。 */
class MerchantReviewTest {
    @Test
    fun autoReviewOnlyTargetsShortChineseOrUncertainPaymentNames() {
        assertFalse(MerchantReview.shouldCheck("小河书店", 0.3f, automatic = true, payment = false))
        assertFalse(MerchantReview.shouldCheck("Oasis", 0.99f, automatic = true, payment = true))
        assertFalse(MerchantReview.shouldCheck("东街百货商业服务有限公司", 0.99f, automatic = true, payment = true))
        assertTrue(MerchantReview.shouldCheck("小河书店", 0.99f, automatic = true, payment = true))
        assertTrue(MerchantReview.shouldCheck("Oasis", 0.6f, automatic = true, payment = true))
        assertTrue(MerchantReview.shouldCheck("Oasis", 0f, automatic = false, payment = false))
    }

    @Test
    fun decodingRetainsNormalScreenshotsAndBoundsTallOrWideImages() {
        assertEquals(1, MerchantReview.sampleSize(1080, 1700))
        for ((width, height) in listOf(1440 to 90000, 72000 to 2000, 50000 to 50000)) {
            val sample = MerchantReview.sampleSize(width, height)
            val w = (width + sample - 1) / sample
            val h = (height + sample - 1) / sample
            assertTrue(w.toLong() * h <= 6_000_000)
            assertTrue(maxOf(w, h) <= 8192)
        }
    }

    @Test
    fun consistentFirstCropStopsImmediately() = runBlocking {
        var attempts = 0
        val checks = MerchantReview.checks("林间书屋") {
            attempts++
            "林间书屋"
        }
        assertEquals(1, attempts)
        assertEquals(emptyList<String>(), checks)
    }

    @Test
    fun disagreementUsesTwoScalesAndRetainsEvidenceIfSecondFails() = runBlocking {
        val scales = mutableSetOf<Int>()
        val checks = MerchantReview.checks("林间书屋") { scale ->
            scales.add(scale)
            if (scales.size == 2) throw IllegalStateException("识别失败")
            "林问书屋"
        }
        assertEquals(2, scales.size)
        assertEquals(listOf("林问书屋"), checks)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNeverConvertedToEmptyEvidence() {
        runBlocking {
            MerchantReview.checks("林间书屋") { throw CancellationException() }
        }
    }
}
