package com.traceledger.app.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 动效 #11：`voice-particle-ring-orb` — 语音驱动 3D 粒子环光球（1:1 保留 Stringers 核心物理与频段数学）：
 * - 周期与合成包络：`LOOP_PERIOD = 16 / 3 s (5.3333s)`，平滑阶梯窗 `w1/w2` + 低/中/高频谐波；
 * - 真实外部声波振幅 `liveAudioLevel`（来自 Android SpeechRecognizer `onRmsChanged`）与按住说话 `press`
 *   （一阶指数平滑：上升 `5 s⁻¹` / 释放 `3 s⁻¹`）直接驱动粒子环膨胀与径向拉丝：
 *   - `width = 0.30 + 0.05 * energy`
 *   - `R = 1.0 + 0.16 * energy + 0.11 * low + 0.14 * kick + 0.012 * sin(2πp)`
 *   - `stretchG = 1.9 * energy * (0.35 + 0.65 * low) + 2.0 * kick`
 * - 支持手指拖拽 3D 旋转（`yaw/pitch` 阻尼 `2.2 s⁻¹`、回中 `1.4 s⁻¹`）+ 轻点触发径向冲击波 `kick`（`125ms` 升、`4 s⁻¹` 衰）；
 * - 原版配色：静息暖月白 `(1.00, 0.95, 0.92)` ↔ 丁香紫 `(0.86, 0.82, 1.00)`；
 *   激活流光青 `(0.34, 0.74, 1.00)` ↔ 靛蓝 `(0.38, 0.40, 1.00)` + 12% 冰白星点。
 */
@Composable
fun VoiceParticleRingOrb(
    isListening: Boolean,
    isThinking: Boolean,
    liveAudioLevel: Float, // 0f..1f 真实麦克风振幅
    statusText: String,
    transcriptText: String,
    onToggleVoice: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 216.dp
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current

    // 预生成 420 颗双频粒子（60% m=1 慢环 + 40% m=2 快环），确定性分布零 GC 分配
    val particles = remember { generateRingParticles(420) }

    var phase by remember { mutableFloatStateOf(0f) }
    var elapsedSec by remember { mutableFloatStateOf(0f) }
    var pressLevel by remember { mutableFloatStateOf(0f) }
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    var yawVel by remember { mutableFloatStateOf(0f) }
    var pitchVel by remember { mutableFloatStateOf(0f) }
    var isDraggingOrb by remember { mutableStateOf(false) }

    // 4 槽轻点冲击波计时环（tapAges）
    val tapAges = remember { floatArrayOf(10f, 10f, 10f, 10f) }
    var tapSlot by remember { mutableStateOf(0) }
    var kickValue by remember { mutableFloatStateOf(0f) }

    // 外部实时语音振幅（带平滑跟踪）
    var smoothAudio by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isListening, isThinking) {
        if (isListening || isThinking) {
            tapAges[tapSlot % 4] = 0f
            tapSlot++
        }
    }

    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (isActive) {
            withFrameNanos { nowNs ->
                if (lastNs == 0L) {
                    lastNs = nowNs
                    return@withFrameNanos
                }
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
                lastNs = nowNs
                elapsedSec += dt
                phase = ((elapsedSec + 0.62f) / (16f / 3f)) % 1f

                // 一阶指数跟踪按住/聆听态（上升 5 s⁻¹，释放 3 s⁻¹）
                val activeTarget = if (isListening || isThinking) 1f else 0f
                val rate = if (activeTarget > pressLevel) 5f else 3f
                pressLevel += (activeTarget - pressLevel) * (1f - exp(-dt * rate))
                if (pressLevel < 1e-4f) pressLevel = 0f

                // 外部麦克风 RMS 振幅平滑
                smoothAudio += (liveAudioLevel.coerceIn(0f, 1f) - smoothAudio) * (1f - exp(-dt * 10f))

                // 3D 拖拽惯性与弹性回中（阻尼 2.2 s⁻¹，回中 1.4 s⁻¹）
                if (!isDraggingOrb) {
                    val yNext = (yaw + yawVel * dt).coerceIn(-1f, 1f)
                    val pNext = (pitch + pitchVel * dt).coerceIn(-1f, 1f)
                    yawVel *= exp(-dt * 2.2f)
                    pitchVel *= exp(-dt * 2.2f)
                    yaw = yNext * exp(-dt * 1.4f)
                    pitch = pNext * exp(-dt * 1.4f)
                }

                // 4 槽冲击波累加（125ms 上升，4 s⁻¹ 衰减）
                var kk = 0f
                for (i in 0 until 4) {
                    if (tapAges[i] <= 5f) {
                        tapAges[i] += dt
                        val age = tapAges[i]
                        kk += exp(-age * 4f) * min(age * 8f, 1f)
                    }
                }
                kickValue = kk.coerceIn(0f, 1.6f)
            }
        }
    }

    // 计算当前帧声波频段能量（真实麦克风振幅优先 + 聆听/思考合成谐波兜底）
    val p = phase
    val ts = elapsedSec
    val w1 = smoothStep(0.09f, 0.15f, p) * (1f - smoothStep(0.47f, 0.56f, p))
    val w2 = smoothStep(0.63f, 0.68f, p) * (1f - smoothStep(0.85f, 0.94f, p))
    val wBase = (w1 + 0.9f * w2) * 0.28f // 静息微弱呼吸
    val synthLow = pressLevel * (0.55f + 0.35f * sin(15f * ts) * sin(6.3f * ts))
    val synthMid = pressLevel * 0.55f * (0.5f + 0.5f * sin(21f * ts))
    val synthHigh = pressLevel * 0.48f * (0.5f + 0.5f * sin(29f * ts + 1f))

    val low = max(wBase, max(synthLow, smoothAudio * 0.95f)).coerceIn(0f, 1.2f)
    val mid = max(wBase * 0.8f, max(synthMid, smoothAudio * 0.82f)).coerceIn(0f, 1.2f)
    val high = max(wBase * 0.6f, max(synthHigh, smoothAudio * 0.75f)).coerceIn(0f, 1.2f)
    val energy = max(wBase * 1.1f, max(pressLevel * 0.85f, smoothAudio)).coerceIn(0f, 1.2f)

    val idleWarmWhite = Color(0xFFFFF2EB)
    val idleLilac = Color(0xFFDBD1FF)
    val activeCyan = Color(0xFF57BDFF)
    val activeIndigo = Color(0xFF6166FF)
    val iceWhite = Color(0xFFCCEDFF)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(TraceSpacing.PanelRadius))
            .background(Color(0xFF0A0A0F))
            .border(TraceSpacing.HairlineWidth, colors.hairline, RoundedCornerShape(TraceSpacing.PanelRadius))
            .pointerInput(Unit) {
                detectTapGestures {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    tapAges[tapSlot % 4] = 0f
                    tapSlot++
                    yawVel = 0f
                    pitchVel = 0f
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { isDraggingOrb = true },
                    onDragEnd = { isDraggingOrb = false },
                    onDragCancel = { isDraggingOrb = false },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        yaw = (yaw + dragAmount.x * 0.006f).coerceIn(-0.9f, 0.9f)
                        pitch = (pitch + dragAmount.y * 0.006f).coerceIn(-0.9f, 0.9f)
                        yawVel = yawVel * 0.6f + dragAmount.x * 0.009f * 60f * 0.4f
                        pitchVel = pitchVel * 0.6f + dragAmount.y * 0.006f * 60f * 0.4f
                    }
                )
            }
    ) {
        // 60fps 3D 粒子环画布
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.44f
            val unit = min(size.width, size.height) * 0.27f

            val ringWidth = 0.30f + 0.05f * energy
            val ringRadius = 1.0f + 0.16f * energy + 0.11f * low + 0.14f * kickValue + 0.012f * sin(TAU * p)
            val jitA = 0.035f * low + 0.07f * mid + 0.08f * high
            val stretchG = 1.9f * energy * (0.35f + 0.65f * low) + 2.0f * kickValue
            val lowGain = 0.74f + 0.22f * low
            val eMix = smoothStep(0.05f, 0.85f, energy)

            // 背景环境星云光晕（idle 雾紫 → active 靛蓝）
            val auraColor = lerp(Color(0xFF736B80), Color(0xFF334DF2), eMix)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        auraColor.copy(alpha = (0.14f + 0.18f * energy).coerceIn(0f, 0.42f)),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = unit * 2.15f
                ),
                radius = unit * 2.15f,
                center = Offset(cx, cy)
            )

            val cosY = cos(yaw)
            val sinY = sin(yaw)
            val cosP = cos(pitch)
            val sinP = sin(pitch)

            for (pt in particles) {
                val frameRot = (TAU / 5f) * p * pt.speedMult + 0.05f * sin(TAU * (p * pt.k1 + pt.phaseBias))
                val theta = pt.baseAngle + frameRot

                val breathe = 0.022f * sin(TAU * (p * pt.k1 + pt.a6))
                val jit = jitA * sin(TAU * (p * pt.kj + pt.a7)) * (0.4f + 0.6f * pt.a6)
                val r = ringRadius * (1f + pt.g * ringWidth) + breathe + jit

                val x0 = r * cos(theta)
                val y0 = r * sin(theta)
                val z0 = pt.z0

                // 3D Yaw / Pitch 旋转投影
                val x1 = x0 * cosY + z0 * sinY
                val z1 = -x0 * sinY + z0 * cosY
                val y2 = y0 * cosP - z1 * sinP
                val z2 = y0 * sinP + z1 * cosP
                val persp = 1f / (1f - 0.14f * z2).coerceAtLeast(0.4f)

                val sx = cx + x1 * unit * persp
                val sy = cy + y2 * unit * persp

                val tw = 0.62f + 0.38f * sin(TAU * (p * pt.kt + pt.a1))
                val edge = 1f - 0.35f * kotlin.math.abs(pt.g)
                val stretch = 1f + stretchG * (0.3f + 0.7f * pt.a6)
                val brightness = (tw * edge * lowGain / sqrt(stretch)).coerceIn(0.10f, 1f)

                val idleCol = lerp(idleWarmWhite, idleLilac, pt.a4)
                val activeCol = if (pt.isIceHighlight) iceWhite else lerp(activeCyan, activeIndigo, pt.a4)
                val col = lerp(idleCol, activeCol, eMix).copy(alpha = brightness)

                val basePx = (1.15f + 1.35f * pt.a7 * pt.a7) * persp * density

                if (stretch > 1.25f) {
                    // 声波激发径向拉丝光束
                    val dx = sx - cx
                    val dy = sy - cy
                    val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                    val ux = dx / len
                    val uy = dy / len
                    val halfStreak = basePx * (0.75f + (stretch - 1f) * 1.45f)
                    drawLine(
                        color = col,
                        start = Offset(sx - ux * halfStreak, sy - uy * halfStreak),
                        end = Offset(sx + ux * halfStreak, sy + uy * halfStreak),
                        strokeWidth = (basePx * 1.15f).coerceIn(1.2f, 4.2f),
                        cap = StrokeCap.Round
                    )
                } else {
                    drawCircle(
                        color = col,
                        radius = basePx.coerceIn(1.0f, 3.2f),
                        center = Offset(sx, sy)
                    )
                }
            }
        }

        // 左上角极简模式标签（L1 本地脱敏保障）
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (isListening) Color(0xFF4CB782) else Color(0xFF8F98F5))
            )
            Text(
                text = statusText,
                style = TraceTypography.metaCaption,
                color = Color(0xFFEDEDEF).copy(alpha = 0.85f)
            )
        }

        // 底部左侧实时转写文字 + 右侧原版脉动麦克风圆钮
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = transcriptText.ifBlank {
                        if (isListening) "聆听中…" else "语音提问"
                    },
                    style = TraceTypography.metaCaption,
                    color = if (transcriptText.isNotBlank()) Color(0xFFEDEDEF) else Color(0xFFA0A0A8),
                    maxLines = 2
                )
            }

            // 原版脉动麦克风圆钮（r = 18dp, rgb(242,237,255) + 紫色脉动光环）
            val micScale = 1f + 0.08f * energy
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .applePressable(enableHaptic = true, onClick = onToggleVoice),
                contentAlignment = Alignment.Center
            ) {
                // 声波脉动光环
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = Color(0xFF856BFF).copy(alpha = (0.24f + 0.34f * energy).coerceIn(0f, 0.65f)),
                        radius = size.minDimension * 0.42f * (1f + 0.22f * low)
                    )
                    if (isListening) {
                        drawCircle(
                            color = Color(0xFF57BDFF).copy(alpha = 0.65f),
                            radius = size.minDimension * 0.46f,
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size((32f * micScale).dp)
                        .clip(CircleShape)
                        .background(if (isListening) Color(0xFF5E6AD2) else Color(0xFFF2EDFF))
                        .border(1.5.dp, Color(0xE69E85FF), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isListening) "■" else "MIC",
                        style = TraceTypography.codeCaption,
                        color = if (isListening) Color.White else Color(0xFF5C4DD9)
                    )
                }
            }
        }
    }
}

private const val TAU = (2.0 * PI).toFloat()

private data class RingParticle(
    val baseAngle: Float,
    val speedMult: Int,
    val k1: Int,
    val kt: Int,
    val kj: Float,
    val phaseBias: Float,
    val g: Float,
    val z0: Float,
    val a1: Float,
    val a4: Float,
    val a6: Float,
    val a7: Float,
    val isIceHighlight: Boolean
)

private fun generateRingParticles(count: Int): List<RingParticle> {
    // 确定性 LCG 随机数，保证零闪烁且双频 60% m=1 / 40% m=2
    var seed = 0x5E6AD213L
    fun nextFloat(): Float {
        seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
        return (seed.toFloat() / 4294967296f)
    }

    return List(count) { i ->
        val speedMult = if (i < (count * 0.6f).toInt()) 1 else 2
        val a1 = nextFloat()
        val a2 = nextFloat()
        val a3 = nextFloat()
        val a4 = nextFloat()
        val a6 = nextFloat()
        val a7 = nextFloat()
        val a8 = nextFloat()
        val a9 = nextFloat()
        val k1 = 1 + (i % 3)
        val kt = 2 + (i % 4)
        val bk = i % 4
        RingParticle(
            baseAngle = (i.toFloat() / count.toFloat()) * TAU + nextFloat() * 0.06f,
            speedMult = speedMult,
            k1 = k1,
            kt = kt,
            kj = (5 + (9 * a8).toInt()).toFloat(),
            phaseBias = (bk + 0.5f) * 0.25f,
            g = (a2 + a3 - 1f) * (0.80f + 0.20f * a9),
            z0 = (a8 - 0.5f) * 0.16f,
            a1 = a1,
            a4 = a4,
            a6 = a6,
            a7 = a7,
            isIceHighlight = a4 > 0.88f
        )
    }
}

private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
