package com.traceledger.app.ui.charts

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.math.min
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceMotion
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.model.CategoryBreakdown
import com.traceledger.app.ui.HeatmapDayCell
import com.traceledger.app.ui.TrendBarPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 1. P1 周期收支结余与环比对比卡（参考蜜蜂记账总览 + Apple Wallet 克制视觉）。
 */
@Composable
fun IncomeExpenseBalanceCard(
    periodTitle: String,
    expenseCents: Long,
    incomeCents: Long,
    refundCents: Long,
    prevPeriodExpenseCents: Long,
    transactionCount: Int,
    averageExpenseCents: Long?,
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val balanceCents = incomeCents - expenseCents
    val savingsRatePct = if (incomeCents > 0L) {
        ((balanceCents * 100.0) / incomeCents.toDouble()).roundToInt()
    } else null

    val momText = when {
        prevPeriodExpenseCents <= 0L && expenseCents > 0L -> "上期无支出"
        prevPeriodExpenseCents <= 0L -> "与上期持平"
        else -> {
            val diffPct = (((expenseCents - prevPeriodExpenseCents) * 100.0) / prevPeriodExpenseCents.toDouble()).roundToInt()
            when {
                diffPct > 0 -> "较上期 +$diffPct%"
                diffPct < 0 -> "较上期 $diffPct%"
                else -> "与上期持平"
            }
        }
    }
    val momWarn = prevPeriodExpenseCents > 0L && expenseCents > prevPeriodExpenseCents

    val totalVolume = (expenseCents.toDouble() + incomeCents.toDouble()).coerceAtLeast(1.0)
    val expenseRatio = ((expenseCents / totalVolume).toFloat()).coerceIn(0f, 1f)
    val incomeRatio = ((incomeCents / totalVolume).toFloat()).coerceIn(0f, 1f)

    GroupedSurfaceCard(modifier = modifier, radius = TraceSpacing.PanelRadius) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$periodTitle · 共 $transactionCount 笔",
                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary
                )
                Text(
                    text = if (masked) "已隐藏" else momText,
                    style = TraceTypography.monoCaption,
                    color = if (momWarn && !masked) colors.warningRed else colors.accentTeal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (momWarn && !masked) colors.warningRed.copy(alpha = 0.12f) else colors.accentSoft)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            val metrics = listOf(
                SummaryMetric("净支出", if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(expenseCents)}",
                    if (masked) colors.inkPrimary else colors.accentTeal),
                SummaryMetric("总收入", if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(incomeCents)}",
                    colors.incomeGreen),
                SummaryMetric(savingsRatePct?.takeUnless { masked }?.let { "结余 ($it%)" } ?: "净结余",
                    if (masked) "¥****" else "¥" + MoneyFormatter.formatSigned(balanceCents, showPlusForPositive = false),
                    if (balanceCents < 0L && !masked) colors.warningRed else colors.inkPrimary)
            )
            SummaryMetrics(metrics)

            if (!masked && (expenseCents > 0L || incomeCents > 0L)) {
                Row(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (expenseCents > 0L) Box(Modifier.weight(expenseRatio).fillMaxHeight().background(colors.accentTeal))
                    if (incomeCents > 0L) Box(Modifier.weight(incomeRatio).fillMaxHeight().background(colors.incomeGreen))
                }
                val note = if (refundCents > 0L) "已冲抵退款 ¥" + MoneyFormatter.formatUnsigned(refundCents)
                    else averageExpenseCents?.let { "支出笔均 ¥" + MoneyFormatter.formatUnsigned(it) }
                if (note != null) Text(note, style = TraceTypography.metaCaption, color = colors.inkSecondary)
            }
        }
    }
}

private data class SummaryMetric(val label: String, val value: String, val color: Color)

/** 金额和比例必须完整可读。窄屏、大字号或长金额下改为逐行展示。 */
@Composable
private fun SummaryMetrics(metrics: List<SummaryMetric>) {
    val colors = LocalTraceColors.current
    val measurer = rememberTextMeasurer()
    val gap = 10.dp
    val inset = 2.dp
    val surface = Modifier.padding(inset)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = with(LocalDensity.current) {
            (constraints.maxWidth - gap.roundToPx() * (metrics.size - 1)) / metrics.size - inset.roundToPx() * 2
        }
        val fits = metrics.all { metric ->
            measurer.measure(metric.label, TraceTypography.metaCaption).size.width <= available &&
                measurer.measure(metric.value, TraceTypography.listAmount).size.width <= available
        }
        if (fits) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                metrics.forEach { metric ->
                    Column(Modifier.weight(1f).then(surface), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(metric.label, style = TraceTypography.metaCaption, color = colors.inkSecondary)
                        Text(metric.value, style = TraceTypography.listAmount, color = metric.color)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().then(surface), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                metrics.forEach { metric ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(metric.label, Modifier.weight(1f).padding(end = 8.dp),
                            style = TraceTypography.metaCaption, color = colors.inkSecondary)
                        Text(metric.value, style = TraceTypography.listAmount, color = metric.color)
                    }
                }
            }
        }
    }
}

/** 触控与横轴标签共用同一分格，选中金额只在图表标题中显示。 */
@Composable
fun InteractiveTrendChartCard(
    title: String,
    points: List<TrendBarPoint>,
    showIncomeSeries: Boolean,
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var chartStyleIndex by rememberSaveable { mutableIntStateOf(0) } // 0 折线，1 柱状

    val uiSpring = remember { spring<Float>(dampingRatio = 0.80f, stiffness = 186.6f) }
    val barSpring = remember { spring<Float>(dampingRatio = 0.64f, stiffness = 117.4f) }
    val staggerMs = 42L

    val activeValues = remember(points, showIncomeSeries) {
        points.map { if (showIncomeSeries) it.incomeCents else it.expenseCents }
    }
    val maxVal = (activeValues.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val nonZero = activeValues.filter { it > 0L }
    val avgVal = if (nonZero.isNotEmpty()) (nonZero.sumOf { it.toBigInteger() } / nonZero.size.toBigInteger()).toLong() else 0L
    val lineColor = if (showIncomeSeries) colors.incomeGreen else colors.accentTeal

    // 默认选中峰值柱（若均为空则选首柱）
    val peakIdx = remember(activeValues) {
        activeValues.indices.maxByOrNull { activeValues[it] } ?: 0
    }
    var selectedIdx by remember(points, showIncomeSeries) { mutableIntStateOf(peakIdx) }
    var lastRangeSignature by remember { mutableStateOf(Pair(points.size, showIncomeSeries)) }

    // 复用最多 12 个柱高度 Animatable 与选中高亮 Animatable，保障周(7)/月(5)/年(12)切换真形变不断档
    val maxSlots = 12
    val barRatios = remember { List(maxSlots) { Animatable(0f) } }
    val barActiveStates = remember { List(maxSlots) { Animatable(0f) } }
    val lineAnimProgress = remember(points, showIncomeSeries) { Animatable(0.15f) }


    LaunchedEffect(points, showIncomeSeries, chartStyleIndex) {
        val currentSig = Pair(points.size, showIncomeSeries)
        val rangeChanged = currentSig != lastRangeSignature
        lastRangeSignature = currentSig

        if (chartStyleIndex == 0) {
            lineAnimProgress.snapTo(0.15f)
            lineAnimProgress.animateTo(1f, TraceMotion.appleSpring())
        } else {
            val targetPeak = activeValues.indices.maxByOrNull { activeValues[it] } ?: 0
            if (selectedIdx !in activeValues.indices || rangeChanged) {
                selectedIdx = targetPeak
            }
            activeValues.forEachIndexed { i, v ->
                if (i < maxSlots) {
                    val targetRatio = (v.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    launch {
                        delay(i * staggerMs)
                        barRatios[i].animateTo(targetRatio, barSpring)
                    }
                }
            }
        }
    }

    LaunchedEffect(selectedIdx, activeValues, chartStyleIndex) {
        if (chartStyleIndex != 1) return@LaunchedEffect
        for (i in 0 until maxSlots) {
            val target = if (i == selectedIdx) 1f else 0f
            launch { barActiveStates[i].animateTo(target, uiSpring) }
        }
    }

    val activePoint = selectedIdx.takeIf { it in points.indices }?.let { points[it] }
    val headlineLabel = activePoint?.let {
        val period = if (points.size == 7 && it.label.length == 1) "周${it.label}" else it.label
        "$period · ${if (showIncomeSeries) "收入" else "支出"}"
    } ?: title
    val headlineAmount = when {
        masked -> "¥****"
        activePoint != null -> {
            val v = if (showIncomeSeries) activePoint.incomeCents else activePoint.expenseCents
            "¥${MoneyFormatter.formatUnsigned(v)}"
        }
        else -> "均值 ¥${MoneyFormatter.formatUnsigned(avgVal)}"
    }

    GroupedSurfaceCard(modifier = modifier, radius = TraceSpacing.PanelRadius) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = headlineLabel,
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = headlineAmount,
                        style = TraceTypography.titleLarge,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                AppleSegmentedControl(
                    options = listOf("折线", "柱状"),
                    selectedIndex = chartStyleIndex,
                    onSelect = { chartStyleIndex = it },
                    height = 30.dp,
                    modifier = Modifier.width(104.dp)
                )
            }

            if (points.isEmpty()) {
                Text(
                    text = "当前周期暂无趋势数据",
                    style = TraceTypography.metaCaption,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = 20.dp)
                )
            } else {
                val guideColor = colors.hairline
                val avgLineColor = colors.inkMuted
                val surfaceColor = colors.surface
                val subBarColor = colors.surfaceSub

                val plotTopDp = 12.dp
                val chartHeightDp = if (density.fontScale >= 1.2f) 108.dp else 136.dp
                val padBottomDp = 5.dp
                val padHDp = 0.dp
                val count = points.size

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(chartHeightDp)
                        .pointerInput(points, chartStyleIndex) {
                            detectTapGestures { offset ->
                                val padHPx = with(density) { padHDp.toPx() }
                                val innerW = (size.width - padHPx * 2f).coerceAtLeast(1f)
                                val idx = pickIndexByX(offset.x - padHPx, innerW, count)
                                if (idx != selectedIdx) {
                                    selectedIdx = idx
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                        .pointerInput(points, chartStyleIndex) {
                            detectHorizontalDragGestures { change, _ ->
                                val padHPx = with(density) { padHDp.toPx() }
                                val innerW = (size.width - padHPx * 2f).coerceAtLeast(1f)
                                val idx = pickIndexByX(change.position.x - padHPx, innerW, count)
                                if (idx != selectedIdx) {
                                    selectedIdx = idx
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                ) {
                    val totalWPx = with(density) { maxWidth.toPx() }
                    val padHPx = with(density) { padHDp.toPx() }
                    val plotTopPx = with(density) { plotTopDp.toPx() }
                    val padBottomPx = with(density) { padBottomDp.toPx() }
                    val totalHPx = with(density) { chartHeightDp.toPx() }
                    val plotHPx = (totalHPx - plotTopPx - padBottomPx).coerceAtLeast(1f)
                    val baseY = plotTopPx + plotHPx
                    val chartWPx = (totalWPx - padHPx * 2f).coerceAtLeast(1f)
                    val slotPx = chartWPx / count.coerceAtLeast(1)

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        // 3 条 Stringers 规范水平参考线（顶虚线 2,5 + 中虚线 2,5 + 底实线）
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx()), 0f)
                        drawLine(
                            color = guideColor,
                            start = Offset(padHPx, plotTopPx),
                            end = Offset(size.width - padHPx, plotTopPx),
                            strokeWidth = 0.8.dp.toPx(),
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = guideColor,
                            start = Offset(padHPx, plotTopPx + plotHPx / 2f),
                            end = Offset(size.width - padHPx, plotTopPx + plotHPx / 2f),
                            strokeWidth = 0.8.dp.toPx(),
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = guideColor,
                            start = Offset(padHPx, baseY),
                            end = Offset(size.width - padHPx, baseY),
                            strokeWidth = 0.9.dp.toPx()
                        )

                        // 均值虚线
                        if (avgVal > 0L) {
                            val avgY = baseY - (avgVal.toFloat() / maxVal.toFloat()) * plotHPx
                            drawLine(
                                color = avgLineColor.copy(alpha = 0.55f),
                                start = Offset(padHPx, avgY),
                                end = Offset(size.width - padHPx, avgY),
                                strokeWidth = 0.9.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()), 0f)
                            )
                        }

                        if (chartStyleIndex == 0) {
                            val progress = lineAnimProgress.value.coerceIn(0f, 1f)
                            val coords = activeValues.mapIndexed { i, v ->
                                val ratio = (v.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f) * progress
                                val x = padHPx + slotPx * (i + 0.5f)
                                Offset(x, baseY - ratio * plotHPx)
                            }
                            if (coords.size >= 2) {
                                val linePath = Path().apply {
                                    moveTo(coords.first().x, coords.first().y)
                                    for (i in 0 until coords.lastIndex) {
                                        val p0 = coords[i]
                                        val p1 = coords[i + 1]
                                        val cx = (p0.x + p1.x) / 2f
                                        cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                                    }
                                }
                                val fillPath = Path().apply {
                                    addPath(linePath)
                                    lineTo(coords.last().x, baseY)
                                    lineTo(coords.first().x, baseY)
                                    close()
                                }
                                drawPath(
                                    path = fillPath,
                                    brush = Brush.verticalGradient(
                                        colors = listOf(lineColor.copy(alpha = 0.22f), Color.Transparent),
                                        startY = plotTopPx,
                                        endY = baseY
                                    )
                                )
                                drawPath(
                                    path = linePath,
                                    color = lineColor,
                                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                            coords.forEachIndexed { i, pt ->
                                val isSel = i == selectedIdx
                                if (isSel) {
                                    drawLine(
                                        color = lineColor.copy(alpha = 0.45f),
                                        start = Offset(pt.x, plotTopPx),
                                        end = Offset(pt.x, baseY),
                                        strokeWidth = 1.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                                    )
                                    drawCircle(color = lineColor.copy(alpha = 0.20f), radius = 9.dp.toPx(), center = pt)
                                    drawCircle(color = lineColor, radius = 4.5.dp.toPx(), center = pt)
                                    drawCircle(color = surfaceColor, radius = 2.dp.toPx(), center = pt)
                                } else if (activeValues[i] > 0L) {
                                    drawCircle(color = lineColor, radius = 2.6.dp.toPx(), center = pt)
                                }
                            }
                        } else {
                            // 1:1 复刻 `interactive-mini-bar-chart-morph` 弹性柱体（barW <= 28dp，圆角 0.32*w，选中 scaleX=1.08 + opacity 0.42..1.0）
                            val baseBarW = min(28.dp.toPx(), slotPx * 0.58f)
                            activeValues.forEachIndexed { i, v ->
                                val on = if (i < maxSlots) barActiveStates[i].value.coerceIn(0f, 1f) else 0f
                                val ratio = if (i < maxSlots) barRatios[i].value.coerceIn(0f, 1f) else 0f
                                val cx = padHPx + slotPx * (i + 0.5f)
                                val w = baseBarW * (1f + 0.08f * on)
                                val bh = if (v == 0L) 0f else (plotHPx * ratio).coerceAtLeast(1.dp.toPx())
                                val barTop = baseY - bh
                                val barAlpha = if (v <= 0L) 0.35f else (0.42f + 0.58f * on)
                                val crPx = w * 0.32f
                                val barBrush = if (v <= 0L) {
                                    Brush.verticalGradient(listOf(subBarColor, subBarColor))
                                } else {
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            lineColor.copy(alpha = barAlpha),
                                            lineColor.copy(alpha = (barAlpha * 0.78f).coerceAtLeast(0.25f))
                                        ),
                                        startY = barTop,
                                        endY = baseY
                                    )
                                }
                                drawRoundRect(
                                    brush = barBrush,
                                    topLeft = Offset(cx - w / 2f, barTop),
                                    size = Size(w, bh),
                                    cornerRadius = CornerRadius(crPx, crPx)
                                )
                            }
                        }
                    }
                }

                // X 轴标签行（自适应稀疏展示避免 12 个月标签拥挤重叠）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = padHDp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    points.forEachIndexed { idx, pt ->
                        val isSel = idx == selectedIdx
                        val yearly = points.size == 12
                        val showLabel = !yearly || isSel || (idx % 2 == 0 && kotlin.math.abs(idx - selectedIdx) > 1)
                        Text(
                            text = when {
                                !showLabel -> ""
                                yearly -> pt.label.removeSuffix("月")
                                else -> pt.label
                            },
                            style = TraceTypography.monoCaption,
                            color = if (isSel) colors.inkPrimary else colors.inkMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

private fun pickIndexByX(x: Float, width: Float, count: Int): Int {
    if (count <= 1 || width <= 0f) return 0
    return ((x / width) * count).toInt().coerceIn(0, count - 1)
}

/**
 * 3. 交互式分类占比环形图（参考蜜蜂记账环形图 + Apple Fitness 同心环美学）：
 * - 点击环形扇区或下方任意分类行，双向联动高亮并实时更新环中心金额与占比。
 */
@Composable
fun InteractiveCategoryDonutCard(
    title: String,
    breakdown: List<CategoryBreakdown>,
    totalCents: Long,
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    var selectedIdx by remember(breakdown) { mutableIntStateOf(-1) }

    val sweepAnim = remember(breakdown) { Animatable(0f) }
    LaunchedEffect(breakdown) {
        sweepAnim.snapTo(0f)
        sweepAnim.animateTo(1f, TraceMotion.appleTween(280))
    }

    val selected = selectedIdx.takeIf { it in breakdown.indices }?.let { breakdown[it] }

    GroupedSurfaceCard(modifier = modifier, radius = TraceSpacing.PanelRadius) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = title, style = TraceTypography.sectionLabel, color = colors.inkSecondary)
                if (selected != null) {
                    Text(
                        text = "全部",
                        style = TraceTypography.metaCaption,
                        color = colors.accentTeal,
                        modifier = Modifier.applePressable(enableHaptic = true) { selectedIdx = -1 }
                    )
                }
            }

            if (breakdown.isEmpty()) {
                Text(
                    text = "当前周期暂无分类构成数据",
                    style = TraceTypography.metaCaption,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                // 居中交互式环形图
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(198.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val seriesColors = colors.chartSeries
                    val gapAngle = if (breakdown.size > 1) 2.6f else 0f

                    Canvas(
                        modifier = Modifier
                            .size(196.dp)
                            .pointerInput(breakdown) {
                                detectTapGestures { offset ->
                                    val cx = size.width / 2f
                                    val cy = size.height / 2f
                                    val dist = hypot(offset.x - cx, offset.y - cy)
                                    val outerR = size.width / 2f
                                    if (dist < outerR * 0.42f) {
                                        // 点击环中心复位总览
                                        selectedIdx = -1
                                        return@detectTapGestures
                                    }
                                    var angle = Math.toDegrees(atan2((offset.y - cy).toDouble(), (offset.x - cx).toDouble())).toFloat()
                                    angle = (angle + 90f + 360f) % 360f
                                    var cursor = 0f
                                    for (i in breakdown.indices) {
                                        val sweep = breakdown[i].ratio * 360f
                                        if (angle >= cursor && angle < cursor + sweep) {
                                            selectedIdx = if (selectedIdx == i) -1 else i
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            break
                                        }
                                        cursor += sweep
                                    }
                                }
                            }
                    ) {
                        val baseStroke = 18.dp.toPx()
                        val selStroke = 22.dp.toPx()
                        val inset = selStroke / 2f + 2.dp.toPx()
                        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                        val topLeft = Offset(inset, inset)

                        var startAngle = -90f
                        breakdown.forEachIndexed { idx, item ->
                            val fullSweep = (item.ratio * 360f * sweepAnim.value)
                            val drawSweep = (fullSweep - gapAngle).coerceAtLeast(1.5f)
                            val isSel = idx == selectedIdx
                            val baseColor = seriesColors[idx % seriesColors.size]
                            val drawColor = if (selectedIdx >= 0 && !isSel) baseColor.copy(alpha = 0.28f) else baseColor

                            drawArc(
                                color = drawColor,
                                startAngle = startAngle,
                                sweepAngle = drawSweep,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = if (isSel) selStroke else baseStroke, cap = StrokeCap.Butt)
                            )
                            startAngle += fullSweep
                        }
                    }

                    // 环形中心动态核心指标（限制内圈宽并按数字长度阶梯缩字，五位数以上绝不压环）
                    val amountText = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(selected?.totalCents ?: totalCents)}"
                    val adaptiveAmountStyle = when {
                        amountText.length <= 7 -> TraceTypography.titleLarge
                        amountText.length <= 9 -> TraceTypography.titleLarge.copy(fontSize = 19.sp, lineHeight = 23.sp)
                        amountText.length <= 10 -> TraceTypography.titleLarge.copy(fontSize = 17.sp, lineHeight = 21.sp)
                        else -> TraceTypography.titleLarge.copy(fontSize = 12.sp, lineHeight = 15.sp)
                    }
                    Column(
                        modifier = Modifier.widthIn(max = 136.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = selected?.categoryName ?: "合计",
                            style = TraceTypography.metaCaption,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = amountText,
                            style = adaptiveAmountStyle,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subPct = selected?.let { String.format(java.util.Locale.ROOT, "%.1f%%", it.ratio * 100f) } ?: "${breakdown.size} 个分类"
                        Text(
                            text = subPct,
                            style = TraceTypography.monoCaption,
                            color = colors.accentTeal
                        )
                    }
                }

                InsetDivider(startIndent = 0.dp, endIndent = 0.dp)

                // 分类明细进度条列表（与环形图双向联动）
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    breakdown.forEachIndexed { idx, item ->
                        val dotColor = colors.chartSeries[idx % colors.chartSeries.size]
                        val isSel = idx == selectedIdx
                        val pct = String.format(java.util.Locale.ROOT, "%.1f%%", item.ratio * 100f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) colors.surfaceSub else Color.Transparent)
                                .applePressable(enableHaptic = true) {
                                    selectedIdx = if (isSel) -1 else idx
                                }
                                .padding(horizontal = if (isSel) 8.dp else 0.dp, vertical = if (isSel) 6.dp else 2.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = item.categoryName,
                                        style = TraceTypography.bodyPrimary,
                                        color = colors.inkPrimary
                                    )
                                    Text(
                                        text = pct,
                                        style = TraceTypography.monoCaption,
                                        color = colors.inkSecondary
                                    )
                                }
                                Text(
                                    text = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(item.totalCents)}",
                                    style = TraceTypography.listAmount,
                                    color = colors.inkPrimary
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceSub)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(item.ratio.coerceIn(0.02f, 1f))
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 4. 真实星期对齐的交互式消费热力日历（完整移植 Stringers `calendar-week-month-morph` 60fps 物理参数）：
 * - MORPH: spring(dampingRatio = 0.84f, stiffness = 223.8f) + 每行 `16ms * |r - activeWeekRow|` 级联展开；
 * - TRACK: spring(dampingRatio = 0.80f, stiffness = 341.5f) 选中圆盘追踪；
 * - TRAIL: spring(dampingRatio = 0.80f, stiffness = 203.9f) 外圈细环延迟拖尾；
 * - 支持顶部「周 / 月」分段切换 + 日历区上下拖动（阈值 24dp）丝滑展开/折叠。
 */
@Composable
fun InteractiveHeatmapCalendarCard(
    monthTitle: String,
    firstDayOffset: Int, // 0 = 周一, 6 = 周日
    cells: List<HeatmapDayCell>,
    zeroSpendDaysCount: Int,
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    // Stringers calendar-week-month-morph 精确物理弹簧参数
    val morphSpring: SpringSpec<Float> = remember { spring(dampingRatio = 0.84f, stiffness = 223.80f) }
    val trackSpring: SpringSpec<Float> = remember { spring(dampingRatio = 0.80f, stiffness = 341.50f) }
    val trailSpring: SpringSpec<Float> = remember { spring(dampingRatio = 0.80f, stiffness = 203.92f) }
    val easeOutQuad = remember { CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f) }

    val paddedSlots: List<HeatmapDayCell?> = remember(firstDayOffset, cells) {
        List(firstDayOffset.coerceIn(0, 6)) { null } + cells
    }
    val rows = remember(paddedSlots) { paddedSlots.chunked(7) }
    val rowCount = rows.size.coerceAtLeast(1)

    // 默认选中当月最后一个有消费的日期，若无消费则选 1 号
    val initialSelected = remember(monthTitle, cells) {
        cells.lastOrNull { it.expenseCents > 0L } ?: cells.firstOrNull()
    }
    var selectedDay by remember(monthTitle, cells) { mutableStateOf(initialSelected) }
    var isMonthExpanded by remember(monthTitle) { mutableStateOf(true) }

    // 计算当前选中日期所在行/列（折叠周视图时作为锚定行）
    val activeSlotIndex = remember(paddedSlots, selectedDay) {
        val targetDom = selectedDay?.dayOfMonth
        val idx = if (targetDom != null) paddedSlots.indexOfFirst { it?.dayOfMonth == targetDom } else -1
        if (idx >= 0) idx else firstDayOffset.coerceIn(0, 6)
    }
    val activeWeekRow = (activeSlotIndex / 7).coerceIn(0, rowCount - 1)
    val activeCol = (activeSlotIndex % 7).coerceIn(0, 6)

    // 主展开进度 e (0 = 周视图, 1 = 月视图) + 非活跃行透明度 vis + 每行 16ms 级联进度
    val expandAnim = remember { Animatable(if (isMonthExpanded) 1f else 0f) }
    val nonActiveOpacity = remember { Animatable(if (isMonthExpanded) 1f else 0f) }
    val rowProgress = remember(rowCount) { List(rowCount) { Animatable(if (isMonthExpanded) 1f else 0f) } }

    LaunchedEffect(isMonthExpanded, rowCount) {
        val target = if (isMonthExpanded) 1f else 0f
        launch { expandAnim.animateTo(target, morphSpring) }
        launch {
            if (isMonthExpanded) {
                delay(30L)
                nonActiveOpacity.animateTo(1f, tween(260, easing = easeOutQuad))
            } else {
                nonActiveOpacity.animateTo(0f, tween(120, easing = easeOutQuad))
            }
        }
        rowProgress.forEachIndexed { r, anim ->
            launch {
                val staggerMs = 16L * abs(r - activeWeekRow)
                if (staggerMs > 0L) delay(staggerMs)
                anim.animateTo(target, morphSpring)
            }
        }
    }

    // 选中圆盘（TRACK）与外圈细环（TRAIL）双层弹簧追踪坐标
    val diskColAnim by animateFloatAsState(targetValue = activeCol.toFloat(), animationSpec = trackSpring, label = "calDiskCol")
    val diskRowAnim by animateFloatAsState(targetValue = activeWeekRow.toFloat(), animationSpec = trackSpring, label = "calDiskRow")
    val ringColAnim by animateFloatAsState(targetValue = activeCol.toFloat(), animationSpec = trailSpring, label = "calRingCol")
    val ringRowAnim by animateFloatAsState(targetValue = activeWeekRow.toFloat(), animationSpec = trailSpring, label = "calRingRow")

    val e = expandAnim.value

    GroupedSurfaceCard(modifier = modifier, radius = TraceSpacing.PanelRadius) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 顶部标题 + 紧凑「周 / 月」形态切换（仅用分段切换，消除列表上下滑误触）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "$monthTitle 消费热力日历",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "无支出 $zeroSpendDaysCount 天",
                        style = TraceTypography.metaCaption,
                        color = colors.accentTeal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // 紧凑周/月形态切换器
                AppleSegmentedControl(
                    options = listOf("周", "月"),
                    selectedIndex = if (isMonthExpanded) 1 else 0,
                    onSelect = { idx -> isMonthExpanded = idx == 1 },
                    height = 30.dp,
                    modifier = Modifier.width(88.dp)
                )
            }

            // 星期表头
            val weekHeaders = listOf("一", "二", "三", "四", "五", "六", "日")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                weekHeaders.forEach { wd ->
                    Text(
                        text = wd,
                        style = TraceTypography.monoCaption,
                        color = colors.inkMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 周 ↔ 月形变裁剪网格（精确保留 FOLD / WEEK_INSET / TRACK / TRAIL 几何公式）
            val rowH = 38.dp
            val rowGap = 5.dp
            val rowStep = rowH + rowGap
            val foldStep = 28.dp
            val weekInset = 4.dp
            val bleed = 4.dp
            val weekBoxH = rowH + weekInset * 2
            val monthBoxH = rowStep * rowCount - rowGap + weekInset * 2
            val currentBoxH = (weekBoxH + (monthBoxH - weekBoxH) * e).coerceAtLeast(weekBoxH)

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(currentBoxH + bleed * 2)
                    .clipToBounds()
            ) {
                val totalW = maxWidth
                val gapPx = with(density) { 6.dp.toPx() }
                val totalWPx = with(density) { totalW.toPx() }
                val colWPx = (totalWPx - gapPx * 6f) / 7f
                val rowStepPx = with(density) { rowStep.toPx() }
                val rowHPx = with(density) { rowH.toPx() }
                val foldStepPx = with(density) { foldStep.toPx() }
                val weekInsetPx = with(density) { (weekInset + bleed).toPx() }

                // 1. TRAIL 外圈细环（低刚度延迟拖尾）
                val ringCenterX = ringColAnim * (colWPx + gapPx) + colWPx / 2f
                val ringCenterY = weekInsetPx + (ringRowAnim * rowStepPx) * e + rowHPx / 2f
                val ringSize = 36.dp
                val ringHalfPx = with(density) { (ringSize / 2).toPx() }
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (ringCenterX - ringHalfPx).roundToInt(),
                                y = (ringCenterY - ringHalfPx).roundToInt()
                            )
                        }
                        .size(ringSize)
                        .border(1.2.dp, colors.accentTeal.copy(alpha = 0.55f), CircleShape)
                )

                // 2. TRACK 选中圆盘（高刚度即时跟随）
                val diskCenterX = diskColAnim * (colWPx + gapPx) + colWPx / 2f
                val diskCenterY = weekInsetPx + (diskRowAnim * rowStepPx) * e + rowHPx / 2f
                val diskSize = 30.dp
                val diskHalfPx = with(density) { (diskSize / 2).toPx() }
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (diskCenterX - diskHalfPx).roundToInt(),
                                y = (diskCenterY - diskHalfPx).roundToInt()
                            )
                        }
                        .size(diskSize)
                        .clip(CircleShape)
                        .background(colors.primaryCtaBg)
                )

                // 3. 逐周形变日期行（每行独立 16ms 级联偏移 + 选中周锚定）
                rows.forEachIndexed { r, weekRow ->
                    val t = rowProgress.getOrNull(r)?.value ?: e
                    val foldedY = weekInsetPx + (r - activeWeekRow) * foldStepPx
                    val expandedY = weekInsetPx + r * rowStepPx
                    val currentY = foldedY + (expandedY - foldedY) * t
                    val rowAlpha = if (r == activeWeekRow) 1f else nonActiveOpacity.value

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(rowH)
                            .graphicsLayer {
                                translationY = currentY
                                alpha = rowAlpha
                            },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        weekRow.forEach { cell ->
                            if (cell == null) {
                                Spacer(modifier = Modifier.weight(1f))
                            } else {
                                val isSel = selectedDay?.dayOfMonth == cell.dayOfMonth
                                val cellColor = when {
                                    isSel -> Color.Transparent
                                    cell.intensityLevel == 0 -> colors.surfaceSub
                                    cell.intensityLevel == 1 -> colors.accentTeal.copy(alpha = 0.24f)
                                    cell.intensityLevel == 2 -> colors.accentTeal.copy(alpha = 0.48f)
                                    cell.intensityLevel == 3 -> colors.accentTeal.copy(alpha = 0.76f)
                                    else -> colors.accentTeal
                                }
                                val numColor = when {
                                    isSel -> colors.primaryCtaText
                                    cell.intensityLevel >= 3 -> colors.primaryCtaText
                                    else -> colors.inkPrimary
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(cellColor)
                                        .applePressable(
                                            enabled = isMonthExpanded || r == activeWeekRow,
                                            enableHaptic = true
                                        ) {
                                            selectedDay = cell
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${cell.dayOfMonth}",
                                        style = TraceTypography.monoCaption,
                                        color = numColor,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        repeat(7 - weekRow.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            // 选中日期消费明细条（带 6dp 微位移平滑随动）
            selectedDay?.let { d ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { translationY = with(density) { (6.dp * (1f - e)).toPx() } }
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.background)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "${monthTitle}${d.dayOfMonth}日 · ${d.txCount} 笔支出",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (d.topMerchant.isNotEmpty()) "最大单笔：${d.topMerchant}" else "当日没有支出",
                            style = TraceTypography.metaCaption,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(d.expenseCents)}",
                        style = TraceTypography.listAmount,
                        color = if (d.expenseCents > 0L) colors.inkPrimary else colors.accentTeal,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // 底部 5 档强度图例
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "少", style = TraceTypography.metaCaption, color = colors.inkMuted)
                Spacer(modifier = Modifier.width(6.dp))
                val alphas = listOf(0f, 0.24f, 0.48f, 0.76f, 1f)
                alphas.forEach { a ->
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .size(10.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (a == 0f) colors.surfaceSub else colors.accentTeal.copy(alpha = a))
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = "多", style = TraceTypography.metaCaption, color = colors.inkMuted)
            }
        }
    }
}

/**
 * 5. 周内消费节律卡（周一~周日分布 + 工作日 vs 周末消费结构对比）。
 */
@Composable
fun WeekdayRhythmCard(
    weekdayTotals: List<Long>, // 固定长度 7: 周一..周日
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    if (weekdayTotals.size != 7 || weekdayTotals.all { it <= 0L }) return

    val labels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    val maxVal = weekdayTotals.max().coerceAtLeast(1L)
    val peakIdx = weekdayTotals.indices.maxByOrNull { weekdayTotals[it] } ?: 0
    val workdaySum = weekdayTotals.take(5).sum()
    val weekendSum = weekdayTotals.drop(5).sum()
    val total = (workdaySum + weekendSum).coerceAtLeast(1L)
    val weekendPct = ((weekendSum * 100.0) / total.toDouble()).roundToInt()

    GroupedSurfaceCard(modifier = modifier, radius = TraceSpacing.PanelRadius) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "周内消费节律", style = TraceTypography.sectionLabel, color = colors.inkSecondary)
                Text(
                    text = "高峰 ${labels[peakIdx]} · 周末占 $weekendPct%",
                    style = TraceTypography.monoCaption,
                    color = colors.accentTeal
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                weekdayTotals.forEachIndexed { idx, v ->
                    val frac = (v.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val isPeak = idx == peakIdx
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.58f)
                                .height(60.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight(if (v > 0L) frac.coerceAtLeast(0.10f) else 0.05f)
                                    .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                    .background(if (isPeak) colors.accentTeal else colors.inkPrimary.copy(alpha = if (v > 0L) 0.25f else 0.08f))
                            )
                        }
                        Text(
                            text = labels[idx].removePrefix("周"),
                            style = TraceTypography.monoCaption,
                            color = if (isPeak) colors.accentTeal else colors.inkSecondary,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val wdText = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(workdaySum)}"
                val weText = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(weekendSum)}"
                Text(text = "工作日 $wdText", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                Text(text = "周末 $weText", style = TraceTypography.metaCaption, color = colors.inkSecondary)
            }
        }
    }
}
