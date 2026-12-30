package com.traceledger.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用样图尺寸验证分区覆盖，不访问相册或真实截图。 */
class OcrReviewRegionTest {
    @Test
    fun sectionsOverlapSoMerchantOnBoundaryRemainsReadable() {
        val regions = (0..2).map { checkNotNull(ocrReviewRegion(1080, 1700, it)) }
        assertEquals(0, regions.first().top)
        assertEquals(1700, regions.last().bottom)
        assertTrue(regions.all { it.bottom - it.top < 850 && it.sample == 1 })
        regions.zipWithNext().forEach { (a, b) ->
            assertTrue(a.top < b.top && a.bottom > b.top && a.bottom < b.bottom)
        }
    }

    @Test
    fun largeImagesUsePowerOfTwoSamplingOnBothAxes() {
        for ((width, height) in listOf(12000 to 4000, 2160 to 30000)) {
            val region = checkNotNull(ocrReviewRegion(width, height, 1))
            assertTrue(region.sample > 1)
            assertEquals(0, region.sample and (region.sample - 1))
            assertTrue(width <= 1200 * region.sample)
            assertTrue(region.bottom - region.top <= 1200 * region.sample)
        }
    }

    @Test
    fun invalidDimensionsAndUnknownSectionDoNotDecode() {
        assertNull(ocrReviewRegion(0, 1700, 1))
        assertNull(ocrReviewRegion(1080, Int.MAX_VALUE, 0))
        assertNull(ocrReviewRegion(1080, 1700, 3))
    }
}
