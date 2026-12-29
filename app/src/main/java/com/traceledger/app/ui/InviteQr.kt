package com.traceledger.app.ui

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

internal fun decodeQrPixels(pixels: IntArray, width: Int, height: Int): String? {
    val source = RGBLuminanceSource(width, height, pixels)
    val reader = QRCodeReader()
    for (image in listOf(source, source.invert())) {
        try {
            val bitmap = BinaryBitmap(HybridBinarizer(image))
            return reader.decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true)).text
        } catch (_: ReaderException) {
            // 深色背景二维码再尝试一次反色识别。
        }
    }
    return null
}
