package com.traceledger.app.ui

/** 横向保留整行，只解码当前分区。相邻分区重叠，避免截断边界上的商户名。 */
internal data class OcrReviewRegion(val top: Int, val bottom: Int, val sample: Int)

/** 先限制源图边长，再将解码结果的两边都限制到 1200 像素以内。 */
internal fun ocrReviewRegion(width: Int, height: Int, section: Int): OcrReviewRegion? {
    if (width !in 1..65535 || height !in 3..65535 || section !in 0..2) return null
    val band = (height * 2 + 4) / 5
    val top = (height - band) * section / 2
    var sample = 1
    while (maxOf(width, band) > 1200 * sample) sample *= 2
    return OcrReviewRegion(top, top + band, sample)
}
