package com.traceledger.app.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * 动效 #10：`wallet-stacked-cards-fan` — 卡包彩虹叠卡弹性展开（1:1 保留 Stringers 真实物理引擎）：
 * - 半隐式欧拉物理积分器（substep ≤ 1/240s，单位质量 mass = 1）；
 * - 逐卡递减刚度与阻尼：静息/下拉扇开 `k = 230 - i * 16`, `c = 23 - i * 0.8`；
 *   选中卡片 `k = 210, c = 21`，其余收起 `k = 150 - i * 8, c = 21`；
 * - 橡皮筋下拉扇开：`lim = 260`, `f = 0.25 + 0.2 * i`，向下轻拽卡叠如瀑布波浪弹性散开；
 * - 速度驱动 3D 俯仰倾角：`tilt = clamp(-vy * 0.011, -16, 16)°` + 随倾角移动的高光扫光；
 * - 选中/取消缩放脉冲：`k = 320, c = 20`，瞬时速度脉冲 `scaleV -= 1.6 / -0.9`；
 * - 下方详情面板弹簧：`k = 190, c = 23` 丝滑跟入。
 */
@Composable
fun WalletStackedCardsFan(
    accounts: List<Account>,
    masked: Boolean,
    modifier: Modifier = Modifier,
    onCalibrateAccount: ((Account) -> Unit)? = null,
    onEditAccount: ((Account) -> Unit)? = null,
    onInspectAccount: ((Account) -> Unit)? = null,
    onArchiveAccount: ((Account) -> Unit)? = null
) {
    if (accounts.isEmpty()) return
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val cards = remember(accounts) { accounts }
    val count = cards.size
    val peekDp = when {
        count <= 5 -> 58f
        count <= 8 -> 48f
        else -> 42f
    }
    val cardHeightDp = 184f

    var selectedIdx by remember(count) { mutableIntStateOf(-1) }
    var rawDragDp by remember(count) { mutableFloatStateOf(0f) }

    // 物理状态数组（单位：dp / dp·s⁻¹）
    val ys = remember(count) { mutableStateListOf<Float>().apply { repeat(count) { add(it * peekDp) } } }
    val vs = remember(count) { FloatArray(count) }
    val scales = remember(count) { mutableStateListOf<Float>().apply { repeat(count) { add(1f) } } }
    val scaleVs = remember(count) { FloatArray(count) }
    var sheetProgress by remember(count) { mutableFloatStateOf(0f) }
    var sheetVel by remember(count) { mutableFloatStateOf(0f) }

    // 橡皮筋公式（lim = 260dp）
    val lim = 260f
    val pullDp = if (rawDragDp == 0f) 0f else {
        val sign = if (rawDragDp >= 0f) 1f else -1f
        sign * lim * (1f - 1f / ((abs(rawDragDp) / lim) * 0.9f + 1f))
    }

    val restingStackHeightDp = cardHeightDp + (count - 1) * peekDp + 32f
    val hasQuickActions = onCalibrateAccount != null || onEditAccount != null || onInspectAccount != null
    val selectedStageHeightDp = cardHeightDp + if (hasQuickActions) 216f else 160f
    val stageHeightDp = if (selectedIdx >= 0) {
        selectedStageHeightDp
    } else {
        restingStackHeightDp + max(0f, pullDp * 0.45f)
    }

    // 240Hz 半隐式欧拉物理主循环
    LaunchedEffect(count) {
        var lastNs = 0L
        while (isActive) {
            withFrameNanos { nowNs ->
                if (lastNs == 0L) {
                    lastNs = nowNs
                    return@withFrameNanos
                }
                val rawDt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                lastNs = nowNs

                val sel = selectedIdx
                val pl = if (rawDragDp == 0f) 0f else {
                    val sign = if (rawDragDp >= 0f) 1f else -1f
                    sign * lim * (1f - 1f / ((abs(rawDragDp) / lim) * 0.9f + 1f))
                }
                val sheetTarget = if (sel >= 0) 1f else 0f

                val sub = ceil(rawDt * 240f - 1e-6f).toInt().coerceAtLeast(1)
                val dt = rawDt / sub

                val localY = FloatArray(count) { ys[it] }
                val localS = FloatArray(count) { scales[it] }
                var sh = sheetProgress
                var shv = sheetVel

                repeat(sub) {
                    for (i in 0 until count) {
                        val targetY = if (sel >= 0) {
                            if (i == sel) {
                                max(0f, pl) * 0.6f
                            } else {
                                val slot = if (i < sel) i else i - 1
                                stageHeightDp + 36f + slot * 26f
                            }
                        } else {
                            val f = if (pl >= 0f) 0.25f + 0.20f * i else 0.12f + 0.06f * i
                            i * peekDp + pl * f
                        }

                        val (kY, cY) = when {
                            sel == i -> 210f to 21f
                            sel >= 0 -> (150f - i * 8f) to 21f
                            else -> (230f - i * 16f) to (23f - i * 0.8f)
                        }
                        val ay = -kY * (localY[i] - targetY) - cY * vs[i]
                        vs[i] += ay * dt
                        localY[i] += vs[i] * dt

                        val aS = -320f * (localS[i] - 1f) - 20f * scaleVs[i]
                        scaleVs[i] += aS * dt
                        localS[i] += scaleVs[i] * dt
                    }

                    val aSh = -190f * (sh - sheetTarget) - 23f * shv
                    shv += aSh * dt
                    sh += shv * dt
                }

                for (i in 0 until count) {
                    if (abs(ys[i] - localY[i]) > 0.01f) ys[i] = localY[i]
                    if (abs(scales[i] - localS[i]) > 0.0005f) scales[i] = localS[i]
                }
                if (abs(sheetProgress - sh) > 0.0005f) sheetProgress = sh.coerceIn(0f, 1.15f)
                sheetVel = shv
            }
        }
    }

    fun selectCard(idx: Int) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (selectedIdx == idx) {
            scaleVs[idx] -= 0.9f
            selectedIdx = -1
        } else {
            selectedIdx = idx
            scaleVs[idx] -= 1.6f
        }
        rawDragDp = 0f
    }

    val activeAccount = cards.getOrNull(selectedIdx)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 顶部极简标题行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (selectedIdx >= 0 && activeAccount != null) {
                    activeAccount.name
                } else {
                    "点按卡片查看账户"
                },
                style = TraceTypography.sectionLabel,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            if (selectedIdx >= 0) {
                Text(
                    text = "收起",
                    style = TraceTypography.sectionLabel,
                    color = colors.accentTeal,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(TraceSpacing.ChipRadius))
                        .background(colors.accentSoft)
                        .applePressable(enableHaptic = true) { selectCard(selectedIdx) }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        // 叠卡物理舞台（卡数 <= 4 支持纵向橡皮筋下拉扇开；多卡时优先让外层页面顺畅滚动，展开后仍可下滑收起）
        val enableStageDrag = selectedIdx >= 0 || count <= 4
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(stageHeightDp.dp)
                .then(
                    if (enableStageDrag) {
                        Modifier.pointerInput(count, selectedIdx) {
                            detectVerticalDragGestures(
                                onDragStart = { rawDragDp = 0f },
                                onVerticalDrag = { _, dragAmount ->
                                    rawDragDp += dragAmount / density.density
                                },
                                onDragEnd = {
                                    if (selectedIdx >= 0 && rawDragDp > 70f) {
                                        scaleVs[selectedIdx] -= 0.9f
                                        selectedIdx = -1
                                    }
                                    rawDragDp = 0f
                                },
                                onDragCancel = { rawDragDp = 0f }
                            )
                        }
                    } else Modifier
                )
        ) {
            val cardShape = RoundedCornerShape(20.dp)

            // 展开后的底部增量详情面板（消除与上方主卡的重复标题与余额）
            val pc = sheetProgress.coerceIn(0f, 1f)
            if (pc > 0.02f && activeAccount != null) {
                val sheetBaseY = with(density) { (cardHeightDp + 14f).dp.toPx() }
                val slideOffset = with(density) { ((1f - sheetProgress) * 110f).dp.toPx() }
                GroupedSurfaceCard(
                    radius = TraceSpacing.PanelRadius,
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(1f)
                        .graphicsLayer {
                            translationY = sheetBaseY + slideOffset
                            alpha = pc
                        }
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (activeAccount.type == AccountType.CREDIT_CARD && (activeAccount.creditLimitCents ?: 0L) > 0L) {
                            val limit = activeAccount.creditLimitCents ?: 1L
                            val used = (-activeAccount.balanceCents).coerceAtLeast(0L)
                            val avail = (limit - used).coerceAtLeast(0L)
                            val ratio = (used.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceSub)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio.coerceAtLeast(0.03f))
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(if (ratio > 0.8f) colors.warningRed else colors.primaryCtaBg)
                                )
                            }
                            LinearMetricStrip(
                                cells = listOf(
                                    LinearMetricCell(
                                        label = "可用额度",
                                        value = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(avail)}",
                                        valueColor = colors.incomeGreen
                                    ),
                                    LinearMetricCell(
                                        label = "授信总额",
                                        value = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(limit)}",
                                        valueColor = colors.inkPrimary
                                    ),
                                    LinearMetricCell(
                                        label = "账单/还款",
                                        value = "${activeAccount.billingDay ?: 5}日 / ${activeAccount.repaymentDay ?: 23}日",
                                        valueColor = colors.inkSecondary
                                    )
                                )
                            )
                        } else {
                            LinearMetricStrip(
                                cells = listOf(
                                    LinearMetricCell(
                                        label = "账户归类",
                                        value = walletAccountTag(activeAccount.type),
                                        valueColor = colors.inkPrimary
                                    ),
                                    LinearMetricCell(
                                        label = "卡号标识",
                                        value = activeAccount.cardLast4?.let { "•••• $it" } ?: "电子钱包",
                                        valueColor = colors.inkSecondary
                                    )
                                )
                            )
                        }

                        if (hasQuickActions) {
                            InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                onCalibrateAccount?.let { cb ->
                                    LinearAttributeChip(
                                        label = "校准余额",
                                        onClick = { cb(activeAccount) }
                                    )
                                }
                                onInspectAccount?.let { cb ->
                                    LinearAttributeChip(
                                        label = "查看明细",
                                        onClick = { cb(activeAccount) }
                                    )
                                }
                                onEditAccount?.let { cb ->
                                    LinearAttributeChip(
                                        label = "编辑",
                                        onClick = { cb(activeAccount) }
                                    )
                                }
                                onArchiveAccount?.let { cb ->
                                    LinearAttributeChip(
                                        label = "移除",
                                        destructive = true,
                                        onClick = {
                                            selectedIdx = -1
                                            cb(activeAccount)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5 张彩虹渐变叠卡（按索引层叠，选中卡置顶）
            cards.forEachIndexed { idx, acc ->
                val yDp = ys[idx]
                val s = scales[idx]
                val vel = vs[idx]
                // 速度驱动 3D 俯仰倾角 tilt = clamp(-vy * 0.011, -16, 16)°
                val tiltDeg = (-vel * 0.011f).coerceIn(-16f, 16f)
                val sheenAlpha = ((abs(tiltDeg) / 16f) * 0.35f + 0.06f).coerceIn(0f, 0.45f)
                val skin = rainbowCardSkin(idx, acc.type)

                // 远离舞台底部后隐去，防视觉干扰
                val cardAlpha = if (selectedIdx >= 0 && selectedIdx != idx) {
                    (1f - pc * 0.92f).coerceIn(0f, 1f)
                } else 1f

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(cardHeightDp.dp)
                        .zIndex(if (selectedIdx == idx) 20f else (2f + idx))
                        .graphicsLayer {
                            translationY = with(density) { yDp.dp.toPx() }
                            scaleX = s
                            scaleY = s
                            rotationX = tiltDeg
                            cameraDistance = 14f * density.density
                            alpha = cardAlpha
                            shadowElevation = if (selectedIdx == idx) 22f else (8f + idx * 2f)
                            shape = cardShape
                            clip = false
                        }
                        .clip(cardShape)
                        .background(Brush.linearGradient(listOf(skin.start, skin.mid, skin.end)))
                        .border(
                            width = 0.85.dp,
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.48f), Color.White.copy(alpha = 0.06f))
                            ),
                            shape = cardShape
                        )
                        .pointerInput(idx, selectedIdx) {
                            detectTapGestures { selectCard(idx) }
                        }
                ) {
                    // 双光斑装饰 + 随速度倾角移动的动态扫光
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(skin.orbA.copy(alpha = 0.38f), Color.Transparent),
                                center = Offset(size.width * 0.85f, size.height * 0.18f),
                                radius = size.width * 0.52f
                            ),
                            radius = size.width * 0.52f,
                            center = Offset(size.width * 0.85f, size.height * 0.18f)
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(skin.orbB.copy(alpha = 0.28f), Color.Transparent),
                                center = Offset(size.width * 0.14f, size.height * 0.92f),
                                radius = size.width * 0.45f
                            ),
                            radius = size.width * 0.45f,
                            center = Offset(size.width * 0.14f, size.height * 0.92f)
                        )
                        val sheenY = (0.12f - tiltDeg / 28f) * size.height
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = sheenAlpha),
                                    Color.Transparent
                                ),
                                startY = sheenY - size.height * 0.25f,
                                endY = sheenY + size.height * 0.35f
                            )
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        // 叠放露出的顶部卡头：账户名 + 尾号 + 右对齐余额
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp)
                            ) {
                                Icon(
                                    imageVector = if (acc.type == AccountType.CREDIT_CARD || acc.type == AccountType.DEBIT_CARD) {
                                        TraceIcons.CreditCard
                                    } else TraceIcons.Wallet,
                                    contentDescription = acc.name,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = acc.name,
                                    style = TraceTypography.bodyPrimary,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (masked) "¥****" else MoneyFormatter.formatSigned(acc.balanceCents, showPlusForPositive = false),
                                style = TraceTypography.listAmount,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        // 卡片底部信息（种类标签 + 尾号）
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text(
                                text = walletAccountTag(acc.type),
                                style = TraceTypography.metaCaption,
                                color = Color.White.copy(alpha = 0.88f)
                            )
                            acc.cardLast4?.let { last4 ->
                                Text(
                                    text = if (masked) "••••" else "尾号 $last4",
                                    style = TraceTypography.monoCaption,
                                    color = Color.White.copy(alpha = 0.82f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class RainbowCardSkin(
    val start: Color,
    val mid: Color,
    val end: Color,
    val orbA: Color,
    val orbB: Color
)

private fun rainbowCardSkin(index: Int, type: AccountType): RainbowCardSkin = when {
    type == AccountType.WECHAT || index % 5 == 0 -> RainbowCardSkin(
        start = Color(0xFF102A26),
        mid = Color(0xFF153E36),
        end = Color(0xFF0C1D1B),
        orbA = Color(0xFF3FA076),
        orbB = Color(0xFF28968A)
    )
    type == AccountType.ALIPAY || index % 5 == 1 -> RainbowCardSkin(
        start = Color(0xFF1A1D36),
        mid = Color(0xFF2B3160),
        end = Color(0xFF121424),
        orbA = Color(0xFF6B74D6),
        orbB = Color(0xFF4953B5)
    )
    type == AccountType.CREDIT_CARD || index % 5 == 2 -> RainbowCardSkin(
        start = Color(0xFF212126),
        mid = Color(0xFF17171B),
        end = Color(0xFF101013),
        orbA = Color(0xFF7B83D9),
        orbB = Color(0xFF70707A)
    )
    type == AccountType.DEBIT_CARD || index % 5 == 3 -> RainbowCardSkin(
        start = Color(0xFF2E1B1F),
        mid = Color(0xFF4A272A),
        end = Color(0xFF1B1214),
        orbA = Color(0xFFD66A46),
        orbB = Color(0xFFC99E44)
    )
    else -> RainbowCardSkin(
        start = Color(0xFF142433),
        mid = Color(0xFF1C3850),
        end = Color(0xFF0E1822),
        orbA = Color(0xFF499AC4),
        orbB = Color(0xFF6774C9)
    )
}

private fun walletAccountTag(type: AccountType): String = when (type) {
    AccountType.WECHAT -> "微信零钱 / 零钱通"
    AccountType.ALIPAY -> "支付宝 / 余额宝"
    AccountType.CREDIT_CARD -> "信用消费账户"
    AccountType.DEBIT_CARD -> "银行借记储蓄卡"
    AccountType.CAMPUS_CARD -> "校园一卡通"
    AccountType.CASH -> "现金资金账户"
}
