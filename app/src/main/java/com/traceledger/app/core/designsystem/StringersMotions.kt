package com.traceledger.app.core.designsystem

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeChild
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 动效 #1：`3d-drum-balance-pop-in` — 3D 滚筒资产/支出数字跳动。
 * 按位拆分数字，变化时呈现机械滚筒式垂直滑转入场（GPU-Only，tnum 防抖）。
 */
@Composable
fun RollingDrumAmount(
    amountCents: Long,
    masked: Boolean,
    showNegativeSign: Boolean = false,
    prefix: String = "¥",
    intStyle: TextStyle = TraceTypography.displayAmount,
    fracStyle: TextStyle = TraceTypography.displayAmountFraction,
    intColor: Color = LocalTraceColors.current.inkPrimary,
    fracColor: Color = LocalTraceColors.current.inkSecondary,
    modifier: Modifier = Modifier
) {
    val (intPart, fracPart) = remember(amountCents) { MoneyFormatter.splitFormattedParts(amountCents) }
    val signPrefix = if (showNegativeSign && amountCents < 0L && !masked) "-$prefix" else prefix

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            text = signPrefix,
            style = fracStyle,
            color = fracColor,
            modifier = Modifier.padding(bottom = 3.dp, end = 3.dp)
        )
        if (masked) {
            Text(text = "****", style = intStyle, color = intColor)
        } else {
            val digits = intPart.toList()
            Row(verticalAlignment = Alignment.Bottom) {
                digits.forEachIndexed { idx, ch ->
                    RollingDrumGlyph(
                        key = idx,
                        char = ch,
                        style = intStyle,
                        color = intColor
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.padding(bottom = 3.dp)
            ) {
                Text(text = ".", style = fracStyle, color = fracColor)
                fracPart.forEachIndexed { idx, ch ->
                    RollingDrumGlyph(
                        key = 100 + idx,
                        char = ch,
                        style = fracStyle,
                        color = fracColor
                    )
                }
            }
        }
    }
}

@Composable
private fun RollingDrumGlyph(
    key: Int,
    char: Char,
    style: TextStyle,
    color: Color
) {
    AnimatedContent(
        targetState = char,
        transitionSpec = {
            val up = targetState >= initialState
            val enter = slideInVertically(
                animationSpec = TraceMotion.appleTween(220),
                initialOffsetY = { if (up) it / 2 else -it / 2 }
            ) + fadeIn(TraceMotion.appleTween(180))
            val exit = slideOutVertically(
                animationSpec = TraceMotion.appleTween(180),
                targetOffsetY = { if (up) -it / 2 else it / 2 }
            ) + fadeOut(TraceMotion.appleTween(140))
            ContentTransform(enter, exit)
        },
        label = "drumGlyph_$key"
    ) { targetChar ->
        Text(
            text = targetChar.toString(),
            style = style,
            color = color
        )
    }
}

/**
 * 动效 #2：`motion-blur-rolling-counter` — 丝滑滚动计数器（支持点按 ±、长按连发与上下拖动拨数）。
 * 适用于月度预算调整与目标金额步进。
 */
@Composable
fun MotionBlurRollingCounter(
    valueYuan: Long,
    onValueChange: (Long) -> Unit,
    modifier: Modifier = Modifier,
    stepYuan: Long = 100L,
    minYuan: Long = 200L,
    maxYuan: Long = 100_000L
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var dragAccumulator by remember { mutableFloatStateOf(0f) }
    var isRolling by remember { mutableStateOf(false) }

    val motionScale by animateFloatAsState(
        targetValue = if (isRolling) 1.04f else 1f,
        animationSpec = TraceMotion.appleSpring(),
        label = "counterScale"
    )

    fun adjust(delta: Long) {
        val next = (valueYuan + delta).coerceIn(minYuan, maxYuan)
        if (next != valueYuan) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onValueChange(next)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.background)
            .border(TraceSpacing.HairlineWidth, colors.hairline, RoundedCornerShape(16.dp))
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 减号按钮（支持点按与长按连发）
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(colors.surfaceSub)
                .pointerInput(valueYuan) {
                    detectTapGestures(
                        onPress = {
                            isRolling = true
                            adjust(-stepYuan)
                            val repeatJob = scope.launch {
                                delay(360L)
                                var current = (valueYuan - stepYuan).coerceIn(minYuan, maxYuan)
                                while (current > minYuan) {
                                    current = (current - stepYuan).coerceIn(minYuan, maxYuan)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onValueChange(current)
                                    delay(90L)
                                }
                            }
                            tryAwaitRelease()
                            repeatJob.cancel()
                            isRolling = false
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Text(text = "−", style = TraceTypography.titleLarge, color = colors.inkPrimary)
        }

        // 中央支持上下拖拽拨数的滚筒数值
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    scaleX = motionScale
                    scaleY = motionScale
                }
                .pointerInput(valueYuan) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            isRolling = true
                            dragAccumulator = 0f
                        },
                        onDragEnd = { isRolling = false },
                        onDragCancel = { isRolling = false },
                        onVerticalDrag = { _, dragAmount ->
                            dragAccumulator -= dragAmount // 向上拖增大，向下拖减小
                            val threshold = 24f
                            if (dragAccumulator >= threshold) {
                                dragAccumulator -= threshold
                                adjust(stepYuan)
                            } else if (dragAccumulator <= -threshold) {
                                dragAccumulator += threshold
                                adjust(-stepYuan)
                            }
                        }
                    )
                }
        ) {
            RollingDrumAmount(
                amountCents = valueYuan * 100L,
                masked = false,
                intStyle = TraceTypography.titleLarge,
                fracStyle = TraceTypography.metaCaption
            )
        }

        // 加号按钮（支持点按与长按连发）
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(colors.primaryCtaBg)
                .pointerInput(valueYuan) {
                    detectTapGestures(
                        onPress = {
                            isRolling = true
                            adjust(stepYuan)
                            val repeatJob = scope.launch {
                                delay(360L)
                                var current = (valueYuan + stepYuan).coerceIn(minYuan, maxYuan)
                                while (current < maxYuan) {
                                    current = (current + stepYuan).coerceIn(minYuan, maxYuan)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onValueChange(current)
                                    delay(90L)
                                }
                            }
                            tryAwaitRelease()
                            repeatJob.cancel()
                            isRolling = false
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Text(text = "+", style = TraceTypography.titleLarge, color = colors.primaryCtaText)
        }
    }
}

/**
 * 动效 #4：`wallet-stack-card-peek` — Apple Wallet 风格立体叠卡抽屉轻弹预览。
 * 多张账户卡按金属/石墨/青绿质感叠放，轻点任意卡弹簧抽出展示完整尾号、额度轨与账单日，再点平滑归位。
 */
@Composable
fun WalletStackCardDeck(
    accounts: List<Account>,
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    if (accounts.isEmpty()) return
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    var expandedIndex by remember(accounts.size) { mutableIntStateOf(-1) }

    val cardHeight = 148.dp
    val collapsedStep = 56.dp
    val expandedExtra = 104.dp

    val totalHeight by animateDpAsState(
        targetValue = cardHeight + collapsedStep * (accounts.size - 1) +
            if (expandedIndex in 0 until accounts.lastIndex) expandedExtra else 0.dp,
        animationSpec = TraceMotion.appleSpring(),
        label = "walletDeckHeight"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight)
    ) {
        accounts.forEachIndexed { idx, acc ->
            val isExpanded = idx == expandedIndex
            val targetOffsetY = collapsedStep * idx +
                if (expandedIndex >= 0 && idx > expandedIndex) expandedExtra else 0.dp
            val animatedY by animateDpAsState(
                targetValue = targetOffsetY,
                animationSpec = TraceMotion.appleSpring(),
                label = "walletCardY_$idx"
            )
            val animatedScale by animateFloatAsState(
                targetValue = when {
                    isExpanded -> 1.01f
                    expandedIndex >= 0 -> 0.985f
                    else -> 1f
                },
                animationSpec = TraceMotion.appleSpring(),
                label = "walletCardScale_$idx"
            )

            // 极客石墨多材质卡面梯度（Titanium / Graphite / Deep Teal / Slate）
            val (bgStart, bgEnd, cardInk, cardSubInk) = walletCardPalette(acc.type, colors.isDark)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cardHeight)
                    .offset { IntOffset(0, animatedY.roundToPx()) }
                    .graphicsLayer {
                        scaleX = animatedScale
                        scaleY = animatedScale
                        shadowElevation = if (isExpanded) 18f else (6f + idx * 2f)
                        shape = RoundedCornerShape(20.dp)
                        clip = false
                    }
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(bgStart, bgEnd)))
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = if (isExpanded) 0.28f else 0.14f),
                        shape = RoundedCornerShape(20.dp)
                    )
                    .pointerInput(idx) {
                        detectTapGestures {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            expandedIndex = if (expandedIndex == idx) -1 else idx
                        }
                    }
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // 叠放露出的顶部卡头：账户名 + 类型 + 金额
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (acc.type == AccountType.CREDIT_CARD || acc.type == AccountType.DEBIT_CARD) {
                                    TraceIcons.CreditCard
                                } else TraceIcons.Wallet,
                                contentDescription = acc.name,
                                tint = cardInk,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = acc.name,
                                style = TraceTypography.bodyPrimary,
                                color = cardInk
                            )
                            acc.cardLast4?.let {
                                Text(
                                    text = "•••• $it",
                                    style = TraceTypography.monoCaption,
                                    color = cardSubInk
                                )
                            }
                        }
                        Text(
                            text = if (masked) "¥****" else MoneyFormatter.formatSigned(acc.balanceCents, showPlusForPositive = false),
                            style = TraceTypography.listAmount,
                            color = cardInk
                        )
                    }

                    // 卡片下半区详细信息（抽出时一览无遗）
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (acc.type == AccountType.CREDIT_CARD && acc.creditLimitCents != null && acc.creditLimitCents > 0L) {
                            val used = (-acc.balanceCents).coerceAtLeast(0L)
                            val ratio = (used.toFloat() / acc.creditLimitCents.toFloat()).coerceIn(0f, 1f)
                            val avail = (acc.creditLimitCents - used).coerceAtLeast(0L)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(cardInk.copy(alpha = 0.16f))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio.coerceAtLeast(0.03f))
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(if (ratio > 0.8f) colors.warningRed else cardInk)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (masked) "可用 ¥****" else "可用额度 ¥${MoneyFormatter.formatUnsigned(avail)}",
                                    style = TraceTypography.metaCaption,
                                    color = cardSubInk
                                )
                                Text(
                                    text = "账单 ${acc.billingDay ?: 5}日 · 还款 ${acc.repaymentDay ?: 23}日",
                                    style = TraceTypography.monoCaption,
                                    color = cardSubInk
                                )
                            }
                        } else {
                            Text(
                                text = when (acc.type) {
                                    AccountType.WECHAT -> "微信支付 · 零钱/零钱通"
                                    AccountType.ALIPAY -> "支付宝 · 余额/余额宝"
                                    AccountType.DEBIT_CARD -> "银行借记卡"
                                    AccountType.CAMPUS_CARD -> "校园一卡通"
                                    else -> "现金资产账户"
                                },
                                style = TraceTypography.metaCaption,
                                color = cardSubInk
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class WalletCardColors(val start: Color, val end: Color, val ink: Color, val subInk: Color)

private fun walletCardPalette(type: AccountType, isDark: Boolean): WalletCardColors = when (type) {
    AccountType.WECHAT -> WalletCardColors(
        start = Color(0xFF132A27),
        end = Color(0xFF0E3E38),
        ink = Color(0xFFF3F8F7),
        subInk = Color(0xFFA7D3CC)
    )
    AccountType.ALIPAY -> WalletCardColors(
        start = Color(0xFF172238),
        end = Color(0xFF1E3256),
        ink = Color(0xFFF3F6FC),
        subInk = Color(0xFFAEC2E6)
    )
    AccountType.CREDIT_CARD -> WalletCardColors(
        start = Color(0xFF242429),
        end = Color(0xFF141418),
        ink = Color(0xFFF5F5F7),
        subInk = Color(0xFFA1A1AA)
    )
    AccountType.DEBIT_CARD -> if (isDark) {
        WalletCardColors(Color(0xFF2C2A27), Color(0xFF1B1917), Color(0xFFF6F4F0), Color(0xFFB5AFA6))
    } else {
        WalletCardColors(Color(0xFF2B2E36), Color(0xFF1B1D23), Color(0xFFF5F5F7), Color(0xFFA8ADB8))
    }
    else -> WalletCardColors(
        start = Color(0xFF27272A),
        end = Color(0xFF18181B),
        ink = Color(0xFFF4F4F5),
        subInk = Color(0xFFA1A1AA)
    )
}

/**
 * 动效 #5：`liquid-glass-floating-tabbar` × Apple 原生级液态玻璃折射底栏（120fps 零重组）：
 * - 移除过厚不透明蒙版，改用通透 `HazeMaterials.ultraThin` + 低透明度微润层让底层色彩真正透出；
 * - Android 13+（API 33+）接入硬件 AGSL `RuntimeShader`：实时计算液态水滴胶囊边缘凸透镜折射、
 *   RGB 边缘色散、顶部菲涅尔亮弧与内部焦散微光，且仅在 Draw 阶段更新 uniform（0 次 Recomposition）；
 * - 穿镜图标连续光学放大：随着水滴胶囊滑过各 Tab，图标与文字随距离连续缩放与折射跟手；
 * - 完整保留回落 `k=230, ζ=0.725`、抬升 `k=340, ζ=0.732` 与速度形变弹性曲线。
 */
data class FloatingTabItem(
    val label: String,
    val icon: ImageVector
)

private const val LIQUID_GLASS_AGSL = """
uniform shader composable;
uniform float2 resolution;
uniform float2 lensCenter;
uniform float2 lensHalfSize;
uniform float lift;
uniform float isDark;

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

half4 main(float2 fragCoord) {
    float2 p = fragCoord - lensCenter;
    float corner = min(lensHalfSize.x, lensHalfSize.y);
    float d = sdRoundBox(p, lensHalfSize, corner);

    if (d > 2.5) {
        return composable.eval(fragCoord);
    }

    float normDist = clamp(1.0 + d / max(corner, 1.0), 0.0, 1.0);
    float edgeBand = smoothstep(0.68, 1.0, normDist) * smoothstep(2.2, -0.4, d);
    float2 dir = length(p) > 0.001 ? normalize(p) : float2(0.0, 0.0);

    float refractPx = (1.6 + lift * 4.6) * edgeBand;
    float dispersionPx = (0.20 + lift * 0.95) * edgeBand;
    float2 centerShift = p * (-0.010 - lift * 0.028) * smoothstep(2.0, -6.0, d);

    float2 baseUv = clamp(fragCoord - dir * refractPx + centerShift, float2(0.0), resolution - float2(1.0));
    float2 redUv = clamp(baseUv + dir * dispersionPx, float2(0.0), resolution - float2(1.0));
    float2 blueUv = clamp(baseUv - dir * dispersionPx, float2(0.0), resolution - float2(1.0));

    half r = composable.eval(redUv).r;
    half4 gSample = composable.eval(baseUv);
    half b = composable.eval(blueUv).b;
    half4 color = half4(r, gSample.g, b, gSample.a);

    float rim = smoothstep(-2.0, -0.25, d) * smoothstep(1.0, -0.15, d);
    float topFresnel = clamp(-p.y / max(lensHalfSize.y, 1.0), 0.0, 1.0);
    float fresnelStrength = isDark > 0.5 ? 0.85 : 0.62;
    float spec = (rim * (0.10 + 0.16 * topFresnel) + smoothstep(0.76, 1.0, topFresnel) * smoothstep(-6.0, 0.0, d) * 0.05) * fresnelStrength;

    color.rgb += half3(spec);
    return color;
}
"""

@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun LiquidGlassFloatingTabBar(
    items: List<FloatingTabItem>,
    selectedIndex: Int,
    hazeState: HazeState,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val count = items.size.coerceAtLeast(1)

    val selAnim = remember { Animatable(selectedIndex.toFloat()) }
    val liftAnim = remember { Animatable(0f) }
    var dragPreviewSlot by remember { mutableIntStateOf(-1) }
    val activeSlot = if (dragPreviewSlot in 0 until count) dragPreviewSlot else selectedIndex

    val settleSpring = remember { spring<Float>(dampingRatio = 0.725f, stiffness = 230f) }
    val liftSpring = remember { spring<Float>(dampingRatio = 0.732f, stiffness = 340f) }

    val glassShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIQUID_GLASS_AGSL) }.getOrNull()
        } else {
            null
        }
    }

    LaunchedEffect(selectedIndex) {
        if (dragPreviewSlot < 0) {
            selAnim.animateTo(selectedIndex.toFloat(), settleSpring)
        }
    }

    val translucentTint = colors.glassBar.copy(alpha = if (colors.isDark) 0.38f else 0.52f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        // Apple 原生级液态玻璃胶囊壳（外层真实透光模糊 + 内层 AGSL 凸透镜实时折射）
        BoxWithConstraints(
            modifier = Modifier
                .width(284.dp)
                .height(56.dp)
                .graphicsLayer {
                    shadowElevation = 24f
                    shape = CircleShape
                    clip = false
                }
                .clip(CircleShape)
                .graphicsLayer {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && glassShader != null && size.width > 0f && size.height > 0f) {
                        val pos = selAnim.value
                        val vel = selAnim.velocity
                        val lf = liftAnim.value.coerceIn(0f, 1.2f)
                        val motionIntensity = (lf + min(1.0f, abs(vel) * 0.25f)).coerceIn(0f, 1.3f)
                        val padPx = 4.dp.toPx()
                        val innerW = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val slotW = innerW / count
                        val stretchX = 1f + min(0.32f, abs(vel) * 0.045f)
                        val squashY = 1f - min(0.12f, abs(vel) * 0.012f)
                        val leadPx = (vel * 0.015f).coerceIn(-1f, 1f) * 3.dp.toPx()
                        val halfW = (slotW * 0.5f) * (1f + 0.08f * lf) * stretchX
                        val halfH = ((size.height - padPx * 2f) * 0.5f) * (1f + 0.08f * lf) * squashY
                        val cx = padPx + slotW * (pos + 0.5f) + leadPx
                        val cy = size.height * 0.5f - lf * 1.2.dp.toPx()

                        glassShader.setFloatUniform("resolution", size.width, size.height)
                        glassShader.setFloatUniform("lensCenter", cx, cy)
                        glassShader.setFloatUniform("lensHalfSize", halfW, halfH)
                        glassShader.setFloatUniform("lift", motionIntensity)
                        glassShader.setFloatUniform("isDark", if (colors.isDark) 1f else 0f)
                        renderEffect = AndroidRenderEffect
                            .createRuntimeShaderEffect(glassShader, "composable")
                            .asComposeRenderEffect()
                    }
                }
                .hazeChild(
                    state = hazeState,
                    style = HazeMaterials.ultraThin(translucentTint)
                )
                .background(
                    brush = Brush.verticalGradient(
                        colors = if (colors.isDark) {
                            listOf(Color.White.copy(alpha = 0.09f), Color.Black.copy(alpha = 0.16f))
                        } else {
                            listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.18f))
                        }
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        colors = if (colors.isDark) {
                            listOf(
                                Color.White.copy(alpha = 0.42f),
                                Color.White.copy(alpha = 0.08f),
                                Color(0xFF8F98F5).copy(alpha = 0.16f)
                            )
                        } else {
                            listOf(
                                Color.White.copy(alpha = 0.88f),
                                colors.hairline.copy(alpha = 0.45f),
                                Color.White.copy(alpha = 0.50f)
                            )
                        }
                    ),
                    shape = CircleShape
                )
                .padding(4.dp)
        ) {
            val slotWidth = maxWidth / count
            val slotWidthPx = with(density) { slotWidth.toPx() }

            // 液态水滴折射胶囊指示器（清澈高光玻璃态，Draw 阶段零重组跟随）
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        val pos = selAnim.value
                        val vel = selAnim.velocity
                        val lf = liftAnim.value.coerceIn(0f, 1.2f)
                        val stretchX = 1f + min(0.32f, abs(vel) * 0.045f)
                        val squashY = 1f - min(0.12f, abs(vel) * 0.012f)
                        val leadPx = (vel * 0.015f).coerceIn(-1f, 1f) * 3.dp.toPx()

                        translationX = slotWidthPx * pos + leadPx
                        translationY = -lf * 1.2.dp.toPx()
                        scaleX = (1f + 0.08f * lf) * stretchX
                        scaleY = (1f + 0.10f * lf) * squashY
                    }
                    .clip(CircleShape)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = if (colors.isDark) {
                                listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f))
                            } else {
                                listOf(Color.White.copy(alpha = 0.72f), Color.White.copy(alpha = 0.34f))
                            }
                        )
                    )
                    .border(
                        width = 0.85.dp,
                        brush = Brush.verticalGradient(
                            colors = if (colors.isDark) {
                                listOf(Color.White.copy(alpha = 0.46f), Color.White.copy(alpha = 0.08f))
                            } else {
                                listOf(Color.White, Color.White.copy(alpha = 0.38f))
                            }
                        ),
                        shape = CircleShape
                    )
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(count) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val pos = ((offset.x / size.width.toFloat()) * count - 0.5f)
                                    .coerceIn(0f, (count - 1).toFloat())
                                val slot = pos.roundToInt().coerceIn(0, count - 1)
                                dragPreviewSlot = slot
                                scope.launch { liftAnim.animateTo(1f, liftSpring) }
                                scope.launch { selAnim.snapTo(pos) }
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(slot)
                            },
                            onHorizontalDrag = { change, _ ->
                                val pos = ((change.position.x / size.width.toFloat()) * count - 0.5f)
                                    .coerceIn(-0.08f, (count - 1) + 0.08f)
                                scope.launch { selAnim.snapTo(pos) }
                                val slot = pos.roundToInt().coerceIn(0, count - 1)
                                if (slot != dragPreviewSlot) {
                                    dragPreviewSlot = slot
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(slot)
                                }
                            },
                            onDragEnd = {
                                val finalSlot = selAnim.value.roundToInt().coerceIn(0, count - 1)
                                dragPreviewSlot = -1
                                onSelect(finalSlot)
                                scope.launch { liftAnim.animateTo(0f, liftSpring) }
                                scope.launch { selAnim.animateTo(finalSlot.toFloat(), settleSpring) }
                            },
                            onDragCancel = {
                                dragPreviewSlot = -1
                                scope.launch { liftAnim.animateTo(0f, liftSpring) }
                                scope.launch { selAnim.animateTo(selectedIndex.toFloat(), settleSpring) }
                            }
                        )
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { idx, tab ->
                    val active = idx == activeSlot
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .graphicsLayer {
                                // 穿镜连续放大：水滴靠近该图标时自然光学隆起放大
                                val prox = (1f - abs(idx - selAnim.value)).coerceIn(0f, 1f)
                                val lf = liftAnim.value.coerceIn(0f, 1f)
                                val lensScale = 0.94f + (0.13f + 0.05f * lf) * prox
                                scaleX = lensScale
                                scaleY = lensScale
                            }
                            .applePressable(enableHaptic = true) {
                                onSelect(idx)
                                scope.launch { selAnim.animateTo(idx.toFloat(), settleSpring) }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (active) colors.inkPrimary else colors.inkSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = tab.label,
                            style = TraceTypography.metaCaption,
                            color = if (active) colors.inkPrimary else colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * 动效 #6：`multi-detent-spring-sheet` — 多档位弹簧吸附底部抽屉容器。
 * 支持顶部拖拽把手在「紧凑档 / 展开档」间平滑吸附切换，向下快速拖动触发收起。
 */
@Composable
fun MultiDetentSpringSheetContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (isExpandedDetent: Boolean) -> Unit
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var expandedDetent by remember { mutableStateOf(false) }
    val dragOffsetPx = remember { Animatable(0f) }

    val extraPadding by animateDpAsState(
        targetValue = if (expandedDetent) 36.dp else 0.dp,
        animationSpec = TraceMotion.appleSpring(),
        label = "detentHeight"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = dragOffsetPx.value.coerceAtLeast(-28f)
            }
            .background(colors.surface)
    ) {
        // 顶部弹簧吸附把手（支持上下拖动切换档位或轻点切换）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                dragOffsetPx.snapTo((dragOffsetPx.value + dragAmount.y).coerceIn(-64f, 220f))
                            }
                        },
                        onDragEnd = {
                            val current = dragOffsetPx.value
                            when {
                                current > 110f -> {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onDismiss()
                                }
                                current < -28f -> {
                                    if (!expandedDetent) {
                                        expandedDetent = true
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                                current > 36f && expandedDetent -> {
                                    expandedDetent = false
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            scope.launch {
                                dragOffsetPx.animateTo(0f, TraceMotion.appleSpring())
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                dragOffsetPx.animateTo(0f, TraceMotion.appleSpring())
                            }
                        }
                    )
                }
                .applePressable(enableHaptic = true) { expandedDetent = !expandedDetent }
                .padding(top = 6.dp, bottom = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.inkMuted.copy(alpha = 0.55f))
                )
            }
        }

        content(expandedDetent)

        if (extraPadding > 0.dp) {
            Spacer(modifier = Modifier.height(extraPadding))
        }
    }
}

/**
 * 动效 #8：`nebula-liquid-orb` — 60fps 纯 Canvas 星云液态光球。
 * 空闲态克制呼吸微光，AI 思考/分析态加速轨道旋流，零外部 Shader 依赖。
 */
@Composable
fun NebulaLiquidOrb(
    active: Boolean,
    size: Dp = 28.dp,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val transition = rememberInfiniteTransition(label = "nebulaOrb")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1600 else 4600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "nebulaPhase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.90f,
        targetValue = if (active) 1.08f else 1.02f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 900 else 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "nebulaPulse"
    )

    val coreAccent = colors.accentTeal
    val secondaryGlow = colors.chartSeries.getOrElse(2) { colors.incomeGreen }
    val specular = if (colors.isDark) Color.White else Color(0xFFE0F2FE)

    Canvas(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = pulse
                scaleY = pulse
            }
    ) {
        val r = this.size.minDimension / 2f
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f

        // 外环柔光晕
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(coreAccent.copy(alpha = if (active) 0.42f else 0.22f), Color.Transparent),
                center = Offset(cx, cy),
                radius = r * 1.15f
            ),
            radius = r * 1.15f,
            center = Offset(cx, cy)
        )

        // 液态星云主体球
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(coreAccent, secondaryGlow.copy(alpha = 0.85f), coreAccent.copy(alpha = 0.65f)),
                center = Offset(cx - r * 0.2f, cy - r * 0.2f),
                radius = r * 0.92f
            ),
            radius = r * 0.78f,
            center = Offset(cx, cy)
        )

        // 旋转液态流光核 1
        val ox1 = cx + cos(phase) * r * 0.26f
        val oy1 = cy + sin(phase) * r * 0.26f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(specular.copy(alpha = 0.85f), Color.Transparent),
                center = Offset(ox1, oy1),
                radius = r * 0.52f
            ),
            radius = r * 0.52f,
            center = Offset(ox1, oy1)
        )

        // 反向流光核 2
        val ox2 = cx + cos(-phase * 1.3f + 1.8f) * r * 0.24f
        val oy2 = cy + sin(-phase * 1.3f + 1.8f) * r * 0.24f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(secondaryGlow.copy(alpha = 0.75f), Color.Transparent),
                center = Offset(ox2, oy2),
                radius = r * 0.45f
            ),
            radius = r * 0.45f,
            center = Offset(ox2, oy2)
        )
    }
}

/**
 * 动效 #9：`gift-card-fan-split` — 资产卡包扇形裂变展开（1:1 保留 Stringers 真实物理参数）：
 * - 展开弹簧：`sp(0.62, 0.62)` → `dampingRatio = 0.62f, stiffness = 102.7f`，逐卡级联延迟 `ring * 85ms`；
 * - 收拢弹簧：`sp(0.45, 0.86)` → `dampingRatio = 0.86f, stiffness = 195.0f`，反向延迟 `(maxRing - ring) * 50ms`；
 * - 水平摇摆手势回弹：`damping = 9, stiffness = 140` → `dampingRatio = 0.38f, stiffness = 140f`；
 * - 底部支点旋转：`angle = f * (i * 8.6° + drag * (6° + ring * 1.5°))`，`openScale = isCenter ? 1.04 : 1 - ring * 0.045`；
 * - 金属高光扫过 `sheen`：`1100ms, CubicBezierEasing(0.42, 0, 0.58, 1)`，每卡 `70ms` 延迟。
 */
@Composable
fun GiftCardFanDeck(
    accounts: List<Account>,
    masked: Boolean,
    modifier: Modifier = Modifier
) {
    if (accounts.isEmpty()) return
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val fanOpenSpring = remember { spring<Float>(dampingRatio = 0.62f, stiffness = 102.70f) }
    val fanGatherSpring = remember { spring<Float>(dampingRatio = 0.86f, stiffness = 194.95f) }
    val swayReleaseSpring = remember { spring<Float>(dampingRatio = 0.38f, stiffness = 140f) }
    val easeInOut = remember { CubicBezierEasing(0.42f, 0f, 0.58f, 1f) }

    val cards = remember(accounts) { accounts.take(5) }
    val count = cards.size
    var isFanned by remember { mutableStateOf(true) }
    var focusedIndex by remember(count) { mutableIntStateOf(count / 2) }

    val fanAnimatables = remember(count) { List(count) { Animatable(0f) } }
    val sheenAnimatables = remember(count) { List(count) { Animatable(0f) } }
    val dragSway = remember { Animatable(0f) }

    val maxRing = remember(count, focusedIndex) {
        (0 until count).maxOfOrNull { abs(it - focusedIndex) } ?: 1
    }

    // 展开/收拢级联触发（严格遵循 85ms 展开 / 50ms 反向收拢 & 1100ms 斜角扫光）
    LaunchedEffect(isFanned, focusedIndex, count) {
        if (isFanned) {
            fanAnimatables.forEachIndexed { idx, anim ->
                val ring = abs(idx - focusedIndex)
                launch {
                    if (ring > 0) delay(ring * 85L)
                    anim.animateTo(1f, fanOpenSpring)
                }
            }
            sheenAnimatables.forEachIndexed { idx, sheen ->
                launch {
                    sheen.snapTo(0f)
                    delay(260L + idx * 70L)
                    sheen.animateTo(1f, tween(1100, easing = easeInOut))
                }
            }
        } else {
            fanAnimatables.forEachIndexed { idx, anim ->
                val ring = abs(idx - focusedIndex)
                launch {
                    val revDelay = (maxRing - ring).coerceAtLeast(0) * 50L
                    if (revDelay > 0L) delay(revDelay)
                    anim.animateTo(0f, fanGatherSpring)
                }
            }
        }
    }

    val activeAccount = cards.getOrNull(focusedIndex) ?: cards.first()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 扇形舞台（支持左右水平拖动摇摆 + 点击任意卡片切为主卡）
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(254.dp)
                .pointerInput(count) {
                    val halfW = (size.width * 0.5f).coerceAtLeast(1f)
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { _, dragAmount ->
                            scope.launch {
                                val next = (dragSway.value + dragAmount / halfW).coerceIn(-1.4f, 1.4f)
                                dragSway.snapTo(next)
                            }
                        },
                        onDragEnd = {
                            scope.launch { dragSway.animateTo(0f, swayReleaseSpring) }
                        },
                        onDragCancel = {
                            scope.launch { dragSway.animateTo(0f, swayReleaseSpring) }
                        }
                    )
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            val cardW = (maxWidth * 0.48f).coerceAtMost(184.dp)
            val cardH = 210.dp
            val cardWPx = with(density) { cardW.toPx() }
            val drag = dragSway.value

            // 渲染顺序：外环卡在底层，当前焦点卡永远置顶（zIndex）
            cards.forEachIndexed { idx, acc ->
                val rel = idx - focusedIndex
                val ring = abs(rel)
                val isCenter = rel == 0
                val f = fanAnimatables[idx].value
                val sheen = sheenAnimatables[idx].value

                val angleDeg = f * (rel * 8.8f + drag * (6f + ring * 1.5f))
                val liftDp = f * (if (isCenter) -10f else ring * 5f)
                val openScale = if (isCenter) 1.04f else (1f - ring * 0.045f).coerceAtLeast(0.84f)
                val finalScale = 1f + f * (openScale - 1f)
                val (bgStart, bgEnd, cardInk, cardSubInk) = walletCardPalette(acc.type, colors.isDark)

                Box(
                    modifier = Modifier
                        .padding(bottom = 18.dp)
                        .size(width = cardW, height = cardH)
                        .zIndex(if (isCenter) 10f else (5f - ring))
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0.5f, 1.0f)
                            translationY = with(density) { liftDp.dp.toPx() }
                            rotationZ = angleDeg
                            scaleX = finalScale
                            scaleY = finalScale
                            cameraDistance = 12f * density.density
                            shadowElevation = (6f + 10f * f + if (isCenter) 8f else 0f)
                            shape = RoundedCornerShape(20.dp)
                            clip = false
                        }
                        .clip(RoundedCornerShape(20.dp))
                        .background(Brush.linearGradient(listOf(bgStart, bgEnd)))
                        .border(
                            width = if (isCenter) 1.dp else 0.65.dp,
                            color = Color.White.copy(alpha = if (isCenter) 0.30f else 0.14f),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .pointerInput(idx, isFanned) {
                            detectTapGestures {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (!isFanned) {
                                    isFanned = true
                                } else if (focusedIndex == idx) {
                                    isFanned = false
                                } else {
                                    focusedIndex = idx
                                }
                            }
                        }
                ) {
                    // 20° 金属高光扫过层（specular sheen）
                    if (sheen in 0.01f..0.99f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = (-1.25f + 2.5f * sheen) * cardWPx
                                    rotationZ = 20f
                                }
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color.Transparent,
                                            Color.White.copy(alpha = 0.22f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (acc.type == AccountType.CREDIT_CARD || acc.type == AccountType.DEBIT_CARD) {
                                    TraceIcons.CreditCard
                                } else TraceIcons.Wallet,
                                contentDescription = acc.name,
                                tint = cardInk,
                                modifier = Modifier.size(18.dp)
                            )
                            acc.cardLast4?.let {
                                Text(
                                    text = "•• $it",
                                    style = TraceTypography.monoCaption,
                                    color = cardSubInk,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = acc.name,
                                style = TraceTypography.sectionLabel,
                                color = cardSubInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (masked) "¥****" else MoneyFormatter.formatSigned(acc.balanceCents, showPlusForPositive = false),
                                style = TraceTypography.titleMedium,
                                color = cardInk,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 底部居中焦点卡详情条 + 展开/收拢开关
        GroupedSurfaceCard(radius = 16.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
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
                        text = activeAccount.name + (activeAccount.cardLast4?.let { " · 尾号 $it" } ?: ""),
                        style = TraceTypography.bodyPrimary,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = walletAccountTypeLabel(activeAccount.type),
                        style = TraceTypography.metaCaption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = if (isFanned) "收起" else "展开",
                    style = TraceTypography.sectionLabel,
                    color = colors.accentTeal,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentSoft)
                        .applePressable(enableHaptic = true) { isFanned = !isFanned }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}

private fun walletAccountTypeLabel(type: AccountType): String = when (type) {
    AccountType.WECHAT -> "微信支付"
    AccountType.ALIPAY -> "支付宝"
    AccountType.CREDIT_CARD -> "信用卡"
    AccountType.DEBIT_CARD -> "储蓄卡"
    AccountType.CAMPUS_CARD -> "校园卡"
    AccountType.CASH -> "现金"
}
