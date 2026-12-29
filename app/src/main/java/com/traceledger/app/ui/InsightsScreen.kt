package com.traceledger.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.roundToInt
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.usecase.BudgetState
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.FixedPeriodNavigator
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.core.designsystem.verticalFadingEdges
import com.traceledger.app.ui.charts.IncomeExpenseBalanceCard
import com.traceledger.app.ui.charts.InteractiveCategoryDonutCard
import com.traceledger.app.ui.charts.InteractiveHeatmapCalendarCard
import com.traceledger.app.ui.charts.InteractiveTrendChartCard
import com.traceledger.app.ui.charts.WeekdayRhythmCard

/** 财务洞察页使用本机账本生成收支、预算、消费分组和流水明细。 */
@Composable
fun InsightsScreen(
    state: LedgerUiState,
    onSelectPeriodMode: (BillPeriodMode) -> Unit,
    onPrevPeriod: () -> Unit,
    onNextPeriod: () -> Unit,
    onJumpToday: () -> Unit,
    onClickTransaction: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val masked = state.privacyMaskEnabled
    var flowFocusIndex by remember { mutableIntStateOf(0) } // 0: 支出视角, 1: 收入视角
    val showIncome = flowFocusIndex == 1

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .verticalFadingEdges(topEdgeHeight = 0.dp, bottomEdgeHeight = 12.dp),
        contentPadding = PaddingValues(
            start = TraceSpacing.PageHorizontal,
            end = TraceSpacing.PageHorizontal,
            top = 12.dp,
            bottom = 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 顶栏 + 周期切换 + 固定坐标对称翻页条
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MainHeader("洞察") {
                    Text("本地分析", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                }
                AppleSegmentedControl(
                    options = BillPeriodMode.entries.map { it.label },
                    selectedIndex = state.periodMode.ordinal,
                    onSelect = { onSelectPeriodMode(BillPeriodMode.entries[it]) },
                    modifier = Modifier.fillMaxWidth()
                )
                FixedPeriodNavigator(
                    periodLabel = state.periodLabel,
                    isCurrentPeriod = state.isCurrentPeriod,
                    onPrev = onPrevPeriod,
                    onNext = onNextPeriod,
                    onJumpToday = onJumpToday
                )
            }
        }

        // P1 周期收支结余与环比对比概览卡（唯一主焦点）
        item {
            IncomeExpenseBalanceCard(
                periodTitle = "${state.periodMode.label}收支总览",
                expenseCents = state.summary.netExpenseCents,
                incomeCents = state.summary.incomeCents,
                refundCents = state.summary.refundCents,
                prevPeriodExpenseCents = state.prevPeriodExpenseCents,
                transactionCount = state.periodTransactionCount,
                averageExpenseCents = state.summary.averageExpenseCents,
                masked = masked
            )
        }

        // 支出 / 收入图表视角切换条
        item {
            AppleSegmentedControl(
                options = listOf("支出分析", "收入分析"),
                selectedIndex = flowFocusIndex,
                onSelect = { flowFocusIndex = it },
                height = 34.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 交互式收支趋势图（原生 Canvas 面积折线 / 柱状切换 + 手指滑动看点 + 均值虚线）
        item {
            InteractiveTrendChartCard(
                title = "${state.periodMode.label}${if (showIncome) "收入" else "支出"}趋势",
                points = state.trendPoints,
                showIncomeSeries = showIncome,
                masked = masked
            )
        }

        if (!showIncome && state.outlook != null && !masked) item {
            val estimate = state.outlook
            val budget = state.summary.budgetLimitCents
            val projected = estimate.projectedCents
            val status = when (estimate.state) {
                BudgetState.UNSET -> "未设月预算"
                BudgetState.OVER -> "已超出 ¥" + MoneyFormatter.formatUnsigned(estimate.netCents - budget)
                BudgetState.REACHED -> "预算已用完"
                BudgetState.PROJECTED_OVER -> "预计超出 ¥" + MoneyFormatter.formatUnsigned(checkNotNull(projected) - budget)
                BudgetState.WITHIN -> "预算内"
            }
            GroupedSurfaceCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("本月支出进度", style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                        Text(status, style = TraceTypography.metaCaption,
                            color = if (estimate.state == BudgetState.OVER) colors.warningRed else colors.inkSecondary)
                    }
                    if (projected != null) {
                        Text("预计月末 ¥" + MoneyFormatter.formatUnsigned(projected),
                            style = TraceTypography.titleMedium, color = colors.inkPrimary)
                    }
                    if (budget > 0L) {
                        val used = estimate.netCents.toDouble() / budget
                        val elapsed = estimate.elapsedDays.toFloat() / estimate.monthDays
                        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
                            val y = size.height / 2f
                            val margin = 4.dp.toPx()
                            val width = (size.width - 2 * margin).coerceAtLeast(0f)
                            drawLine(colors.surfaceSub, Offset(margin, y), Offset(margin + width, y),
                                margin * 2, StrokeCap.Round)
                            if (used > 0) drawLine(
                                if (used > 1) colors.warningRed else colors.accentTeal,
                                Offset(margin, y), Offset(margin + width * used.coerceAtMost(1.0).toFloat(), y),
                                margin * 2, StrokeCap.Round
                            )
                            val x = margin + width * elapsed
                            drawLine(colors.surface, Offset(x, 0f), Offset(x, size.height), 5.dp.toPx())
                            drawLine(colors.inkPrimary, Offset(x, 2.dp.toPx()), Offset(x, size.height - 2.dp.toPx()),
                                2.dp.toPx(), StrokeCap.Round)
                        }
                        Text("预算已用 ${(used * 1000).toLong() / 10.0}%   ·   本月已过 ${(elapsed * 100).roundToInt()}%",
                            style = TraceTypography.metaCaption, color = colors.inkPrimary)
                    }
                    val budgetLabel = if (budget > 0) "  /  月预算 ¥" + MoneyFormatter.formatUnsigned(budget) else ""
                    Text("净支出 ¥" + MoneyFormatter.formatUnsigned(estimate.netCents) + budgetLabel,
                        style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    val hint = when {
                        estimate.elapsedDays == estimate.monthDays -> "已到月末，按实际记录统计"
                        projected == null -> "满 7 天且至少有 3 个消费日后估算"
                        else -> "按已过 ${estimate.elapsedDays} 天的日均净支出估算"
                    }
                    Text("消费 ${estimate.activeDays} 天 · $hint",
                        style = TraceTypography.metaCaption, color = colors.inkSecondary)
                }
            }
        }

        // 交互式分类环形图（点击扇区/列表双向联动高亮）
        item {
            val activeBreakdown = if (showIncome) state.incomeBreakdown else state.breakdown
            val activeTotal = if (showIncome) state.summary.incomeCents else state.summary.netExpenseCents
            InteractiveCategoryDonutCard(
                title = if (showIncome) "收入来源构成" else "支出分类",
                breakdown = activeBreakdown,
                totalCents = activeTotal,
                masked = masked
            )
        }

        // 真实星期对齐的交互式月度消费热力日历（支出视角下展示）
        if (!showIncome && state.heatmapCells.isNotEmpty()) {
            item {
                InteractiveHeatmapCalendarCard(
                    monthTitle = "${state.anchorDate.monthValue}月",
                    firstDayOffset = state.heatmapFirstDayOffset,
                    cells = state.heatmapCells,
                    zeroSpendDaysCount = state.zeroSpendDaysCount,
                    masked = masked
                )
            }
        }

        // 周内消费节律分析（周一~周日分布 + 工作日 vs 周末）
        if (!showIncome) {
            item {
                WeekdayRhythmCard(
                    weekdayTotals = state.weekdayTotals,
                    masked = masked
                )
            }
        }

        // Top 5 消费排行（点击任意一项可直接下钻看账单溯源证据链）
        if (!showIncome && state.topExpenses.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${state.periodMode.label} Top 5 大额支出",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    GroupedSurfaceCard {
                        state.topExpenses.forEachIndexed { idx, item ->
                            if (idx > 0) InsetDivider(startIndent = 16.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .applePressable(enableHaptic = true) {
                                        onClickTransaction(item.transaction.id)
                                    }
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (idx == 0) colors.accentSoft else colors.surfaceSub),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "${idx + 1}",
                                            style = TraceTypography.monoCaption,
                                            color = if (idx == 0) colors.accentTeal else colors.inkSecondary
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.transaction.merchant,
                                            style = TraceTypography.bodyPrimary,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${item.categoryName} · ${item.accountName}",
                                            style = TraceTypography.metaCaption,
                                            color = colors.inkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (masked) "-****" else "-¥${MoneyFormatter.formatUnsigned(item.transaction.amountCents)}",
                                        style = TraceTypography.listAmount,
                                        color = colors.inkPrimary
                                    )
                                    Icon(
                                        imageVector = TraceIcons.ChevronRight,
                                        contentDescription = null,
                                        tint = colors.inkMuted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!showIncome) item {
            val pattern = state.spendingPattern
            GroupedSurfaceCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("单笔消费分布", style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                        Text(if (pattern?.bands?.size == 1) "金额集中" else "本地聚类", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    }
                    if (pattern == null) {
                        Text("本期至少有 9 笔支出且金额有变化时显示分布", style = TraceTypography.metaCaption, color = colors.inkMuted)
                    } else {
                        val total = pattern.bands.sumOf { it.count }
                        pattern.bands.forEach { band ->
                            val amount = if (masked) "****" else MoneyFormatter.formatUnsigned(band.medianCents)
                            val countShare = ((band.count * 100L + total / 2) / total).takeIf { it > 0 }?.toString() ?: "<1"
                            val spendShare = band.spendingPercent.takeIf { it > 0 }?.toString() ?: "<1"
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("中位数 ¥$amount", modifier = Modifier.weight(1f),
                                        style = TraceTypography.metaCaption, color = colors.inkPrimary)
                                    Text("${band.count} 笔 · $countShare%", style = TraceTypography.metaCaption,
                                        color = colors.inkSecondary)
                                }
                                Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).background(colors.hairline)) {
                                    Box(Modifier.fillMaxWidth(band.count.toFloat() / total).height(7.dp)
                                        .clip(RoundedCornerShape(4.dp)).background(colors.accentTeal))
                                }
                                if (!masked) {
                                    val low = MoneyFormatter.formatUnsigned(band.minCents)
                                    val range = if (band.minCents == band.maxCents) "¥$low" else
                                        "¥$low – ¥" + MoneyFormatter.formatUnsigned(band.maxCents)
                                    Text("$range · 占支出 $spendShare%", style = TraceTypography.metaCaption,
                                        color = colors.inkSecondary)
                                }
                            }
                        }
                        if (!masked) state.unusualExpenses.forEach { row ->
                            val tx = row.transaction
                            Row(Modifier.fillMaxWidth().height(44.dp).applePressable(enableHaptic = true) {
                                onClickTransaction(tx.id)
                            }, verticalAlignment = Alignment.CenterVertically) {
                                Text(tx.merchant.ifBlank { row.categoryName }, modifier = Modifier.weight(1f),
                                    style = TraceTypography.bodyPrimary, color = colors.inkPrimary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text("¥" + MoneyFormatter.formatUnsigned(tx.amountCents) + "  ›",
                                    style = TraceTypography.monoCaption, color = colors.inkPrimary)
                            }
                        }
                        Text("横条按笔数统计 · 本期 ${total} 笔中，${pattern.unusualCount} 笔高于常规范围",
                            style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    }
                }
            }
        }
    }
}
