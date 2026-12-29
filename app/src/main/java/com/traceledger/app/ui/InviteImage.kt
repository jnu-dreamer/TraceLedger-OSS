package com.traceledger.app.ui

import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.net.Uri

/** 只读取用户选择的内容，不取文件路径，不保存原图。在 IO 调度器上执行。 */
internal fun decodeInviteImage(resolver: ContentResolver, uri: Uri): String? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    return try {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val edge = maxOf(info.size.width, info.size.height)
            if (edge > 2048) decoder.setTargetSampleSize((edge - 1) / 2048 + 1)
        }
        try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            decodeQrPixels(pixels, width, height)
        } finally {
            bitmap.recycle()
        }
    } catch (_: Exception) {
        null
    }
}
