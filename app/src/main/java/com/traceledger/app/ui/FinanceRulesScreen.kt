package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LinearAttributeChip
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.traceSwitchColors
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.usecase.RecurringBillScheduler
import java.time.LocalDate

private val CategoryIconKeys = listOf(
    "dining", "coffee", "transport", "shopping", "study", "home", "income", "transfer"
)

/**
 * L2「规则与计划」聚合页：
 * 1. 分类预算（设定餐饮/日用等月度预算上限与 80%/100% 告警）；
 * 2. 周期账单（管理话费/校园网/会员订阅，到期一键入账）；
 * 3. 分类管理（新增、重命名与删除自定义分类）；
 * 4. 商户学习规则（查看与清理自动沉淀的商户分类记忆）。
 */
@Composable
fun FinanceRulesScreen(
    state: LedgerUiState,
    onSetCategoryBudget: (Long, String, Long) -> Unit,
    onClearCategoryBudget: (Long, String) -> Unit,
    onSaveRecurringBill: (RecurringBill) -> Unit,
    onToggleRecurringBill: (Long, Boolean) -> Unit,
    onDeleteRecurringBill: (RecurringBill) -> Unit,
    onPostRecurringBillNow: (Long) -> Unit,
    onAddCategory: (String, TransactionType, String) -> Unit,
    onRenameCategory: (Long, String, String) -> Unit,
    onDeleteCategory: (Category) -> Unit,
    onDeleteMerchantRule: (MerchantRule) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    var sectionIndex by remember { mutableIntStateOf(0) } // 0: 分类预算, 1: 周期账单, 2: 分类管理, 3: 自动规则
    var budgetEditCategory by remember { mutableStateOf<Category?>(null) }
    var recurringEditBill by remember { mutableStateOf<RecurringBill?>(null) }
    var showCreateRecurring by remember { mutableStateOf(false) }
    var categoryEditorTarget by remember { mutableStateOf<Category?>(null) }
    var showCreateCategory by remember { mutableStateOf(false) }

    val expenseCategories = remember(state.categories) {
        state.categories.filter { it.type == TransactionType.EXPENSE }
    }
    val progressMap = remember(state.categoryBudgetProgress) {
        state.categoryBudgetProgress.associateBy { it.categoryId }
    }
    val budgetMap = remember(state.categoryBudgets) {
        state.categoryBudgets.associateBy { it.categoryId }
    }
    val categoryMap = remember(state.categories) {
        state.categories.associateBy { it.id }
    }
    val today = remember { LocalDate.now() }

    DetailPage("预算、订阅与分类", onBack, modifier) {

        item {
            AppleSegmentedControl(
                options = listOf("分类预算", "周期账单", "分类", "自动规则"),
                selectedIndex = sectionIndex,
                onSelect = { sectionIndex = it },
                height = 36.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        when (sectionIndex) {
            0 -> {
                item {
                    GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(
                                text = "各支出分类月度上限",
                                style = TraceTypography.sectionLabel,
                                color = colors.inkSecondary
                            )
                            expenseCategories.forEachIndexed { idx, cat ->
                                if (idx > 0) InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                                val prog = progressMap[cat.id]
                                val rawBudget = budgetMap[cat.id]
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .applePressable(enableHaptic = true) { budgetEditCategory = cat }
                                        .padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(colors.surfaceSub),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = TraceIcons.forCategoryKey(cat.iconKey),
                                                    contentDescription = cat.name,
                                                    tint = colors.inkPrimary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            Text(cat.name, style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                        }
                                        if (rawBudget != null) {
                                            val ratio = prog?.ratio ?: 0f
                                            val pct = (ratio * 100).toInt()
                                            val badgeColor = when {
                                                ratio > 1f -> colors.warningRed
                                                ratio >= 0.8f -> colors.warnAmber
                                                else -> colors.incomeGreen
                                            }
                                            Text(
                                                text = "¥${MoneyFormatter.formatUnsigned(prog?.spentCents ?: 0L)} / ¥${MoneyFormatter.formatUnsigned(rawBudget.limitCents)} ($pct%)",
                                                style = TraceTypography.monoCaption,
                                                color = badgeColor
                                            )
                                        } else {
                                            Text("设定预算", style = TraceTypography.metaCaption, color = colors.accentTeal)
                                        }
                                    }
                                    if (rawBudget != null) {
                                        val ratio = (prog?.ratio ?: 0f).coerceIn(0f, 1f)
                                        val barColor = when {
                                            (prog?.ratio ?: 0f) > 1f -> colors.warningRed
                                            (prog?.ratio ?: 0f) >= 0.8f -> colors.warnAmber
                                            else -> colors.primaryCtaBg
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
                                                    .fillMaxWidth(ratio.coerceAtLeast(0.02f))
                                                    .fillMaxHeight()
                                                    .clip(CircleShape)
                                                    .background(barColor)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "月固定支出 ¥${MoneyFormatter.formatUnsigned(state.monthlyFixedExpenseCents)}",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkSecondary
                        )
                        LinearAttributeChip(
                            label = "+ 新增订阅",
                            onClick = { showCreateRecurring = true }
                        )
                    }
                }

                item {
                    if (state.recurringBills.isEmpty()) {
                        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                            Text(
                                text = "暂无周期订阅项，可添加房租、校园网、话费等每月固定支出",
                                style = TraceTypography.bodySecondary,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                state.recurringBills.forEachIndexed { idx, bill ->
                                    if (idx > 0) InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                                    val isDue = RecurringBillScheduler.isDueNow(bill, today)
                                    val daysLeft = RecurringBillScheduler.daysUntilNextDue(bill, today)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .applePressable(enableHaptic = true) { recurringEditBill = bill }
                                                .padding(end = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Text(bill.name, style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                            val statusStr = if (!bill.enabled) "已暂停" else if (isDue) "本月待入账" else "每月 ${bill.dayOfMonth} 日 · ${daysLeft} 天后"
                                            Text(
                                                text = "¥${MoneyFormatter.formatUnsigned(bill.amountCents)} · $statusStr",
                                                style = TraceTypography.metaCaption,
                                                color = if (isDue) colors.warnAmber else colors.inkMuted
                                            )
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (isDue) {
                                                LinearAttributeChip(
                                                    label = "入账",
                                                    highlighted = true,
                                                    onClick = { onPostRecurringBillNow(bill.id) }
                                                )
                                            }
                                            Switch(
                                                checked = bill.enabled,
                                                onCheckedChange = { onToggleRecurringBill(bill.id, it) },
                                                colors = traceSwitchColors()
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "全部分类 (${state.categories.size})",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkSecondary
                        )
                        LinearAttributeChip(
                            label = "+ 新增分类",
                            onClick = { showCreateCategory = true }
                        )
                    }
                }
                item {
                    GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            state.categories.forEachIndexed { idx, cat ->
                                if (idx > 0) InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(colors.surfaceSub),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = TraceIcons.forCategoryKey(cat.iconKey),
                                                contentDescription = cat.name,
                                                tint = colors.inkPrimary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Column {
                                            Text(cat.name, style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                            val typeText = if (cat.type == TransactionType.INCOME) "收入" else if (cat.type == TransactionType.TRANSFER) "转账" else "支出"
                                            Text(
                                                text = if (cat.isSystem) "$typeText · 内置" else "$typeText · 自定义",
                                                style = TraceTypography.metaCaption,
                                                color = colors.inkMuted
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        LinearAttributeChip(
                                            label = "重命名",
                                            onClick = { categoryEditorTarget = cat }
                                        )
                                        if (!cat.isSystem) {
                                            LinearAttributeChip(
                                                label = "删除",
                                                destructive = true,
                                                onClick = { onDeleteCategory(cat) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                item {
                    if (state.merchantRules.isEmpty()) {
                        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                            Text(
                                text = "在账单详情更换分类时选择「记住商户」，后续匹配的支出会沿用新分类。",
                                style = TraceTypography.bodySecondary,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                state.merchantRules.forEachIndexed { idx, rule ->
                                    if (idx > 0) InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                                    val catName = categoryMap[rule.categoryId]?.name ?: "其他"
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                            Text(
                                                text = "${rule.merchantKeyword} → $catName",
                                                style = TraceTypography.bodyPrimary,
                                                color = colors.inkPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "已命中 ${rule.hitCount} 次",
                                                style = TraceTypography.metaCaption,
                                                color = colors.inkMuted
                                            )
                                        }
                                        LinearAttributeChip(
                                            label = "移除",
                                            destructive = true,
                                            onClick = { onDeleteMerchantRule(rule) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    budgetEditCategory?.let { cat ->
        val existingLimit = budgetMap[cat.id]?.limitCents
        CategoryBudgetDialog(
            category = cat,
            existingLimitCents = existingLimit,
            onDismiss = { budgetEditCategory = null },
            onSave = { limitCents ->
                onSetCategoryBudget(cat.id, cat.name, limitCents)
                budgetEditCategory = null
            },
            onClear = {
                onClearCategoryBudget(cat.id, cat.name)
                budgetEditCategory = null
            }
        )
    }

    if (showCreateRecurring || recurringEditBill != null) {
        RecurringBillEditorDialog(
            initial = recurringEditBill,
            categories = expenseCategories,
            accounts = state.accounts,
            onDismiss = {
                showCreateRecurring = false
                recurringEditBill = null
            },
            onSave = { bill ->
                onSaveRecurringBill(bill)
                showCreateRecurring = false
                recurringEditBill = null
            },
            onDelete = recurringEditBill?.let { b ->
                {
                    onDeleteRecurringBill(b)
                    recurringEditBill = null
                }
            }
        )
    }

    if (showCreateCategory || categoryEditorTarget != null) {
        CategoryEditorDialog(
            initial = categoryEditorTarget,
            onDismiss = {
                showCreateCategory = false
                categoryEditorTarget = null
            },
            onSave = { name, type, iconKey ->
                val target = categoryEditorTarget
                if (target != null) {
                    onRenameCategory(target.id, name, iconKey)
                } else {
                    onAddCategory(name, type, iconKey)
                }
                showCreateCategory = false
                categoryEditorTarget = null
            }
        )
    }
}

@Composable
private fun CategoryBudgetDialog(
    category: Category,
    existingLimitCents: Long?,
    onDismiss: () -> Unit,
    onSave: (Long) -> Unit,
    onClear: () -> Unit
) {
    val colors = LocalTraceColors.current
    var text by remember {
        mutableStateOf(
            existingLimitCents?.let { MoneyFormatter.formatUnsigned(it).replace(",", "") } ?: "1000"
        )
    }
    var err by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${category.name} · 月度预算", style = TraceTypography.titleMedium, color = colors.inkPrimary)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; err = null },
                    label = { Text("上限金额 (元)", style = TraceTypography.metaCaption) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accentTeal,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                err?.let { Text(it, style = TraceTypography.metaCaption, color = colors.warningRed) }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (existingLimitCents != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.warningRed.copy(alpha = 0.14f))
                                .applePressable(enableHaptic = true, onClick = onClear),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("清除", style = TraceTypography.sectionLabel, color = colors.warningRed)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceSub)
                                .applePressable(enableHaptic = true, onClick = onDismiss),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("取消", style = TraceTypography.sectionLabel, color = colors.inkSecondary)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enableHaptic = true) {
                                val cents = MoneyFormatter.parseYuanToCents(text)
                                if (cents == null || cents <= 0L) {
                                    err = "请输入大于 0 的金额"
                                } else {
                                    onSave(cents)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("保存", style = TraceTypography.sectionLabel, color = colors.primaryCtaText)
                    }
                }
            }
        }
    }
}

@Composable
private fun RecurringBillEditorDialog(
    initial: RecurringBill?,
    categories: List<Category>,
    accounts: List<com.traceledger.app.domain.model.Account>,
    onDismiss: () -> Unit,
    onSave: (RecurringBill) -> Unit,
    onDelete: (() -> Unit)?
) {
    val colors = LocalTraceColors.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var amount by remember {
        mutableStateOf(initial?.let { MoneyFormatter.formatUnsigned(it.amountCents).replace(",", "") } ?: "")
    }
    var day by remember { mutableStateOf(initial?.dayOfMonth?.toString() ?: "10") }
    var selectedCatId by remember { mutableStateOf(initial?.categoryId ?: categories.firstOrNull()?.id ?: 1L) }
    var selectedAccId by remember { mutableStateOf(initial?.accountId ?: accounts.firstOrNull()?.id ?: 1L) }
    var err by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(if (initial == null) "新增周期账单" else "编辑周期账单", style = TraceTypography.titleMedium, color = colors.inkPrimary)

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; err = null },
                    label = { Text("订阅 / 账单名称", style = TraceTypography.metaCaption) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accentTeal,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = amount,
                        onValueChange = { amount = it; err = null },
                        label = { Text("金额 (元)", style = TraceTypography.metaCaption) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentTeal,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = day,
                        onValueChange = { day = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("每月几日", style = TraceTypography.metaCaption) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentTeal,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary
                        ),
                        modifier = Modifier.weight(0.8f)
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("扣款账户", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.take(4).forEach { acc ->
                            val active = acc.id == selectedAccId
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.primaryCtaBg else colors.surfaceSub)
                                    .applePressable(enableHaptic = true) { selectedAccId = acc.id },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = acc.name,
                                    style = TraceTypography.metaCaption,
                                    color = if (active) colors.primaryCtaText else colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("归属分类", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    categories.chunked(4).forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { cat ->
                                val active = cat.id == selectedCatId
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(30.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) colors.accentSoft else colors.surfaceSub)
                                        .applePressable(enableHaptic = true) { selectedCatId = cat.id },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = cat.name,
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

                err?.let { Text(it, style = TraceTypography.metaCaption, color = colors.warningRed) }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onDelete != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.warningRed.copy(alpha = 0.14f))
                                .applePressable(enableHaptic = true, onClick = onDelete),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("删除", style = TraceTypography.sectionLabel, color = colors.warningRed)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceSub)
                                .applePressable(enableHaptic = true, onClick = onDismiss),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("取消", style = TraceTypography.sectionLabel, color = colors.inkSecondary)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enableHaptic = true) {
                                val cents = MoneyFormatter.parseYuanToCents(amount)
                                if (name.isBlank() || cents == null || cents <= 0L) {
                                    err = "请填写名称和有效金额"
                                    return@applePressable
                                }
                                val d = (day.toIntOrNull() ?: 1).coerceIn(1, 31)
                                onSave(
                                    RecurringBill(
                                        id = initial?.id ?: 0L,
                                        name = name.trim(),
                                        amountCents = cents,
                                        type = TransactionType.EXPENSE,
                                        categoryId = selectedCatId,
                                        accountId = selectedAccId,
                                        dayOfMonth = d,
                                        lastPostedYm = initial?.lastPostedYm ?: "",
                                        enabled = initial?.enabled ?: true,
                                        createdAt = initial?.createdAt ?: System.currentTimeMillis()
                                    )
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("保存", style = TraceTypography.sectionLabel, color = colors.primaryCtaText)
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryEditorDialog(
    initial: Category?,
    onDismiss: () -> Unit,
    onSave: (String, TransactionType, String) -> Unit
) {
    val colors = LocalTraceColors.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var typeIdx by remember { mutableIntStateOf(if (initial?.type == TransactionType.INCOME) 1 else 0) }
    var iconKey by remember { mutableStateOf(initial?.iconKey ?: "shopping") }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (initial == null) "新增分类" else "编辑分类", style = TraceTypography.titleMedium, color = colors.inkPrimary)

                if (initial == null) {
                    AppleSegmentedControl(
                        options = listOf("支出分类", "收入分类"),
                        selectedIndex = typeIdx,
                        onSelect = { typeIdx = it },
                        height = 34.dp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("分类名称", style = TraceTypography.metaCaption) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accentTeal,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Text("选择图标", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                CategoryIconKeys.chunked(4).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { key ->
                            val active = key == iconKey
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) colors.primaryCtaBg else colors.surfaceSub)
                                    .border(
                                        TraceSpacing.HairlineWidth,
                                        if (active) colors.accentTeal else colors.hairline,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .applePressable(enableHaptic = true) { iconKey = key },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = TraceIcons.forCategoryKey(key),
                                    contentDescription = key,
                                    tint = if (active) colors.primaryCtaText else colors.inkPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true, onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("取消", style = TraceTypography.sectionLabel, color = colors.inkSecondary)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enableHaptic = true) {
                                if (name.isNotBlank()) {
                                    val t = initial?.type ?: if (typeIdx == 1) TransactionType.INCOME else TransactionType.EXPENSE
                                    onSave(name.trim(), t, iconKey)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("保存", style = TraceTypography.sectionLabel, color = colors.primaryCtaText)
                    }
                }
            }
        }
    }
}
