package com.traceledger.app.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Apple 风格分组表面容器：
 * - 遵守内外分层防裁切原则，深色模式叠加 0.5dp 顶部微高光体现苹果玻璃层次。
 */
@Composable
fun GroupedSurfaceCard(
    modifier: Modifier = Modifier,
    radius: Dp = TraceSpacing.CardRadius,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalTraceColors.current
    val shape = TraceSpacing.cardShape(radius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .then(
                if (colors.isDark) {
                    Modifier.border(TraceSpacing.HairlineWidth, colors.topHighlight, shape)
                } else {
                    Modifier.border(TraceSpacing.HairlineWidth, colors.hairline, shape)
                }
            ),
        content = content
    )
}

/**
 * 0.5dp 内缩分割线（左缩进默认 64dp，对齐商户文字起点、绝不切断图标）。
 */
@Composable
fun InsetDivider(
    startIndent: Dp = TraceSpacing.InsetDividerStart,
    endIndent: Dp = 16.dp
) {
    val hairline = LocalTraceColors.current.hairline
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startIndent, end = endIndent)
            .height(TraceSpacing.HairlineWidth)
            .background(hairline)
    )
}

/**
 * Apple 滑动分段控制器（严格同心圆角：外 12dp - 边距 3dp = 内滑块 9dp + 物理弹簧滑移）。
 */
@Composable
fun AppleSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val outerShape = RoundedCornerShape(TraceSpacing.SegmentOuterRadius)
    val innerShape = RoundedCornerShape(TraceSpacing.SegmentInnerRadius)

    BoxWithConstraints(
        modifier = modifier
            .height(height)
            .clip(outerShape)
            .background(colors.surfaceSub)
            .padding(TraceSpacing.SegmentPadding)
    ) {
        val segmentWidth = maxWidth / options.size.coerceAtLeast(1)
        val indicatorOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex,
            animationSpec = TraceMotion.appleSpring(),
            label = "segmentSlide"
        )

        // 滑动指示块
        Box(
            modifier = Modifier
                .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(innerShape)
                .background(colors.surface)
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { index, label ->
                val active = index == selectedIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .applePressable {
                            if (index != selectedIndex) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(index)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = TraceTypography.sectionLabel,
                        color = if (active) colors.inkPrimary else colors.inkSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * 动效 #7：高危操作长按安全阀按钮（1:1 移植 Stringers `hold-to-confirm-fill-button` 物理参数）：
 * - 按压微缩：`pressScale → 0.972f`（`dampingRatio = 0.56f, stiffness = 260f`）；
 * - 水平渐层进度填充：`FastOutSlowInEasing`，提前松手撤回：`320ms EaseOutCubic`；
 * - 确认前细微物理颤动：`-1.4, 1.5, -1.7, 1.8, -1.5, 1.4, -1.0 dp`；
 * - 达标瞬间 `1.045f (110ms)` 微弹 + 触觉反馈；文案克制简洁（绝不显示“蓄力确认”字样）。
 */
@Composable
fun LongPressGuardButton(
    text: String,
    modifier: Modifier = Modifier,
    holdingText: String = text,
    holdDurationMs: Int = 900,
    onConfirmed: () -> Unit
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val progress = remember { Animatable(0f) }
    val pressScale = remember { Animatable(1f) }
    val shakeX = remember { Animatable(0f) }

    val pressInSpring = remember { spring<Float>(dampingRatio = 0.56f, stiffness = 260f) }
    val resetScaleSpring = remember { spring<Float>(dampingRatio = 0.60f, stiffness = 220f) }
    val sealPopSpring = remember { spring<Float>(dampingRatio = 0.37f, stiffness = 260f) }
    val easeOutCubic = remember { CubicBezierEasing(0.33f, 1f, 0.68f, 1f) }
    val shape = RoundedCornerShape(14.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .graphicsLayer {
                translationX = with(density) { shakeX.value.dp.toPx() }
                scaleX = pressScale.value
                scaleY = pressScale.value
            }
            .clip(shape)
            .background(colors.surfaceSub)
            .border(
                width = TraceSpacing.HairlineWidth,
                color = colors.warningRed.copy(alpha = 0.28f + progress.value * 0.55f),
                shape = shape
            )
            .drawBehind {
                if (progress.value > 0f) {
                    val fillW = size.width * progress.value
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                colors.warningRed.copy(alpha = 0.30f),
                                Color(0xFFFF7A3D).copy(alpha = 0.34f),
                                colors.warningRed.copy(alpha = 0.42f)
                            ),
                            startX = 0f,
                            endX = size.width
                        ),
                        topLeft = Offset.Zero,
                        size = size.copy(width = fillW)
                    )
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val scaleJob = scope.launch { pressScale.animateTo(0.972f, pressInSpring) }
                        val trembleJob = scope.launch {
                            delay((holdDurationMs * 0.52f).toLong())
                            val steps = listOf(-1.4f, 1.5f, -1.7f, 1.8f, -1.5f, 1.4f, -1.0f)
                            for (dx in steps) {
                                shakeX.animateTo(dx, tween(55))
                            }
                            shakeX.animateTo(0f, tween(60))
                        }
                        val fillJob = scope.launch {
                            progress.animateTo(1f, tween(holdDurationMs, easing = FastOutSlowInEasing))
                            trembleJob.cancel()
                            shakeX.snapTo(0f)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            pressScale.animateTo(1.045f, tween(110, easing = easeOutCubic))
                            onConfirmed()
                            pressScale.animateTo(1f, sealPopSpring)
                            progress.snapTo(0f)
                        }
                        tryAwaitRelease()
                        if (fillJob.isActive) {
                            fillJob.cancel()
                            trembleJob.cancel()
                            scaleJob.cancel()
                            scope.launch { progress.animateTo(0f, tween(320, easing = easeOutCubic)) }
                            scope.launch { pressScale.animateTo(1f, resetScaleSpring) }
                            scope.launch { shakeX.animateTo(0f, tween(80)) }
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (progress.value > 0.08f) holdingText else text,
            style = TraceTypography.bodyPrimary,
            color = colors.warningRed,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
    }
}

/**
 * 固定坐标对称周期翻页条（遵循 Fitts's Law）：
 * 左右「上期 / 下期」按钮固定锚定在容器最左与最右端，无论中间日期字符串（如 "12/1 - 12/7" vs "11/24 - 11/30"）
 * 如何变化，点击区域坐标始终 100% 稳定不位移；点击中间日期可一键跳回本期。
 */
@Composable
fun FixedPeriodNavigator(
    periodLabel: String,
    isCurrentPeriod: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onJumpToday: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(colors.surfaceSub.copy(alpha = 0.72f))
                .applePressable(enableHaptic = true, onClick = onPrev),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = TraceIcons.Back,
                contentDescription = "上期",
                tint = colors.inkPrimary,
                modifier = Modifier.size(16.dp)
            )
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .applePressable(enabled = !isCurrentPeriod, enableHaptic = true, onClick = onJumpToday),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 8.dp)
            ) {
                Text(
                    text = periodLabel,
                    style = TraceTypography.titleMedium,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (!isCurrentPeriod) {
                    Text(
                        text = "今",
                        style = TraceTypography.monoCaption,
                        color = colors.accentTeal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentSoft)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(colors.surfaceSub.copy(alpha = 0.72f))
                .applePressable(enableHaptic = true, onClick = onNext),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = TraceIcons.ChevronRight,
                contentDescription = "下期",
                tint = colors.inkPrimary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * 全局操作即时撤销条（Undo Banner）：
 * - 在删除账单、新增记账、修改分类、调整预算或清空测试数据后立即从底部浮出；
 * - 提供醒目「撤销」按钮与极简关闭区，严格遵守单行防挤压与 4dp/8dp 栅格间距。
 */
@Composable
fun UndoActionBanner(
    message: String,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (colors.isDark) Color(0xFF1F2127) else Color(0xFF18181B))
            .border(
                width = 0.75.dp,
                color = if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.10f),
                shape = shape
            )
            .padding(start = 16.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            style = TraceTypography.bodySecondary,
            color = Color(0xFFF5F5F7),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (canUndo) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentTeal.copy(alpha = 0.22f))
                        .applePressable(enableHaptic = true, onClick = onUndo)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "撤销",
                        style = TraceTypography.sectionLabel,
                        color = if (colors.isDark) colors.accentTeal else Color(0xFF5EEAD4),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .applePressable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = TraceIcons.Close,
                    contentDescription = "关闭",
                    tint = Color(0xFF9CA3AF),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

/**
 * Linear 标志性属性 Chip（高 26dp、圆角 6dp、surfaceSub 底 + 7% 白 hairline 描边 + 可选微状态点）。
 */
@Composable
fun LinearAttributeChip(
    label: String,
    dotColor: Color? = null,
    highlighted: Boolean = false,
    destructive: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val shape = RoundedCornerShape(TraceSpacing.ChipRadius)
    Row(
        modifier = modifier
            .height(26.dp)
            .clip(shape)
            .background(if (highlighted) colors.accentSoft else colors.surfaceSub)
            .border(
                width = TraceSpacing.HairlineWidth,
                color = if (highlighted) colors.accentTeal.copy(alpha = 0.45f) else colors.hairline,
                shape = shape
            )
            .then(if (onClick != null) Modifier.applePressable(enableHaptic = true, onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        Text(
            text = label,
            style = TraceTypography.metaCaption,
            color = when {
                destructive -> colors.warningRed
                highlighted -> colors.accentTeal
                else -> colors.inkSecondary
            },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Linear 标志性微键帽（⌘1 / ⌘2 / ↵）：圆角 5dp + 7% 白细边 + 纯 ASCII codeCaption。
 */
@Composable
fun LinearKeycapBadge(
    text: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false
) {
    val colors = LocalTraceColors.current
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier = modifier
            .height(20.dp)
            .clip(shape)
            .background(if (highlighted) colors.primaryCtaBg else colors.surfaceSub)
            .border(
                width = TraceSpacing.HairlineWidth,
                color = if (highlighted) colors.accentTeal.copy(alpha = 0.4f) else colors.hairline,
                shape = shape
            )
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = TraceTypography.codeCaption,
            color = if (highlighted) colors.primaryCtaText else colors.inkMuted,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Linear 精密多列数据条（1px 竖线分隔，取代卡片里再套一层圆角灰块的嵌套模板感）。
 */
data class LinearMetricCell(
    val label: String,
    val value: String,
    val valueColor: Color
)

@Composable
fun LinearMetricStrip(
    cells: List<LinearMetricCell>,
    modifier: Modifier = Modifier
) {
    if (cells.isEmpty()) return
    val colors = LocalTraceColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        cells.forEachIndexed { idx, cell ->
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 10.dp)
                        .width(TraceSpacing.HairlineWidth)
                        .height(28.dp)
                        .background(colors.hairline)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = cell.value,
                    style = TraceTypography.listAmount,
                    color = cell.valueColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = cell.label,
                    style = TraceTypography.metaCaption,
                    color = colors.inkMuted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}


/** 未开启的开关也跟随当前主题，避免混入系统默认配色。 */
@Composable
internal fun traceSwitchColors() = with(LocalTraceColors.current) {
    SwitchDefaults.colors(
        checkedTrackColor = accentTeal,
        checkedThumbColor = surface,
        uncheckedTrackColor = surfaceSub,
        uncheckedThumbColor = inkSecondary,
        uncheckedBorderColor = inkMuted
    )
}
