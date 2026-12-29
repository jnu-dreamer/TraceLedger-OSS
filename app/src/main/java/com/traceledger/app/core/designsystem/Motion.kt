package com.traceledger.app.core.designsystem

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * TraceLedger 交互物理学参数（融合 emilkowalski/skills 与 desktop-agent-ui）。
 *
 * 铁律：
 * - 禁用 ease-in 进入曲线；全部反馈控制在 < 300ms；
 * - 微交互仅操作 GPU 合成属性（scale/alpha），杜绝触发 layout 重排。
 */
object TraceMotion {
    val AppleEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    const val FastDurationMs = 180
    const val SheetDurationMs = 260

    fun <T> appleTween(durationMillis: Int = FastDurationMs) =
        tween<T>(durationMillis = durationMillis, easing = AppleEasing)

    fun <T> appleSpring() = spring<T>(
        dampingRatio = 0.82f,
        stiffness = 420f
    )

    fun <T> pressSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 650f
    )
}

/**
 * Apple 级按压缩放微交互（0.97f GPU-only 弹性回弹 + 可选轻触震动）。
 */
fun Modifier.applePressable(
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    enableHaptic: Boolean = false,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressedScale else 1f,
        animationSpec = TraceMotion.pressSpring(),
        label = "applePressScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = {
                if (enableHaptic) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            }
        )
}

/**
 * 零滚动条污染的列表边缘渐隐遮罩（源自 desktop-agent-ui 滚动渐变遮罩思想）。
 * 使用 CompositingStrategy.Offscreen + BlendMode.DstIn，在 GPU 合成层完成零卡顿裁边。
 */
fun Modifier.verticalFadingEdges(
    topEdgeHeight: Dp = 0.dp,
    bottomEdgeHeight: Dp = 20.dp
): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val topPx = topEdgeHeight.toPx()
        if (topPx > 0f) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startY = 0f,
                    endY = topPx
                ),
                blendMode = BlendMode.DstIn
            )
        }
        val bottomPx = bottomEdgeHeight.toPx()
        if (bottomPx > 0f && size.height > bottomPx) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startY = size.height - bottomPx,
                    endY = size.height
                ),
                blendMode = BlendMode.DstIn
            )
        }
    }
