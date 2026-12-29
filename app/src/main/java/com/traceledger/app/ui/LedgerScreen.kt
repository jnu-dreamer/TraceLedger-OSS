package com.traceledger.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.FixedPeriodNavigator
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LinearAttributeChip
import com.traceledger.app.core.designsystem.LinearMetricCell
import com.traceledger.app.core.designsystem.LinearMetricStrip
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.MotionBlurRollingCounter
import com.traceledger.app.core.designsystem.RollingDrumAmount
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceMotion
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.core.designsystem.verticalFadingEdges
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionItem
import com.traceledger.app.domain.model.TransactionType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.lazy.items
import kotlin.math.roundToInt

private val FullTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val TimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val DateHeaderFormatter = DateTimeFormatter.ofPattern("M月d日")

/**
 * L1 账单首页（Apple Wallet × 极客石墨 Mono Obsidian）：
 * - 固定坐标对称翻页条 + 周/月/年三周期；
 * - 唯一 P1 净支出主卡（含环比变化、收入/结余/日均可用三栏、点击可改月度预算）；
 * - 快速类型筛选（全部/支出/收入/退款）与全局搜索入口；
 * - 条件权限提示条 + 按日分组溯源流水。
 */
@Composable
fun LedgerScreen(
    state: LedgerUiState,
    onSelectPeriodMode: (BillPeriodMode) -> Unit,
    onPrevPeriod: () -> Unit,
    onNextPeriod: () -> Unit,
    onJumpToday: () -> Unit,
    onJumpToMonth: (YearMonth) -> Unit,
    onTogglePrivacyMask: () -> Unit,
    onUpdateMonthlyBudget: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenCaptureCenter: () -> Unit,
    onOpenQuickEntry: () -> Unit,
    onClickTransaction: (Long) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    order: SearchSortOrder = SearchSortOrder.NEWEST,
    onOrderChange: (SearchSortOrder) -> Unit = {},
    filterIndex: Int = 0,
    onFilterIndexChange: (Int) -> Unit = {},
    platformFilterIndex: Int = 0,
    onPlatformFilterIndexChange: (Int) -> Unit = {},
    expandedYearMonths: Set<YearMonth> = emptySet(),
    onExpandedYearMonthsChange: (Set<YearMonth>) -> Unit = {},
    onPostRecurringBill: (Long) -> Unit = {},
    onOpenFinanceRules: () -> Unit = {}
) {
    val colors = LocalTraceColors.current
    val masked = state.privacyMaskEnabled
    var showBudgetDialog by remember { mutableStateOf(false) }
    val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }

    val filteredGroups = remember(state.dailyGroups, filterIndex, platformFilterIndex, accountsById) {
        if (filterIndex == 0 && platformFilterIndex == 0) {
            state.dailyGroups
        } else {
            state.dailyGroups.mapNotNull { group ->
                val matched = group.items.filter { item ->
                    matchesLedgerFilters(item, accountsById, filterIndex, platformFilterIndex)
                }
                if (matched.isEmpty()) null else {
                    group.copy(
                        expenseCents = matched.filter { it.transaction.type == TransactionType.EXPENSE }.sumOf { it.transaction.amountCents },
                        incomeCents = matched.filter { it.transaction.type == TransactionType.INCOME }.sumOf { it.transaction.amountCents },
                        items = matched
                    )
                }
            }
        }
    }

    val filteredMonthlyGroups = remember(state.monthlyGroups, filterIndex, platformFilterIndex, accountsById) {
        if (filterIndex == 0 && platformFilterIndex == 0) {
            state.monthlyGroups
        } else {
            state.monthlyGroups.mapNotNull { mg ->
                val matchedDays = mg.dailyGroups.mapNotNull { d ->
                    val matched = d.items.filter { item ->
                        matchesLedgerFilters(item, accountsById, filterIndex, platformFilterIndex)
                    }
                    if (matched.isEmpty()) null else d.copy(items = matched)
                }
                if (matchedDays.isEmpty()) null else {
                    val flat = matchedDays.flatMap { it.items }
                    mg.copy(
                        expenseCents = flat.filter { it.transaction.type == TransactionType.EXPENSE }.sumOf { it.transaction.amountCents },
                        incomeCents = flat.filter { it.transaction.type == TransactionType.INCOME }.sumOf { it.transaction.amountCents },
                        refundCents = flat.filter { it.transaction.type == TransactionType.REFUND }.sumOf { it.transaction.amountCents },
                        transactionCount = flat.size,
                        dailyGroups = matchedDays
                    )
                }
            }
        }
    }

    val ordered = remember(filteredGroups, order) {
        if (order == SearchSortOrder.NEWEST) emptyList() else {
            val byTransaction = order.comparator()
            filteredGroups.flatMap { it.items }.sortedWith { a, b ->
                byTransaction.compare(a.transaction, b.transaction)
            }
        }
    }

    val platformMatchedItems = remember(filteredGroups, platformFilterIndex) {
        if (platformFilterIndex == 0) emptyList() else filteredGroups.flatMap { it.items }
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .verticalFadingEdges(topEdgeHeight = 0.dp, bottomEdgeHeight = 24.dp),
        contentPadding = PaddingValues(
            start = TraceSpacing.PageHorizontal,
            end = TraceSpacing.PageHorizontal,
            top = 12.dp,
            bottom = 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 顶栏：固定标题 + 搜索/隐藏/记一笔 + 周期切换 + 固定坐标翻页条
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MainHeader("账单", context = {
                    LinearAttributeChip(label = "自动记账", onClick = onOpenCaptureCenter)
                }) {
                    LinearAttributeChip(
                        label = if (masked) "显示" else "隐藏",
                        highlighted = masked,
                        onClick = onTogglePrivacyMask
                    )
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true, onClick = onOpenSearch),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = TraceIcons.Search,
                            contentDescription = "搜索账单",
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enableHaptic = true, onClick = onOpenQuickEntry),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = TraceIcons.Plus,
                            contentDescription = "记一笔",
                            tint = colors.primaryCtaText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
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

        // P1 周期总览主卡（唯一视觉焦点：3D 滚筒净支出大字 + 环比 + 3 项辅助指标 + 可编辑预算轨）
        item {
            val usedPercent = (state.summary.budgetUsedRatio * 100).toInt()
            val remainPercent = (100 - usedPercent).coerceAtLeast(0)
            val periodPrefix = when (state.periodMode) {
                BillPeriodMode.WEEK -> "本周净支出"
                BillPeriodMode.MONTH -> "本月净支出"
                BillPeriodMode.YEAR -> "本年净支出"
            }

            val prevExp = state.prevPeriodExpenseCents
            val curExp = state.summary.netExpenseCents
            val momBadge = when {
                prevExp <= 0L -> null
                else -> {
                    val diff = (((curExp - prevExp) * 100.0) / prevExp.toDouble()).roundToInt()
                    val sign = if (diff > 0) "+" else ""
                    "较上期 $sign$diff%" to (diff > 0)
                }
            }

            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = "$periodPrefix · ${state.periodTransactionCount} 笔", style = TraceTypography.metaCaption, color = colors.inkMuted)
                        momBadge?.let { (label, isUp) ->
                            // Linear 视觉纪律：清爽环比微字，不使用厚重绿色大块徽章
                            Text(
                                text = (if (isUp) "↑ " else "↓ ") + label,
                                style = TraceTypography.monoCaption,
                                color = if (isUp) colors.warningRed else colors.incomeGreen,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    // 动效 #1：3D 滚筒净支出数字跳动
                    RollingDrumAmount(
                        amountCents = state.summary.netExpenseCents,
                        masked = masked
                    )

                    // 可点击修改的预算进度条
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .applePressable(enableHaptic = true) { showBudgetDialog = true }
                            .padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(colors.surfaceSub)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(state.summary.budgetUsedRatio.coerceIn(0f, 1f))
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(if (state.summary.budgetUsedRatio > 1f) colors.warningRed else colors.primaryCtaBg)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val budgetText = if (masked) "****" else MoneyFormatter.formatUnsigned(state.summary.budgetLimitCents)
                            Text(
                                text = "预算 ¥$budgetText",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            )
                            Text(
                                text = if (state.summary.budgetUsedRatio > 1f) "超支 ${usedPercent - 100}%" else "剩余 $remainPercent%",
                                style = TraceTypography.monoCaption,
                                color = if (state.summary.budgetUsedRatio > 1f) colors.warningRed else colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    InsetDivider(startIndent = 0.dp, endIndent = 0.dp)

                    // Linear 精密 1px 竖线三栏指标（零卡片套卡片）
                    val incText = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(state.summary.incomeCents)}"
                    val balText = if (masked) "¥****" else MoneyFormatter.formatSigned(state.summary.balanceCents, showPlusForPositive = false)
                    val safeText = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(state.summary.dailySafeToSpendCents)}"
                    LinearMetricStrip(
                        cells = listOf(
                            LinearMetricCell("收入", incText, colors.incomeGreen),
                            LinearMetricCell(
                                "结余",
                                balText,
                                if (state.summary.balanceCents < 0L && !masked) colors.warningRed else colors.inkPrimary
                            ),
                            LinearMetricCell("日均可用", safeText, colors.inkPrimary)
                        )
                    )
                }
            }
        }

        // 条件周期订阅到期提醒（仅当有本月到期待入账账单时出现）
        if (state.dueRecurringBills.isNotEmpty()) {
            val due = state.dueRecurringBills.first()
            item {
                GroupedSurfaceCard(radius = 14.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(colors.warnAmber)
                            )
                            Text(
                                text = "${due.name} · ¥${MoneyFormatter.formatUnsigned(due.amountCents)}",
                                style = TraceTypography.bodyPrimary,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        LinearAttributeChip(
                            label = "入账",
                            highlighted = true,
                            onClick = { onPostRecurringBill(due.id) }
                        )
                    }
                }
            }
        }

        // 条件分类预算预警/超支摘要条
        val alertBudgets = state.categoryBudgetProgress.filter { it.isOverBudget || it.isWarning }
        if (alertBudgets.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    alertBudgets.take(3).forEach { prog ->
                        val pct = (prog.ratio * 100).toInt()
                        LinearAttributeChip(
                            label = "${prog.categoryName} $pct%",
                            dotColor = if (prog.isOverBudget) colors.warningRed else colors.warnAmber,
                            highlighted = true,
                            onClick = onOpenFinanceRules
                        )
                    }
                }
            }
        }

        // 快速类型与平台过滤条（零横向滚动条）
        if (state.dailyGroups.isNotEmpty()) {
            item(key = "ledger_filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val platforms = listOf("全渠道", "微信", "支付宝", "银行卡")
                    var showChannels by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AppleSegmentedControl(
                            options = listOf("全部", "支出", "收入", "退款", "转账"),
                            selectedIndex = filterIndex, onSelect = onFilterIndexChange,
                            height = 32.dp, modifier = Modifier.weight(1f)
                        )
                        Box {
                            LinearAttributeChip(
                                label = platforms[platformFilterIndex] + " ▾",
                                highlighted = platformFilterIndex != 0,
                                onClick = { showChannels = true }
                            )
                            androidx.compose.material3.DropdownMenu(
                                expanded = showChannels, onDismissRequest = { showChannels = false },
                                containerColor = colors.surface
                            ) {
                                platforms.forEachIndexed { i, name ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(name, style = TraceTypography.bodyPrimary,
                                            color = if (platformFilterIndex == i) colors.accentTeal else colors.inkPrimary) },
                                        onClick = { showChannels = false; onPlatformFilterIndexChange(i) }
                                    )
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AppleSegmentedControl(
                            options = SearchSortOrder.entries.map { it.label },
                            selectedIndex = order.ordinal, onSelect = { onOrderChange(SearchSortOrder.entries[it]) },
                            height = 34.dp, modifier = Modifier.weight(1f)
                        )
                    }
                    if (platformFilterIndex != 0) {
                        val pExpense = platformMatchedItems
                            .filter { it.transaction.type == TransactionType.EXPENSE }
                            .sumOf { it.transaction.amountCents }
                        val pRefund = platformMatchedItems
                            .filter { it.transaction.type == TransactionType.REFUND }
                            .sumOf { it.transaction.amountCents }
                        val pIncome = platformMatchedItems
                            .filter { it.transaction.type == TransactionType.INCOME }
                            .sumOf { it.transaction.amountCents }
                        val pNet = (pExpense - pRefund).coerceAtLeast(0L)
                        GroupedSurfaceCard(radius = 12.dp) {
                            LinearMetricStrip(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                cells = listOf(
                                    LinearMetricCell(
                                        label = "${platforms[platformFilterIndex]}支出",
                                        value = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(pNet)}",
                                        valueColor = colors.inkPrimary
                                    ),
                                    LinearMetricCell(
                                        label = "${platforms[platformFilterIndex]}收入",
                                        value = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(pIncome)}",
                                        valueColor = colors.incomeGreen
                                    ),
                                    LinearMetricCell(
                                        label = "笔数",
                                        value = "${platformMatchedItems.size} 笔",
                                        valueColor = colors.inkSecondary
                                    )
                                )
                            )
                        }
                    }
                }
            }
        }

        if (ordered.isNotEmpty()) {
            items(ordered, key = { "ranked_" + it.transaction.id }) { row ->
                GroupedSurfaceCard {
                    TransactionListRow(item = row, masked = masked, showDate = true,
                        onClick = { onClickTransaction(row.transaction.id) })
                }
            }
        } else if (state.periodMode == BillPeriodMode.YEAR && filteredMonthlyGroups.isNotEmpty()) {
            // 年账单专属「按月折叠聚合视图」：彻底告别全年数百天无限下拉
            val maxMonthExpense = filteredMonthlyGroups.maxOfOrNull { it.netExpenseCents.coerceAtLeast(it.incomeCents) }?.coerceAtLeast(1L) ?: 1L
            val allExpanded = expandedYearMonths.size == filteredMonthlyGroups.size

            item(key = "year_month_toolbar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${state.anchorDate.year}年按月聚合 · ${filteredMonthlyGroups.size} 个活跃月",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    Text(
                        text = if (allExpanded) "全部收起" else "全部展开",
                        style = TraceTypography.sectionLabel,
                        color = colors.accentTeal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .applePressable(enableHaptic = true) {
                                onExpandedYearMonthsChange(
                                    if (allExpanded) emptySet() else filteredMonthlyGroups.map { it.yearMonth }.toSet()
                                )
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }

            filteredMonthlyGroups.forEach { mg ->
                val isExpanded = mg.yearMonth in expandedYearMonths
                item(key = "year_month_${mg.yearMonth}_${filterIndex}_$platformFilterIndex") {
                    YearlyMonthAccordionCard(
                        monthGroup = mg,
                        maxReferenceCents = maxMonthExpense,
                        masked = masked,
                        expanded = isExpanded,
                        onToggleExpand = {
                            onExpandedYearMonthsChange(
                                if (isExpanded) expandedYearMonths - mg.yearMonth else expandedYearMonths + mg.yearMonth
                            )
                        },
                        onEnterMonth = { onJumpToMonth(mg.yearMonth) },
                        onClickTransaction = onClickTransaction
                    )
                }
            }
        } else if (filteredGroups.isEmpty()) {
            item {
                GroupedSurfaceCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = if (state.dailyGroups.isEmpty()) "暂无流水记录" else "该筛选下暂无流水",
                            style = TraceTypography.bodyPrimary,
                            color = colors.inkPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (filterIndex != 0 || platformFilterIndex != 0) {
                                Box(
                                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                        .background(colors.surfaceSub)
                                        .applePressable(enableHaptic = true) {
                                            onFilterIndexChange(0)
                                            onPlatformFilterIndexChange(0)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                ) {
                                    Text("清除筛选", style = TraceTypography.sectionLabel, color = colors.inkPrimary)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.primaryCtaBg)
                                    .applePressable(enableHaptic = true, onClick = onOpenQuickEntry)
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Text(text = "手动记一笔", style = TraceTypography.sectionLabel, color = colors.primaryCtaText)
                            }
                        }
                    }
                }
            }
        } else {
            filteredGroups.forEach { group ->
                item(key = "${state.periodMode}_${filterIndex}_${platformFilterIndex}_${group.date}") {
                    // Linear 灵魂：「结构靠感觉，不靠线」—— 日常流水分组直接落于暖黑画布，去除厚卡片包壳
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DailySectionHeader(group = group, masked = masked)
                        Column(modifier = Modifier.fillMaxWidth()) {
                            group.items.forEachIndexed { idx, item ->
                                if (idx > 0) InsetDivider(startIndent = 44.dp, endIndent = 2.dp)
                                TransactionListRow(
                                    item = item,
                                    masked = masked,
                                    onClick = { onClickTransaction(item.transaction.id) },
                                    horizontalPadding = 2.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBudgetDialog) {
        val initialBudgetYuan = remember(state.summary.budgetLimitCents, state.periodMode) {
            val baseMonthly = when (state.periodMode) {
                BillPeriodMode.WEEK -> state.summary.budgetLimitCents * 4L
                BillPeriodMode.MONTH -> state.summary.budgetLimitCents
                BillPeriodMode.YEAR -> state.summary.budgetLimitCents / 12L
            }
            (baseMonthly / 100L).coerceAtLeast(200L)
        }
        var budgetYuan by remember { mutableStateOf(initialBudgetYuan) }
        var inputText by remember { mutableStateOf(initialBudgetYuan.toString()) }

        AlertDialog(
            onDismissRequest = { showBudgetDialog = false },
            containerColor = colors.surface,
            title = {
                Text(text = "调整月度预算上限", style = TraceTypography.titleLarge, color = colors.inkPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "周预算按 1/4 自动折算，年预算按 12 倍折算。",
                        style = TraceTypography.metaCaption,
                        color = colors.inkSecondary
                    )
                    // 动效 #2：丝滑动态模糊滚动计数器（点按 ± / 长按连发 / 上下拖拨数）
                    MotionBlurRollingCounter(
                        valueYuan = budgetYuan,
                        stepYuan = 100L,
                        onValueChange = { next ->
                            budgetYuan = next
                            inputText = next.toString()
                        }
                    )
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { s ->
                            val clean = s.filter { it.isDigit() }
                            inputText = clean
                            clean.toLongOrNull()?.takeIf { it > 0L }?.let { budgetYuan = it }
                        },
                        label = { Text("或直接输入精确金额（元）", style = TraceTypography.metaCaption) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentTeal,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Text(
                    text = "保存",
                    style = TraceTypography.sectionLabel,
                    color = colors.accentTeal,
                    modifier = Modifier
                        .applePressable(enableHaptic = true) {
                            val cents = budgetYuan * 100L
                            if (cents > 0L) {
                                onUpdateMonthlyBudget(cents)
                                showBudgetDialog = false
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            },
            dismissButton = {
                Text(
                    text = "取消",
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary,
                    modifier = Modifier
                        .applePressable { showBudgetDialog = false }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        )
    }
}

@Composable
private fun DailySectionHeader(group: DailyGroup, masked: Boolean) {
    val colors = LocalTraceColors.current
    val today = LocalDate.now()
    val weekdayCn = when (group.date.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
    val dateTitle = when (group.date) {
        today -> "今天 · ${group.date.format(DateHeaderFormatter)} · $weekdayCn"
        today.minusDays(1) -> "昨天 · ${group.date.format(DateHeaderFormatter)} · $weekdayCn"
        else -> "${group.date.format(DateHeaderFormatter)} · $weekdayCn"
    }
    val summaryParts = if (masked) {
        "金额已隐藏"
    } else {
        buildList {
            if (group.incomeCents > 0L) add("收 ${MoneyFormatter.formatUnsigned(group.incomeCents)}")
            if (group.expenseCents > 0L) add("支 ${MoneyFormatter.formatUnsigned(group.expenseCents)}")
        }.joinToString(" · ")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (group.incomeCents > 0L && group.expenseCents == 0L) colors.incomeGreen else colors.accentTeal)
            )
            Text(
                text = dateTitle,
                style = TraceTypography.sectionLabel,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${group.items.size}",
                style = TraceTypography.metaCaption,
                color = colors.inkMuted,
                maxLines = 1,
                softWrap = false
            )
        }
        Text(
            text = summaryParts,
            style = TraceTypography.monoCaption,
            color = colors.inkMuted,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * 年账单按月折叠聚合卡片：
 * - 默认呈现整洁的一行月度摘要（月份、笔数、占峰值横向轨、净支出/收入）避免无限滑动；
 * - 点击平滑展开该月预览明细（最多展示前 10 笔），并提供「进入该月月账单」直达入口。
 */
@Composable
private fun YearlyMonthAccordionCard(
    monthGroup: MonthlyGroup,
    maxReferenceCents: Long,
    masked: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onEnterMonth: () -> Unit,
    onClickTransaction: (Long) -> Unit
) {
    val colors = LocalTraceColors.current
    val primaryVal = monthGroup.netExpenseCents.coerceAtLeast(monthGroup.incomeCents)
    val barRatio = (primaryVal.toFloat() / maxReferenceCents.coerceAtLeast(1L).toFloat()).coerceIn(0.04f, 1f)
    val flatItems = remember(monthGroup) { monthGroup.dailyGroups.flatMap { it.items } }

    GroupedSurfaceCard(radius = TraceSpacing.CardRadius) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .applePressable(enableHaptic = true, onClick = onToggleExpand)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (expanded) colors.accentSoft else colors.surfaceSub)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${monthGroup.yearMonth.monthValue}月",
                            style = TraceTypography.bodyPrimary,
                            color = if (expanded) colors.accentTeal else colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${monthGroup.transactionCount} 笔交易",
                            style = TraceTypography.bodyPrimary,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                        val incText = if (masked) "****" else MoneyFormatter.formatUnsigned(monthGroup.incomeCents)
                        Text(
                            text = if (monthGroup.incomeCents > 0L) "收入 ¥$incText" else "本月无收入记录",
                            style = TraceTypography.metaCaption,
                            color = if (monthGroup.incomeCents > 0L) colors.incomeGreen else colors.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (masked) "-****" else "-¥${MoneyFormatter.formatUnsigned(monthGroup.netExpenseCents)}",
                            style = TraceTypography.listAmount,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                        val netBalance = monthGroup.incomeCents - monthGroup.netExpenseCents
                        Text(
                            text = if (masked) "结余 ****" else "结余 ${MoneyFormatter.formatSigned(netBalance, showPlusForPositive = false)}",
                            style = TraceTypography.monoCaption,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Icon(
                        imageVector = TraceIcons.ChevronRight,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = colors.inkMuted,
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer { rotationZ = if (expanded) 90f else 0f }
                    )
                }
            }

            // 全年支出占比对比细轨
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceSub)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(barRatio)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (expanded) colors.accentTeal else colors.inkPrimary.copy(alpha = 0.72f))
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(TraceMotion.appleTween(220)) + fadeIn(TraceMotion.appleTween(180)),
            exit = shrinkVertically(TraceMotion.appleTween(180)) + fadeOut(TraceMotion.appleTween(140))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                InsetDivider(startIndent = 16.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (flatItems.size > 10) "仅预览最新 10 笔（共 ${flatItems.size} 笔）" else "本月全部 ${flatItems.size} 笔明细",
                        style = TraceTypography.metaCaption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    Text(
                        text = "进入${monthGroup.yearMonth.monthValue}月账单",
                        style = TraceTypography.sectionLabel,
                        color = colors.accentTeal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.accentSoft)
                            .applePressable(enableHaptic = true, onClick = onEnterMonth)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                flatItems.take(10).forEachIndexed { idx, item ->
                    if (idx > 0) InsetDivider()
                    TransactionListRow(
                        item = item,
                        masked = masked,
                        onClick = { onClickTransaction(item.transaction.id) }
                    )
                }

                if (flatItems.size > 10) {
                    InsetDivider(startIndent = 16.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .applePressable(enableHaptic = true, onClick = onEnterMonth)
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "查看 ${monthGroup.yearMonth.monthValue} 月剩余 ${flatItems.size - 10} 笔记录 →",
                            style = TraceTypography.sectionLabel,
                            color = colors.accentTeal,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransactionListRow(
    item: TransactionItem,
    masked: Boolean,
    onClick: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
    showDate: Boolean = false
) {
    val colors = LocalTraceColors.current
    val tx = item.transaction
    val timeStr = Instant.ofEpochMilli(tx.occurredAt)
        .atZone(ZoneId.systemDefault())
        .format(if (showDate) FullTimeFormatter else TimeFormatter)
    val isMerged = item.traceCount > 1

    val firstTag = tx.tagsCsv.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() }
    val meta = buildList {
        add(timeStr)
        add(item.accountName)
        if (firstTag != null) add("#$firstTag")
        else if (tx.type == TransactionType.REFUND) add("退款")
        if (tx.amountCents == 0L && tx.note.isNotBlank()) add(tx.note.take(14))
    }.take(3).joinToString(" · ")

    val amountText = MoneyFormatter.flow(tx.amountCents, tx.type, masked = masked)
    val amountColor = when (tx.type) {
        TransactionType.EXPENSE -> colors.inkPrimary
        TransactionType.INCOME, TransactionType.REFUND -> colors.incomeGreen
        TransactionType.TRANSFER -> colors.inkSecondary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(TraceSpacing.RowHeight)
            .applePressable(onClick = onClick)
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(TraceSpacing.IconContainerSize)
                .clip(RoundedCornerShape(TraceSpacing.IconContainerRadius))
                .background(if (tx.type == TransactionType.REFUND) colors.accentSoft else colors.surfaceSub),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = TraceIcons.forCategoryKey(item.categoryIconKey),
                contentDescription = item.categoryName,
                tint = if (tx.type == TransactionType.REFUND) colors.accentTeal else colors.inkPrimary,
                modifier = Modifier.size(16.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = tx.merchant,
                style = TraceTypography.bodyPrimary,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isMerged) {
                    Icon(
                        imageVector = TraceIcons.Merge,
                        contentDescription = "已合并",
                        tint = colors.accentTeal,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Text(
                    text = meta,
                    style = TraceTypography.metaCaption,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Lunar Ledger 风格专属极细等宽点线引导
        if (colors.showDottedLeader) {
            Text(
                text = "······",
                style = TraceTypography.monoCaption,
                color = colors.inkMuted.copy(alpha = 0.55f),
                maxLines = 1,
                modifier = Modifier.padding(end = 6.dp)
            )
        }

        Text(
            text = amountText,
            style = TraceTypography.listAmount,
            color = amountColor,
            maxLines = 1,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = TraceSpacing.AmountMinWidth)
        )
    }
}

private fun matchesLedgerFilters(
    item: TransactionItem,
    accountsById: Map<Long, Account>,
    typeFilterIndex: Int,
    platformFilterIndex: Int
): Boolean {
    if (typeFilterIndex != 0) {
        val targetType = when (typeFilterIndex) {
            1 -> TransactionType.EXPENSE
            2 -> TransactionType.INCOME
            4 -> TransactionType.TRANSFER
            else -> TransactionType.REFUND
        }
        if (item.transaction.type != targetType) return false
    }
    if (platformFilterIndex == 0) return true

    val tx = item.transaction
    val acc = accountsById[tx.accountId]
    val accName = item.accountName
    return when (platformFilterIndex) {
        1 -> acc?.type == AccountType.WECHAT ||
            tx.dedupFingerprint.startsWith("wx:") ||
            "微信" in accName
        2 -> acc?.type == AccountType.ALIPAY ||
            tx.dedupFingerprint.startsWith("ali:") ||
            "支付宝" in accName || "余额宝" in accName || "花呗" in accName
        3 -> acc?.type == AccountType.DEBIT_CARD ||
            acc?.type == AccountType.CREDIT_CARD ||
            tx.sourceChannel == CaptureChannel.SMS ||
            tx.dedupFingerprint.startsWith("sms:") ||
            "银行" in accName
        else -> true
    }
}
