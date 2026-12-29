package com.traceledger.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable

/** 四个主页面共享标题基线。标题旁仅保留上下文，操作固定在末端。 */
@Composable
internal fun MainHeader(
    title: String,
    context: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.semantics { heading() }, color = LocalTraceColors.current.inkPrimary,
            style = TraceTypography.titleLarge)
        Row(Modifier.weight(1f).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            context()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            content = actions)
    }
}

/** 二级标题尽量相对屏幕居中，窄屏或右侧操作较多时让出实际所需空间。 */
@Composable
internal fun DetailHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val colors = LocalTraceColors.current
    Layout(
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        content = {
            Row(
                Modifier.applePressable(enableHaptic = true, onClick = onBack)
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .heightIn(min = 48.dp).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(TraceIcons.Back, null, Modifier.size(19.dp), tint = colors.accentTeal)
                Text("返回", style = TraceTypography.bodyPrimary, color = colors.accentTeal)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically, content = actions)
            Text(title, Modifier.semantics { heading() }, style = TraceTypography.titleMedium,
                color = colors.inkPrimary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    ) { children, limits ->
        val loose = limits.copy(minWidth = 0, minHeight = 0)
        val back = children[0].measure(loose)
        val end = children[1].measure(loose.copy(maxWidth = limits.maxWidth / 2))
        val width = limits.maxWidth
        val left = back.width + 4.dp.roundToPx()
        val right = width - end.width - 4.dp.roundToPx()
        val label = children[2].measure(loose.copy(maxWidth = (right - left).coerceAtLeast(0)))
        val x = ((width - label.width) / 2).coerceIn(left, maxOf(left, right - label.width))
        val height = maxOf(limits.minHeight, back.height, end.height, label.height)
        layout(width, height) {
            back.placeRelative(0, (height - back.height) / 2)
            end.placeRelative(width - end.width, (height - end.height) / 2)
            label.placeRelative(x, (height - label.height) / 2)
        }
    }
}

@Composable
internal fun HeaderAction(label: String, onClick: () -> Unit) {
    Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .applePressable(enableHaptic = true, onClick = onClick)
        .semantics { role = Role.Button }, contentAlignment = Alignment.CenterEnd) {
        Text(label, color = LocalTraceColors.current.accentTeal, style = TraceTypography.bodyPrimary)
    }
}

/** 顶栏固定，独立滚动内容。检索页传入自己的列表位置，详情返回后继续浏览。 */
@Composable
internal fun DetailPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier,
    state: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    Column(modifier.fillMaxSize()) {
        DetailHeader(title, onBack, Modifier.padding(horizontal = TraceSpacing.PageHorizontal), actions)
        LazyColumn(
            state = state,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = TraceSpacing.PageHorizontal, end = TraceSpacing.PageHorizontal,
                top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(TraceSpacing.SectionGap),
            content = content
        )
    }
}
