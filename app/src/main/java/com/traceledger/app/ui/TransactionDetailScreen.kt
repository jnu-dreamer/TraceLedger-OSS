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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LinearAttributeChip
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.LongPressGuardButton
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceMotion
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val FullTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
private val EditDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * L2 单笔账单详情页：
 * - 支持完整字段编辑（金额、商户、类型、账户、日期、标签与备注）；
 * - 允许仅修改此笔，或记住有效商户的分类选择；
 * - 退款记录支持关联原消费单计算净影响；
 * - 多通道来源与合并明细默认折叠收纳于「账单来源」。
 */
@Composable
fun TransactionDetailScreen(
    transactionId: Long,
    state: LedgerUiState,
    viewModel: LedgerViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val transaction by viewModel.observeTransaction(transactionId).collectAsState(initial = null)
    val traces by viewModel.observeTraces(transactionId).collectAsState(initial = emptyList())

    var showCategoryPicker by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showSourceDetails by remember { mutableStateOf(false) }
    var showRefundLinkDialog by remember { mutableStateOf(false) }
    var refundPickerOffsetMode by remember { mutableStateOf(false) }
    var expenseCandidates by remember { mutableStateOf<List<Transaction>>(emptyList()) }

    val tx = transaction
    var rememberMerchant by remember(transactionId) { mutableStateOf(true) }
    val linkedOriginal by remember(tx?.linkedTransactionId) {
        tx?.linkedTransactionId?.let { origId -> viewModel.observeTransaction(origId) }
            ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsState(initial = null)

    val category = state.categories.firstOrNull { it.id == tx?.categoryId }
    val account = state.accounts.firstOrNull { it.id == tx?.accountId }
    val targetAccount = state.accounts.firstOrNull { it.id == tx?.targetAccountId }
    val txTags = remember(tx?.tagsCsv) {
        tx?.tagsCsv.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    DetailPage("账单详情", onBack, modifier, actions = {
        if (tx != null) HeaderAction("编辑") { showEditDialog = true }
    }) {

        if (tx == null) {
            item {
                GroupedSurfaceCard {
                    Text(
                        text = "该记录不存在或已删除",
                        style = TraceTypography.bodySecondary,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
            return@DetailPage
        }

        // P1 核心金额卡片
        item {
            val amountStr = MoneyFormatter.flow(tx.amountCents, tx.type, withSymbol = true)
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp, horizontal = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceSub),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = TraceIcons.forCategoryKey(category?.iconKey ?: "shopping"),
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = tx.merchant,
                        style = TraceTypography.titleMedium,
                        color = colors.inkPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = amountStr,
                        style = TraceTypography.displayAmount,
                        color = if (tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND) {
                            colors.incomeGreen
                        } else {
                            colors.inkPrimary
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                    val timeLabel = Instant.ofEpochMilli(tx.occurredAt)
                        .atZone(zone)
                        .format(FullTimeFormatter)
                    Text(
                        text = timeLabel,
                        style = TraceTypography.metaCaption,
                        color = colors.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // 属性分组（分类纠错和标签快切）
        item {
            GroupedSurfaceCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .applePressable(enableHaptic = true) { showCategoryPicker = !showCategoryPicker }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "分类",
                        style = TraceTypography.bodyPrimary,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = category?.name ?: "其他",
                            style = TraceTypography.bodyPrimary,
                            color = colors.accentTeal,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = if (showCategoryPicker) "收起" else "更换",
                            style = TraceTypography.metaCaption,
                            color = colors.inkMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showCategoryPicker,
                    enter = expandVertically(TraceMotion.appleTween(200)) + fadeIn(TraceMotion.appleTween(160)),
                    exit = shrinkVertically(TraceMotion.appleTween(160)) + fadeOut(TraceMotion.appleTween(120))
                ) {
                    val categoryType = if (tx.type == TransactionType.REFUND) TransactionType.EXPENSE else tx.type
                    val rows = state.categories.filter { it.type == categoryType }.chunked(4)
                    val canLearn = tx.type == TransactionType.EXPENSE &&
                        com.traceledger.app.domain.rules.MerchantRuleMatcher.normalizeKeyword(tx.merchant).length >= 2
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                        if (canLearn) {
                            com.traceledger.app.core.designsystem.AppleSegmentedControl(
                                options = listOf("仅改此笔", "记住商户"),
                                selectedIndex = if (rememberMerchant) 1 else 0,
                                onSelect = { rememberMerchant = it == 1 },
                                height = 34.dp,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                if (rememberMerchant) "后续匹配此商户的支出沿用新分类" else "保留原有商户规则",
                                style = TraceTypography.metaCaption, color = colors.inkSecondary
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        rows.forEach { rowCats ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowCats.forEach { cat ->
                                    val selected = cat.id == tx.categoryId
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (selected) colors.primaryCtaBg else colors.surfaceSub)
                                            .applePressable(enableHaptic = true) {
                                                viewModel.updateTransactionCategory(
                                                    transactionId = tx.id,
                                                    oldCategoryId = tx.categoryId,
                                                    newCategoryId = cat.id,
                                                    newCategoryName = cat.name,
                                                    rememberMerchant = canLearn && rememberMerchant
                                                )
                                                showCategoryPicker = false
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = cat.name,
                                            style = TraceTypography.sectionLabel,
                                            color = if (selected) colors.primaryCtaText else colors.inkPrimary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                                repeat(4 - rowCats.size) { Spacer(modifier = Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                InsetDivider(startIndent = 16.dp)
                DetailRow("账户", if (targetAccount != null) "${account?.name ?: "默认"} → ${targetAccount.name}" else account?.name ?: "默认账户")
                InsetDivider(startIndent = 16.dp)
                DetailRow("来源", channelDisplayName(tx.sourceChannel))
                InsetDivider(startIndent = 16.dp)
                DetailRow("标签", if (txTags.isEmpty()) "无" else txTags.joinToString("  ") { "#$it" })
                InsetDivider(startIndent = 16.dp)
                DetailRow("备注", tx.note.ifEmpty { "无" })
            }
        }

        // 退款冲抵原消费核销卡（仅退款流水显示）
        if (tx.type == TransactionType.REFUND) {
            item {
                GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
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
                                text = "原消费冲抵",
                                style = TraceTypography.sectionLabel,
                                color = colors.inkPrimary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (linkedOriginal != null) "更换原单" else "关联原单",
                                    style = TraceTypography.sectionLabel,
                                    color = colors.inkSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.surfaceSub)
                                        .applePressable(enableHaptic = true) {
                                            refundPickerOffsetMode = false
                                            scope.launch {
                                                expenseCandidates = viewModel.getRecentExpenseCandidates()
                                                showRefundLinkDialog = true
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                                Text(
                                    text = "抵消并核销",
                                    style = TraceTypography.sectionLabel,
                                    color = colors.accentTeal,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.accentSoft)
                                        .applePressable(enableHaptic = true) {
                                            val linkedOrig = linkedOriginal
                                            if (linkedOrig != null) {
                                                viewModel.offsetRefundAgainstOriginal(
                                                    refundTxId = tx.id,
                                                    refundAmountCents = tx.amountCents,
                                                    originalTxId = linkedOrig.id,
                                                    onCompleted = onBack
                                                )
                                            } else {
                                                refundPickerOffsetMode = true
                                                scope.launch {
                                                    expenseCandidates = viewModel.getRecentExpenseCandidates()
                                                    showRefundLinkDialog = true
                                                }
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }

                        val orig = linkedOriginal
                        if (orig != null) {
                            val netCents = (orig.amountCents - tx.amountCents).coerceAtLeast(0L)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surfaceSub)
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("原支出 · ${orig.merchant}", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                    Text("-¥${MoneyFormatter.formatUnsigned(orig.amountCents)}", style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("冲抵后净支出", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                    Text("¥${MoneyFormatter.formatUnsigned(netCents)}", style = TraceTypography.bodyPrimary, color = colors.incomeGreen)
                                }
                            }
                            Text(
                                text = "解除关联",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted,
                                modifier = Modifier
                                    .applePressable(enableHaptic = true) {
                                        viewModel.linkRefundToTransaction(tx.id, null)
                                    }
                                    .padding(vertical = 2.dp)
                            )
                        } else {
                            Text(
                                text = "尚未绑定原消费单",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted
                            )
                        }
                    }
                }
            }
        }

        // P3 默认折叠的账单来源（告别固定铺开工程置信度自证）
        item {
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .applePressable(enableHaptic = true) { showSourceDetails = !showSourceDetails }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "账单来源 (${traces.size.coerceAtLeast(1)} 条记录)",
                        style = TraceTypography.bodyPrimary,
                        color = colors.inkSecondary
                    )
                    Text(
                        text = if (showSourceDetails) "收起" else "查看",
                        style = TraceTypography.metaCaption,
                        color = colors.inkMuted
                    )
                }

                AnimatedVisibility(
                    visible = showSourceDetails,
                    enter = expandVertically(TraceMotion.appleTween(200)) + fadeIn(TraceMotion.appleTween(160)),
                    exit = shrinkVertically(TraceMotion.appleTween(160)) + fadeOut(TraceMotion.appleTween(120))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        InsetDivider(startIndent = 4.dp, endIndent = 4.dp)
                        if (traces.isEmpty()) {
                            Text(
                                text = "直接录入记录",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                            )
                        } else {
                            traces.forEach { trace ->
                                var showRawEvidence by remember(trace.id) { mutableStateOf(false) }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.surfaceSub)
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = channelDisplayName(trace.channel),
                                            style = TraceTypography.sectionLabel,
                                            color = colors.inkPrimary
                                        )
                                        Text(
                                            text = Instant.ofEpochMilli(trace.capturedAt)
                                                .atZone(zone)
                                                .format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                                            style = TraceTypography.codeCaption,
                                            color = colors.inkMuted
                                        )
                                    }
                                    Text(
                                        text = traceSummary(trace.sanitizedSnippet),
                                        style = TraceTypography.metaCaption,
                                        color = colors.inkSecondary
                                    )
                                    if (trace.rawEvidence.isNotBlank()) {
                                        val toggleTitle = when (trace.channel) {
                                            CaptureChannel.SMS -> if (showRawEvidence) "收起原短信" else "查看原短信"
                                            CaptureChannel.CSV_IMPORT -> if (showRawEvidence) "收起原始账单" else "查看原始账单"
                                            else -> if (showRawEvidence) "收起原文" else "查看原文"
                                        }
                                        Text(
                                            text = toggleTitle,
                                            style = TraceTypography.metaCaption,
                                            color = colors.accentTeal,
                                            modifier = Modifier
                                                .applePressable(enableHaptic = true) { showRawEvidence = !showRawEvidence }
                                                .padding(vertical = 2.dp)
                                        )
                                        AnimatedVisibility(visible = showRawEvidence) {
                                            Text(
                                                text = trace.rawEvidence,
                                                style = TraceTypography.metaCaption,
                                                color = colors.inkPrimary,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(colors.background)
                                                    .padding(10.dp)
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

        // 高危操作：克制的长按删除
        item {
            LongPressGuardButton(
                text = "长按删除",
                holdingText = "继续按住以删除",
                onConfirmed = {
                    viewModel.deleteTransaction(tx.id)
                    onBack()
                }
            )
        }
    }

    if (showEditDialog && tx != null) {
        EditTransactionDialog(
            transaction = tx,
            accounts = state.accounts,
            categories = state.categories,
            onDismiss = { showEditDialog = false },
            onSave = { updated ->
                viewModel.updateTransactionFull(updated)
                showEditDialog = false
            }
        )
    }

    if (showRefundLinkDialog && tx != null) {
        RefundOriginalPickerDialog(
            title = if (refundPickerOffsetMode) "选择要抵消的原消费单" else "选择关联原消费单",
            candidates = expenseCandidates,
            currentLinkedId = tx.linkedTransactionId,
            onSelect = { origId ->
                showRefundLinkDialog = false
                if (refundPickerOffsetMode) {
                    viewModel.offsetRefundAgainstOriginal(
                        refundTxId = tx.id,
                        refundAmountCents = tx.amountCents,
                        originalTxId = origId,
                        onCompleted = onBack
                    )
                } else {
                    viewModel.linkRefundToTransaction(tx.id, origId)
                }
            },
            onDismiss = { showRefundLinkDialog = false }
        )
    }
}

@Composable
private fun EditTransactionDialog(
    transaction: Transaction,
    accounts: List<Account>,
    categories: List<Category>,
    onDismiss: () -> Unit,
    onSave: (Transaction) -> Unit
) {
    val colors = LocalTraceColors.current
    val zone = remember { ZoneId.systemDefault() }
    val initDateTime = remember(transaction.occurredAt) {
        Instant.ofEpochMilli(transaction.occurredAt).atZone(zone)
    }

    val editableTypes = remember {
        listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.REFUND, TransactionType.TRANSFER)
    }
    var typeIndex by remember { mutableIntStateOf(editableTypes.indexOf(transaction.type).coerceAtLeast(0)) }
    val selectedType = editableTypes[typeIndex]

    var amountText by remember { mutableStateOf(MoneyFormatter.formatUnsigned(transaction.amountCents).replace(",", "")) }
    var merchantText by remember { mutableStateOf(transaction.merchant) }
    var noteText by remember { mutableStateOf(transaction.note) }
    var tagsText by remember { mutableStateOf(transaction.tagsCsv) }
    var dateState by remember { mutableStateOf(initDateTime.toLocalDate()) }
    var selectedCategoryId by remember { mutableStateOf(transaction.categoryId) }
    var selectedAccountId by remember { mutableStateOf(transaction.accountId) }
    var targetAccountId by remember { mutableStateOf(transaction.targetAccountId) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(text = "编辑账单", style = TraceTypography.titleMedium, color = colors.inkPrimary)

                AppleSegmentedControl(
                    options = listOf("支出", "收入", "退款", "转账"),
                    selectedIndex = typeIndex,
                    onSelect = { idx ->
                        typeIndex = idx
                        val nextType = editableTypes[idx]
                        categories.firstOrNull { it.type == nextType }?.let { selectedCategoryId = it.id }
                    },
                    height = 34.dp,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it; errorMsg = null },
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
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = merchantText,
                    onValueChange = { merchantText = it },
                    label = { Text("商户 / 标题", style = TraceTypography.metaCaption) },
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

                // 日期快速调整
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "日期：${dateState.format(EditDateFormatter)}",
                        style = TraceTypography.bodySecondary,
                        color = colors.inkPrimary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearAttributeChip(label = "前一天", onClick = { dateState = dateState.minusDays(1) })
                        LinearAttributeChip(label = "后一天", onClick = { dateState = dateState.plusDays(1) })
                    }
                }

                // 账户选择（含转账目标）
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = "账户", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        accounts.take(4).forEach { acc ->
                            val active = acc.id == selectedAccountId
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.primaryCtaBg else colors.surfaceSub)
                                    .applePressable(enableHaptic = true) { selectedAccountId = acc.id },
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

                if (selectedType == TransactionType.TRANSFER && accounts.size > 1) {
                    val resolvedTarget = accounts.firstOrNull { it.id == targetAccountId && it.id != selectedAccountId }
                        ?: accounts.first { it.id != selectedAccountId }
                    LaunchedEffectTargetSync(resolvedTarget.id) { targetAccountId = it }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = "转入账户", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                        LinearAttributeChip(
                            label = resolvedTarget.name,
                            onClick = {
                                val others = accounts.filter { it.id != selectedAccountId }
                                val curIdx = others.indexOfFirst { it.id == resolvedTarget.id }.coerceAtLeast(0)
                                targetAccountId = others[(curIdx + 1) % others.size].id
                            }
                        )
                    }
                }

                // 分类快速选取
                if (selectedType != TransactionType.TRANSFER) {
                    val catList = categories.filter { it.type == selectedType }.ifEmpty { categories }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(text = "分类", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                        catList.chunked(4).forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                row.forEach { cat ->
                                    val active = cat.id == selectedCategoryId
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(30.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) colors.accentSoft else colors.surfaceSub)
                                            .border(
                                                TraceSpacing.HairlineWidth,
                                                if (active) colors.accentTeal else colors.hairline,
                                                RoundedCornerShape(8.dp)
                                            )
                                            .applePressable(enableHaptic = true) { selectedCategoryId = cat.id },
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
                }

                // 标签快选 + 备注
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tagSet = tagsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
                    listOf("待报销", "请客", "旅行").forEach { tag ->
                        val active = tag in tagSet
                        LinearAttributeChip(
                            label = "#$tag",
                            highlighted = active,
                            onClick = {
                                if (active) tagSet.remove(tag) else tagSet.add(tag)
                                tagsText = tagSet.joinToString(",")
                            }
                        )
                    }
                }

                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("备注", style = TraceTypography.metaCaption) },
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

                errorMsg?.let {
                    Text(text = it, style = TraceTypography.metaCaption, color = colors.warningRed)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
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
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enableHaptic = true) {
                                val parsedCents = MoneyFormatter.parseYuanToCents(amountText)
                                if (parsedCents == null || parsedCents < 0L) {
                                    errorMsg = "请输入有效金额"
                                    return@applePressable
                                }
                                val newOccurredAt = dateState
                                    .atTime(initDateTime.toLocalTime())
                                    .atZone(zone)
                                    .toInstant()
                                    .toEpochMilli()
                                onSave(
                                    transaction.copy(
                                        amountCents = parsedCents,
                                        type = selectedType,
                                        categoryId = selectedCategoryId,
                                        accountId = selectedAccountId,
                                        targetAccountId = if (selectedType == TransactionType.TRANSFER) targetAccountId else null,
                                        merchant = merchantText.trim().ifEmpty { transaction.merchant },
                                        note = noteText.trim(),
                                        tagsCsv = tagsText.trim(),
                                        occurredAt = newOccurredAt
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
private fun LaunchedEffectTargetSync(value: Long, onSync: (Long) -> Unit) {
    androidx.compose.runtime.LaunchedEffect(value) { onSync(value) }
}

@Composable
private fun RefundOriginalPickerDialog(
    title: String = "选择原消费单",
    candidates: List<Transaction>,
    currentLinkedId: Long?,
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalTraceColors.current
    val dateFmt = remember { DateTimeFormatter.ofPattern("MM-dd") }
    val zone = remember { ZoneId.systemDefault() }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, style = TraceTypography.titleMedium, color = colors.inkPrimary)
                    Text(
                        "关闭",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        modifier = Modifier.applePressable(enableHaptic = true, onClick = onDismiss)
                    )
                }

                if (candidates.isEmpty()) {
                    Text("暂无可关联的消费记录", style = TraceTypography.metaCaption, color = colors.inkMuted)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(candidates.size) { idx ->
                            val item = candidates[idx]
                            val active = item.id == currentLinkedId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) colors.accentSoft else colors.surfaceSub)
                                    .applePressable(enableHaptic = true) { onSelect(item.id) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = item.merchant,
                                        style = TraceTypography.bodyPrimary,
                                        color = colors.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = Instant.ofEpochMilli(item.occurredAt).atZone(zone).format(dateFmt),
                                        style = TraceTypography.metaCaption,
                                        color = colors.inkMuted
                                    )
                                }
                                Text(
                                    text = MoneyFormatter.flow(item.amountCents, TransactionType.EXPENSE, withSymbol = true),
                                    style = TraceTypography.listAmount,
                                    color = if (active) colors.accentTeal else colors.inkPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val colors = LocalTraceColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = TraceTypography.bodyPrimary,
            color = colors.inkSecondary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(end = 16.dp)
        )
        Text(
            text = value,
            style = TraceTypography.bodyPrimary,
            color = colors.inkPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

private val capturedSummary = Regex(
    """^(?:通知监听|银行短信|页面识别|离线OCR|账单导入|手动录入) \[[A-Za-z0-9_.-]+] · 商户「([^」]+)」· (金额 .+)$"""
)

/** 来源标题已标明渠道。只精简标准摘要，原始证据和已存储的识别规则保持不变。 */
internal fun traceSummary(snippet: String): String {
    val (merchant, amount) = capturedSummary.matchEntire(snippet)?.destructured ?: return snippet
    val name = if (merchant in com.traceledger.app.domain.rules.MerchantRuleMatcher.placeholders) {
        "商户未注明"
    } else "商户「$merchant」"
    return "$name · $amount"
}

private fun channelDisplayName(channel: CaptureChannel): String = when (channel) {
    CaptureChannel.NOTIFICATION -> "通知监听"
    CaptureChannel.SMS -> "银行短信"
    CaptureChannel.ACCESSIBILITY -> "屏幕语义"
    CaptureChannel.OCR -> "离线识别"
    CaptureChannel.CSV_IMPORT -> "账单导入"
    CaptureChannel.MANUAL -> "手动记账"
}
