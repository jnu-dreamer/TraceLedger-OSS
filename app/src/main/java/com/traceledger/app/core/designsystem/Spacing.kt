package com.traceledger.app.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp

/**
 * 精密空间栅格与同心圆角几何系统（融合 Linear iter3: gutter 16 / panel 14 / chip 6 / row-icon 7 / group-gap 22）。
 */
object TraceSpacing {
    val PageHorizontal: Dp = 16.dp
    val SectionGap: Dp = 22.dp
    val CardGap: Dp = 10.dp
    val RowHeight: Dp = 56.dp
    val IconContainerSize: Dp = 30.dp
    val IconContainerRadius: Dp = 7.dp
    val InsetDividerStart: Dp = 56.dp
    val AmountMinWidth: Dp = 76.dp
    val HairlineWidth: Dp = 0.6.dp

    // 精密几何圆角（告别肥厚气泡圆角）
    val ChipRadius: Dp = 6.dp
    val CardRadius: Dp = 14.dp
    val PanelRadius: Dp = 14.dp
    val SheetRadius: Dp = 24.dp
    val SegmentOuterRadius: Dp = 10.dp
    val SegmentPadding: Dp = 3.dp
    val SegmentInnerRadius: Dp = concentricInner(SegmentOuterRadius, SegmentPadding)

    /**
     * 同心圆角公式（Emil Kowalski / Apple HIG）：
     * InnerRadius = OuterRadius - Padding，保证嵌套曲线严格平行不冲突。
     */
    fun concentricInner(outerRadius: Dp, padding: Dp): Dp =
        (outerRadius - padding).coerceAtLeast(4.dp)

    fun cardShape(radius: Dp = CardRadius): RoundedCornerShape = RoundedCornerShape(radius)
}
