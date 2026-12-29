package com.traceledger.app.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class InviteQrTest {
    @Test fun readsOfflineQrFromPaddedImageAndRejectsBlankImages() {
        val text = "https://ledger.example.org/#invite=" + "a_-".repeat(9)
        val qr = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 240, 240)
        val pixels = IntArray(400 * 600) { -1 }
        assertNull(decodeQrPixels(pixels, 400, 600))
        for (y in 0 until 240) for (x in 0 until 240) {
            if (qr[x, y]) pixels[(y + 70) * 400 + x + 80] = 0xff000000.toInt()
        }
        assertEquals(text, decodeQrPixels(pixels, 400, 600))
    }
}
