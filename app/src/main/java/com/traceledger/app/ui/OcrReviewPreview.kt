package com.traceledger.app.ui

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 仅用户展开时读取临时授权的图片。离开前台、锁定或隐藏金额时随弹窗移出组合。 */
@Composable
internal fun OcrReviewPreview(uri: Uri) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
    val colors = LocalTraceColors.current
    var expanded by remember(uri) { mutableStateOf(false) }
    Text(
        text = if (expanded) "收起原图" else "对照原图",
        style = TraceTypography.sectionLabel,
        color = colors.accentTeal,
        modifier = Modifier.applePressable { expanded = !expanded }.padding(vertical = 8.dp)
    )
    if (!expanded) return

    val resolver = LocalContext.current.applicationContext.contentResolver
    val decoderLock = remember { Mutex() }
    var section by remember(uri) { mutableIntStateOf(0) }
    AppleSegmentedControl(
        options = listOf("上部", "中部", "下部"),
        selectedIndex = section,
        onSelect = { section = it },
        modifier = Modifier.fillMaxWidth()
    )
    val selected = section
    key(uri, selected) {
        val result by produceState<Result<ImageBitmap>?>(null) {
            value = withContext(Dispatchers.IO) {
                decoderLock.withLock {
                    runCatching { decodeSection(resolver, uri, selected) }
                }
            }
        }
        val bitmap = result?.getOrNull()
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "支付截图局部",
                modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)
            )
        } else {
            Text(
                text = if (result == null) "正在读取原图…" else "无法预览这张图片，可继续核对文字",
                style = TraceTypography.metaCaption,
                color = colors.inkSecondary
            )
        }
    }
}

/** 兼容 API 29 的区域解码。拒绝无界输入，读取失败时不回退到整图解码。 */
@Suppress("DEPRECATION")
private fun decodeSection(resolver: ContentResolver, uri: Uri, section: Int): ImageBitmap {
    return requireNotNull(resolver.openFileDescriptor(uri, "r")).use { file ->
        require(file.statSize in 1L..32L * 1024 * 1024)
        val decoder = requireNotNull(BitmapRegionDecoder.newInstance(file.fileDescriptor, false))
        try {
            val region = requireNotNull(ocrReviewRegion(decoder.width, decoder.height, section))
            val rect = Rect(0, region.top, decoder.width, region.bottom)
            val options = BitmapFactory.Options().apply { inSampleSize = region.sample }
            requireNotNull(decoder.decodeRegion(rect, options)).asImageBitmap()
        } finally {
            decoder.recycle()
        }
    }
}
