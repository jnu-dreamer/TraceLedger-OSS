package com.traceledger.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceMotion
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.model.TransactionItem
import com.traceledger.app.domain.model.TransactionType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class SearchDatePreset(val label: String) {
    ALL("全部时间"),
    LAST_7_DAYS("近 7 天"),
    THIS_MONTH("本月"),
    LAST_MONTH("上月"),
    THIS_YEAR("今年"),
    CUSTOM("自定义日期")
}

private val SearchDateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val SearchGroupDateFmt = DateTimeFormatter.ofPattern("yyyy年M月d日")

/** 仅随当前搜索路由存活。查看详情后返回时保留筛选和滚动位置，退出检索即释放。 */
internal class SearchSession {
    val list = androidx.compose.foundation.lazy.LazyListState()
    val query = mutableStateOf("")
    val datePreset = mutableStateOf(SearchDatePreset.ALL)
    val customStartDate = mutableStateOf<LocalDate?>(null)
    val customEndDate = mutableStateOf<LocalDate?>(null)
    val typeTabIndex = mutableIntStateOf(0)
    val selectedCategoryId = mutableStateOf<Long?>(null)
    val selectedTag = mutableStateOf<String?>(null)
    val minimum = mutableStateOf("")
    val maximum = mutableStateOf("")
    val statusIndex = mutableIntStateOf(0)
    val amountFilter = mutableStateOf(SearchAmountFilter.ALL)
    val sortOrder = mutableStateOf(SearchSortOrder.NEWEST)
    val showAdvancedFilters = mutableStateOf(false)
    val results = mutableStateOf<List<TransactionItem>>(emptyList())
}

/**
 * L2 全局多维账单检索页：
 * - 支持关键词实时搜索；
 * - 支持快捷时间窗（全部/近7天/本月/上月/今年）与原生单月日历弹窗「自定义起止日期区间」检索；
 * - 支持收支类型、分类、金额区间与排序维度组合筛选。
 */
@Composable
internal fun SearchTransactionsScreen(
    state: LedgerUiState,
    session: SearchSession,
    viewModel: LedgerViewModel,
    onClickTransaction: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val masked = state.privacyMaskEnabled
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }

    var query by session.query
    var datePreset by session.datePreset
    var customStartDate by session.customStartDate
    var customEndDate by session.customEndDate
    var showDateRangePicker by remember { mutableStateOf(false) }

    var typeTabIndex by session.typeTabIndex
    var selectedCategoryId by session.selectedCategoryId
    var selectedTag by session.selectedTag
    var minimum by session.minimum
    var maximum by session.maximum
    var statusIndex by session.statusIndex
    val rangeError = remember(minimum, maximum) { LedgerRange(minimum, maximum).error }
    var amountFilter by session.amountFilter
    var sortOrder by session.sortOrder
    var showAdvancedFilters by session.showAdvancedFilters
    var results by session.results

    val (resolvedStart, resolvedEnd) = remember(datePreset, customStartDate, customEndDate, today) {
        when (datePreset) {
            SearchDatePreset.ALL -> null to null
            SearchDatePreset.LAST_7_DAYS -> today.minusDays(6) to today
            SearchDatePreset.THIS_MONTH -> {
                val ym = YearMonth.from(today)
                ym.atDay(1) to ym.atEndOfMonth()
            }
            SearchDatePreset.LAST_MONTH -> {
                val ym = YearMonth.from(today).minusMonths(1)
                ym.atDay(1) to ym.atEndOfMonth()
            }
            SearchDatePreset.THIS_YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
            SearchDatePreset.CUSTOM -> customStartDate to customEndDate
        }
    }

    val selectedType = when (typeTabIndex) {
        1 -> TransactionType.EXPENSE
        2 -> TransactionType.INCOME
        3 -> TransactionType.REFUND
        4 -> TransactionType.TRANSFER
        else -> null
    }

    val criteria = remember(query, selectedType, selectedCategoryId, selectedTag, resolvedStart, resolvedEnd, amountFilter, sortOrder, minimum, maximum, statusIndex) {
        SearchFilterCriteria(
            query = query,
            type = selectedType,
            categoryId = selectedCategoryId,
            tag = selectedTag,
            startDate = resolvedStart,
            endDate = resolvedEnd,
            amountFilter = amountFilter,
            sortOrder = sortOrder,
            minimum = minimum,
            maximum = maximum,
            confirmed = when (statusIndex) { 1 -> true; 2 -> false; else -> null }
        )
    }

    val hasAnyFilter = query.isNotBlank() ||
        datePreset != SearchDatePreset.ALL ||
        typeTabIndex != 0 ||
        selectedCategoryId != null ||
        selectedTag != null ||
        minimum.isNotBlank() || maximum.isNotBlank() || statusIndex != 0 ||
        amountFilter != SearchAmountFilter.ALL ||
        sortOrder != SearchSortOrder.NEWEST

    val advancedCount = listOfNotNull(
        selectedCategoryId,
        selectedTag,
        amountFilter.takeIf { it != SearchAmountFilter.ALL },
        statusIndex.takeIf { it != 0 },
        minimum.takeIf { minimum.isNotBlank() || maximum.isNotBlank() }
    ).size

    // 监听数据库周期计数与 undoBanner 变化，删除或撤销后自动重查最新列表
    LaunchedEffect(criteria, state.periodTransactionCount, state.undoBanner?.id) {
        results = viewModel.searchTransactions(criteria)
    }

    val confirmedRows = remember(results) {
        results.filter { it.transaction.status == com.traceledger.app.domain.model.RecordStatus.CONFIRMED }
    }
    val sumExpense = remember(results) {
        confirmedRows.filter { it.transaction.type == TransactionType.EXPENSE }.sumOf { it.transaction.amountCents }
    }
    val sumIncome = remember(results) {
        confirmedRows.filter { it.transaction.type == TransactionType.INCOME }.sumOf { it.transaction.amountCents }
    }
    val sumRefund = remember(results) {
        confirmedRows.filter { it.transaction.type == TransactionType.REFUND }.sumOf { it.transaction.amountCents }
    }

    // 仅在「最新优先」排序时按日期分组；按金额排序时保留全局排序顺序
    val groupedByDate = remember(results, sortOrder) {
        if (sortOrder != SearchSortOrder.NEWEST) {
            emptyList()
        } else {
            results
                .groupBy { Instant.ofEpochMilli(it.transaction.occurredAt).atZone(zone).toLocalDate() }
                .entries
                .sortedByDescending { it.key }
                .map { (date, list) ->
                    DailyGroup(
                        date = date,
                        expenseCents = list.filter { it.transaction.status == com.traceledger.app.domain.model.RecordStatus.CONFIRMED && it.transaction.type == TransactionType.EXPENSE }.sumOf { it.transaction.amountCents },
                        incomeCents = list.filter { it.transaction.status == com.traceledger.app.domain.model.RecordStatus.CONFIRMED && it.transaction.type == TransactionType.INCOME }.sumOf { it.transaction.amountCents },
                        items = list
                    )
                }
        }
    }

    DetailPage("账单检索", onBack, modifier, state = session.list, actions = {
        if (hasAnyFilter) HeaderAction("重置") {
            query = ""
            datePreset = SearchDatePreset.ALL
            customStartDate = null
            customEndDate = null
            typeTabIndex = 0
            selectedCategoryId = null
            selectedTag = null
            amountFilter = SearchAmountFilter.ALL
            sortOrder = SearchSortOrder.NEWEST
            minimum = ""
            maximum = ""
            statusIndex = 0
        }
    }) {

        // 搜索输入 + 日期范围检索面板
        item {
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = {
                            Text(
                                text = "搜商户、备注、分类或日期",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = TraceIcons.Search,
                                contentDescription = null,
                                tint = colors.inkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                Icon(
                                    imageVector = TraceIcons.Close,
                                    contentDescription = "清空",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .applePressable { query = "" }
                                )
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentTeal,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 日期快捷检索（2 行 × 3 列规整网格，告别丑陋横向滚动条）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "日期范围",
                                style = TraceTypography.sectionLabel,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                            if (resolvedStart != null && resolvedEnd != null) {
                                Text(
                                    text = "${resolvedStart.format(SearchDateFmt)} 至 ${resolvedEnd.format(SearchDateFmt)}",
                                    style = TraceTypography.monoCaption,
                                    color = colors.accentTeal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                        }

                        SearchDatePreset.entries.chunked(3).forEach { rowPresets ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowPresets.forEach { preset ->
                                    val active = datePreset == preset
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(34.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (active) colors.primaryCtaBg else colors.surfaceSub)
                                            .applePressable(enableHaptic = true) {
                                                if (preset == SearchDatePreset.CUSTOM) {
                                                    showDateRangePicker = true
                                                } else {
                                                    datePreset = preset
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = preset.label,
                                            style = TraceTypography.sectionLabel,
                                            color = if (active) colors.primaryCtaText else colors.inkPrimary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 收支类型分段
                    AppleSegmentedControl(
                        options = listOf("全部", "支出", "收入", "退款", "转账"),
                        selectedIndex = typeTabIndex,
                        onSelect = { typeTabIndex = it },
                        height = 34.dp,
                        modifier = Modifier.fillMaxWidth()
                    )

                    AppleSegmentedControl(
                        options = SearchSortOrder.entries.map { it.label },
                        selectedIndex = sortOrder.ordinal,
                        onSelect = { sortOrder = SearchSortOrder.entries[it] },
                        height = 34.dp,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 常用标签快速过滤
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val tagOptions = listOf<String?>(null, "待报销", "请客", "旅行", "周期订阅")
                        tagOptions.forEach { tg ->
                            val active = selectedTag == tg
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accentSoft else colors.surfaceSub)
                                    .applePressable(enableHaptic = true) { selectedTag = tg },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (tg == null) "全部标签" else "#$tg",
                                    style = TraceTypography.metaCaption,
                                    color = if (active) colors.accentTeal else colors.inkPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                        }
                    }

                    // 更多筛选（分类 / 金额 / 状态）折叠开关
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.background)
                            .applePressable(enableHaptic = true) { showAdvancedFilters = !showAdvancedFilters }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (advancedCount > 0) "分类 / 金额 / 状态（已选 $advancedCount 项）" else "分类 / 金额 / 状态筛选",
                            style = TraceTypography.sectionLabel,
                            color = if (advancedCount > 0) colors.accentTeal else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        Text(
                            text = if (showAdvancedFilters) "收起" else "展开",
                            style = TraceTypography.metaCaption,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    AnimatedVisibility(
                        visible = showAdvancedFilters,
                        enter = expandVertically(TraceMotion.appleTween(200)) + fadeIn(TraceMotion.appleTween(160)),
                        exit = shrinkVertically(TraceMotion.appleTween(160)) + fadeOut(TraceMotion.appleTween(120))
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            // 分类 4 列网格
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(text = "按分类", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                val catOptions = listOf<Pair<Long?, String>>(null to "全部") +
                                    state.categories.map { it.id to it.name }
                                catOptions.chunked(4).forEach { row ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        row.forEach { (cid, cname) ->
                                            val active = selectedCategoryId == cid
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(32.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (active) colors.accentSoft else colors.surfaceSub)
                                                    .border(
                                                        width = TraceSpacing.HairlineWidth,
                                                        color = if (active) colors.accentTeal else colors.hairline,
                                                        shape = RoundedCornerShape(8.dp)
                                                    )
                                                    .applePressable(enableHaptic = true) { selectedCategoryId = cid },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = cname,
                                                    style = TraceTypography.metaCaption,
                                                    color = if (active) colors.accentTeal else colors.inkPrimary,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                        repeat(4 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                                    }
                                }
                            }

                            // 金额区间
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(text = "按金额", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SearchAmountFilter.entries.forEach { f ->
                                        val active = minimum.isBlank() && maximum.isBlank() && amountFilter == f
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(32.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (active) colors.accentSoft else colors.surfaceSub)
                                                .applePressable(enableHaptic = true) { amountFilter = f; minimum = ""; maximum = "" },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = f.label,
                                                style = TraceTypography.metaCaption,
                                                color = if (active) colors.accentTeal else colors.inkPrimary,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                for (lower in listOf(true, false)) {
                                    OutlinedTextField(
                                        value = if (lower) minimum else maximum,
                                        onValueChange = { value ->
                                            amountFilter = SearchAmountFilter.ALL
                                            if (lower) minimum = value else maximum = value
                                        },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                        label = { Text(if (lower) "最低金额（元）" else "最高金额（元）") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        isError = rangeError != null,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                }
                            }
                            if (rangeError != null) Text(rangeError, style = TraceTypography.metaCaption, color = colors.inkSecondary)
                            AppleSegmentedControl(
                                options = listOf("不限状态", "已确认", "待确认"),
                                selectedIndex = statusIndex,
                                onSelect = { statusIndex = it },
                                height = 34.dp,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        // 无筛选条件时的快捷场景检索建议
        if (!hasAnyFilter) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "常用检索场景",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickSearchChip("本月消费", Modifier.weight(1f)) {
                            datePreset = SearchDatePreset.THIS_MONTH
                            typeTabIndex = 1
                        }
                        QuickSearchChip("0元抵扣", Modifier.weight(1f)) {
                            amountFilter = SearchAmountFilter.ZERO_DEDUCT
                        }
                        QuickSearchChip("大额 ≥¥50", Modifier.weight(1f)) {
                            amountFilter = SearchAmountFilter.OVER_50
                            sortOrder = SearchSortOrder.AMOUNT_DESC
                        }
                        QuickSearchChip("退款记录", Modifier.weight(1f)) {
                            typeTabIndex = 3
                        }
                    }
                }
            }
        }

        // 命中统计摘要卡
        item {
            GroupedSurfaceCard(radius = 16.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "命中 ${results.size} 笔记录" + if (confirmedRows.size != results.size) " · 仅汇总已确认" else "",
                            style = TraceTypography.bodyPrimary,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (sumRefund > 0L && !masked) {
                            Text(
                                text = "含退款冲抵 ¥${MoneyFormatter.formatUnsigned(sumRefund)}",
                                style = TraceTypography.metaCaption,
                                color = colors.inkSecondary
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (masked) "净支出 ****" else "净支出 ¥${MoneyFormatter.formatUnsigned((sumExpense - sumRefund).coerceAtLeast(0L))}",
                            style = TraceTypography.listAmount,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (sumIncome > 0L) {
                            Text(
                                text = if (masked) "收 ****" else "收 ¥${MoneyFormatter.formatUnsigned(sumIncome)}",
                                style = TraceTypography.monoCaption,
                                color = colors.incomeGreen,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // 搜索结果列表
        if (results.isEmpty()) {
            item {
                GroupedSurfaceCard {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = rangeError ?: "暂无匹配记录",
                            style = TraceTypography.bodyPrimary,
                            color = colors.inkSecondary
                        )
                    }
                }
            }
        } else if (sortOrder == SearchSortOrder.NEWEST) {
            groupedByDate.forEach { group ->
                item(key = "search_day_${group.date}") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchDateGroupHeader(group = group, masked = masked)
                        GroupedSurfaceCard {
                            group.items.forEachIndexed { idx, item ->
                                if (idx > 0) InsetDivider()
                                TransactionListRow(
                                    item = item,
                                    masked = masked,
                                    onClick = { onClickTransaction(item.transaction.id) }
                                )
                            }
                        }
                    }
                }
            }
        } else {
            items(results, key = { "matched_" + it.transaction.id }) { row ->
                GroupedSurfaceCard {
                    TransactionListRow(item = row, masked = masked, showDate = true,
                        onClick = { onClickTransaction(row.transaction.id) })
                }
            }
        }
    }

    // 原生轻量单月日历区间选择器（告别 M3 无限长滚表格）
    if (showDateRangePicker) {
        CleanDateRangeDialog(
            initialStart = customStartDate,
            initialEnd = customEndDate,
            today = today,
            onDismiss = { showDateRangePicker = false },
            onApply = { start, end ->
                if (start == null) {
                    customStartDate = null
                    customEndDate = null
                    datePreset = SearchDatePreset.ALL
                } else {
                    customStartDate = start
                    customEndDate = end ?: start
                    datePreset = SearchDatePreset.CUSTOM
                }
                showDateRangePicker = false
            }
        )
    }
}

/**
 * 融合 Linear 暖黑与 7 套主题的单月日历区间选择弹窗：
 * - 单月 `< YYYY年 M月 >` 翻页，零长列表滚动；
 * - 并排起止日期双栏回显 + 7 列规整日期格连续区间带；
 * - 底部提供「近30天 / 清空 / 应用区间」快捷控制。
 */
@Composable
private fun CleanDateRangeDialog(
    initialStart: LocalDate?,
    initialEnd: LocalDate?,
    today: LocalDate,
    onDismiss: () -> Unit,
    onApply: (LocalDate?, LocalDate?) -> Unit
) {
    val colors = LocalTraceColors.current
    var draftStart by remember { mutableStateOf(initialStart) }
    var draftEnd by remember { mutableStateOf(initialEnd ?: initialStart) }
    var displayMonth by remember {
        mutableStateOf(YearMonth.from(initialStart ?: today))
    }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 顶部单月翻页条
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true) {
                                displayMonth = displayMonth.minusMonths(1)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = TraceIcons.Back,
                            contentDescription = "上一月",
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = "${displayMonth.year}年 ${displayMonth.monthValue}月",
                        style = TraceTypography.titleMedium,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true) {
                                displayMonth = displayMonth.plusMonths(1)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = TraceIcons.ChevronRight,
                            contentDescription = "下一月",
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // 起止日期回显双栏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val startActive = draftStart != null && draftEnd == null
                    val endActive = draftStart != null && draftEnd != null
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (startActive) colors.accentSoft else colors.background)
                            .border(
                                width = TraceSpacing.HairlineWidth,
                                color = if (startActive) colors.accentTeal else colors.hairline,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(text = "开始日期", style = TraceTypography.metaCaption, color = colors.inkMuted)
                            Text(
                                text = draftStart?.format(SearchDateFmt) ?: "未选择",
                                style = TraceTypography.monoCaption,
                                color = if (draftStart != null) colors.inkPrimary else colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (endActive) colors.accentSoft else colors.background)
                            .border(
                                width = TraceSpacing.HairlineWidth,
                                color = if (endActive) colors.accentTeal else colors.hairline,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(text = "结束日期", style = TraceTypography.metaCaption, color = colors.inkMuted)
                            Text(
                                text = draftEnd?.format(SearchDateFmt) ?: "未选择",
                                style = TraceTypography.monoCaption,
                                color = if (draftEnd != null) colors.inkPrimary else colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // 星期表头
                val weekHeaders = listOf("一", "二", "三", "四", "五", "六", "日")
                Row(modifier = Modifier.fillMaxWidth()) {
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

                // 单月 7 列规整日期格
                val firstDayOffset = (displayMonth.atDay(1).dayOfWeek.value - 1).coerceIn(0, 6)
                val daysInMonth = displayMonth.lengthOfMonth()
                val slots: List<LocalDate?> = List(firstDayOffset) { null } +
                    (1..daysInMonth).map { displayMonth.atDay(it) }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    slots.chunked(7).forEach { week ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            week.forEach { date ->
                                if (date == null) {
                                    Spacer(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                    )
                                } else {
                                    val s = draftStart
                                    val e = draftEnd
                                    val isStart = s != null && date == s
                                    val isEnd = e != null && date == e
                                    val inRange = s != null && e != null && !date.isBefore(s) && !date.isAfter(e)
                                    val isToday = date == today

                                    val cellBg = when {
                                        isStart || isEnd -> colors.primaryCtaBg
                                        inRange -> colors.accentSoft
                                        else -> Color.Transparent
                                    }
                                    val cellTxtColor = when {
                                        isStart || isEnd -> colors.primaryCtaText
                                        inRange -> colors.inkPrimary
                                        isToday -> colors.accentTeal
                                        else -> colors.inkPrimary
                                    }
                                    val cellShape = when {
                                        isStart && isEnd -> RoundedCornerShape(9.dp)
                                        isStart -> RoundedCornerShape(topStart = 9.dp, bottomStart = 9.dp)
                                        isEnd -> RoundedCornerShape(topEnd = 9.dp, bottomEnd = 9.dp)
                                        inRange -> RoundedCornerShape(0.dp)
                                        else -> RoundedCornerShape(9.dp)
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .clip(cellShape)
                                            .background(cellBg)
                                            .then(
                                                if (isToday && !isStart && !isEnd) {
                                                    Modifier.border(
                                                        TraceSpacing.HairlineWidth,
                                                        colors.accentTeal.copy(alpha = 0.6f),
                                                        RoundedCornerShape(9.dp)
                                                    )
                                                } else Modifier
                                            )
                                            .applePressable(enableHaptic = true) {
                                                val curStart = draftStart
                                                val curEnd = draftEnd
                                                when {
                                                    curStart == null || (curEnd != null && curStart != curEnd) -> {
                                                        draftStart = date
                                                        draftEnd = date
                                                    }
                                                    curStart == curEnd -> {
                                                        if (date.isBefore(curStart)) {
                                                            draftStart = date
                                                            draftEnd = curStart
                                                        } else {
                                                            draftEnd = date
                                                        }
                                                    }
                                                    else -> {
                                                        draftStart = date
                                                        draftEnd = date
                                                    }
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "${date.dayOfMonth}",
                                            style = TraceTypography.monoCaption,
                                            color = cellTxtColor,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                            repeat(7 - week.size) {
                                Spacer(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(36.dp)
                                )
                            }
                        }
                    }
                }

                InsetDivider(startIndent = 0.dp, endIndent = 0.dp)

                // 底部 3 按钮快捷操作行：近30天 / 清空 / 应用区间
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true) {
                                val s = today.minusDays(29)
                                draftStart = s
                                draftEnd = today
                                displayMonth = YearMonth.from(today)
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "近30天",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Box(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true) {
                                onApply(null, null)
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "清空",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (draftStart != null) colors.primaryCtaBg else colors.surfaceSub)
                            .applePressable(enabled = draftStart != null, enableHaptic = true) {
                                onApply(draftStart, draftEnd ?: draftStart)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "应用区间",
                            style = TraceTypography.sectionLabel,
                            color = if (draftStart != null) colors.primaryCtaText else colors.inkMuted,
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
private fun QuickSearchChip(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalTraceColors.current
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surface)
            .border(TraceSpacing.HairlineWidth, colors.hairline, RoundedCornerShape(10.dp))
            .applePressable(enableHaptic = true, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = TraceTypography.metaCaption,
            color = colors.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
    }
}

@Composable
private fun SearchDateGroupHeader(group: DailyGroup, masked: Boolean) {
    val colors = LocalTraceColors.current
    val weekdayCn = when (group.date.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
    val summary = if (masked) {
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
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${group.date.format(SearchGroupDateFmt)} · $weekdayCn",
            style = TraceTypography.sectionLabel,
            color = colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        Text(
            text = summary,
            style = TraceTypography.monoCaption,
            color = colors.inkSecondary,
            maxLines = 1,
            softWrap = false
        )
    }
}
