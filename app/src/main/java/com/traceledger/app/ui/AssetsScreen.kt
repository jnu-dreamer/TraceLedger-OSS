package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LinearAttributeChip
import com.traceledger.app.core.designsystem.LinearMetricCell
import com.traceledger.app.core.designsystem.LinearMetricStrip
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.LongPressGuardButton
import com.traceledger.app.core.designsystem.RollingDrumAmount
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.core.designsystem.verticalFadingEdges
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val AccountTxFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * L1 资产总览页：
 * - 净资产 + 资产分布条 + 「彩虹叠卡 / 账户清单」双视图；
 * - 支持新增/编辑账户、校准真实余额（含撤销保护）、归档账户以及查看单账户专属流水。
 */
@Composable
fun AssetsScreen(
    state: LedgerUiState,
    onTogglePrivacyMask: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenCardWallet: () -> Unit = {},
    onSaveAccount: (Account) -> Unit = {},
    onCalibrateBalance: (Long, String, Long) -> Unit = { _, _, _ -> },
    onArchiveAccount: (Long, String) -> Unit = { _, _ -> },
    observeAccountTransactions: (Long) -> Flow<List<Transaction>> = { kotlinx.coroutines.flow.flowOf(emptyList()) },
    onClickTransaction: (Long) -> Unit = {}
) {
    val colors = LocalTraceColors.current
    val masked = state.privacyMaskEnabled
    var selectedAccount by remember { mutableStateOf<Account?>(null) }
    var editingAccount by remember { mutableStateOf<Account?>(null) }
    var showCreateAccount by remember { mutableStateOf(false) }

    val positiveAccounts = state.accounts.filter { it.balanceCents > 0L }
    val creditAccounts = state.accounts.filter { it.type == AccountType.CREDIT_CARD }
    val normalAccounts = state.accounts.filter { it.type != AccountType.CREDIT_CARD }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .verticalFadingEdges(topEdgeHeight = 0.dp, bottomEdgeHeight = 24.dp),
        contentPadding = PaddingValues(
            start = TraceSpacing.PageHorizontal,
            end = TraceSpacing.PageHorizontal,
            top = 12.dp,
            bottom = 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(TraceSpacing.SectionGap)
    ) {
        // 顶栏：标题 + 隐藏金额 + 新增账户
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MainHeader("资产", context = {
                    Text("${state.accounts.size} 个账户", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                }) {
                    LinearAttributeChip(
                        label = if (masked) "显示" else "隐藏",
                        highlighted = masked,
                        onClick = onTogglePrivacyMask
                    )
                    LinearAttributeChip(label = "+ 新增", onClick = { showCreateAccount = true })
                }
                GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "净资产",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted
                            )
                            RollingDrumAmount(
                                amountCents = state.netWorthCents,
                                masked = masked,
                                showNegativeSign = true
                            )
                        }

                        InsetDivider(startIndent = 0.dp, endIndent = 0.dp)

                        LinearMetricStrip(
                            cells = listOf(
                                LinearMetricCell(
                                    label = "总资产",
                                    value = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(state.totalAssetsCents)}",
                                    valueColor = colors.incomeGreen
                                ),
                                LinearMetricCell(
                                    label = "待还负债",
                                    value = if (masked) "¥****" else "¥${MoneyFormatter.formatUnsigned(state.totalLiabilitiesCents)}",
                                    valueColor = if (state.totalLiabilitiesCents > 0L && !masked) colors.warningRed else colors.inkPrimary
                                )
                            )
                        )

                        if (positiveAccounts.isNotEmpty() && state.totalAssetsCents > 0L) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(CircleShape),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    positiveAccounts.forEachIndexed { idx, acc ->
                                        val w = (acc.balanceCents.toFloat() / state.totalAssetsCents.toFloat()).coerceAtLeast(0.04f)
                                        Box(
                                            modifier = Modifier
                                                .weight(w)
                                                .fillMaxHeight()
                                                .background(colors.chartSeries[idx % colors.chartSeries.size])
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    positiveAccounts.take(3).forEachIndexed { idx, acc ->
                                        val pct = ((acc.balanceCents * 100.0) / state.totalAssetsCents.toDouble()).toInt()
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(colors.chartSeries[idx % colors.chartSeries.size])
                                            )
                                            Text(
                                                text = "${acc.name} $pct%",
                                                style = TraceTypography.metaCaption,
                                                color = colors.inkSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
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

        // 独立沉浸卡包快捷入口（L2 无底栏遮挡，支持任意数量卡片流畅滚动）
        item {
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .applePressable(enableHaptic = true, onClick = onOpenCardWallet)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        // 迷你三叠卡缩略徽章
                        Box(modifier = Modifier.size(width = 44.dp, height = 32.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(width = 36.dp, height = 22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Brush.linearGradient(listOf(Color(0xFF1A2238), Color(0xFF2D3A68))))
                            )
                            Box(
                                modifier = Modifier
                                    .padding(start = 4.dp, top = 5.dp)
                                    .size(width = 36.dp, height = 22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Brush.linearGradient(listOf(Color(0xFF133830), Color(0xFF225C4F))))
                            )
                            Box(
                                modifier = Modifier
                                    .padding(start = 8.dp, top = 10.dp)
                                    .size(width = 36.dp, height = 22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Brush.linearGradient(listOf(Color(0xFF232329), Color(0xFF151519))))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(6.dp))
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "我的卡包",
                                style = TraceTypography.bodyPrimary,
                                color = colors.inkPrimary
                            )
                            Text(
                                text = "${state.accounts.size} 张账户卡",
                                style = TraceTypography.metaCaption,
                                color = colors.inkMuted
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "打开卡包",
                            style = TraceTypography.sectionLabel,
                            color = colors.accentTeal
                        )
                        Icon(
                            imageVector = TraceIcons.ChevronRight,
                            contentDescription = "打开卡包",
                            tint = colors.accentTeal,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        if (normalAccounts.isNotEmpty()) {
            item {
                PreferenceSection("流动资金账户 · ${normalAccounts.size}") {
                    normalAccounts.forEachIndexed { idx, acc ->
                        if (idx > 0) InsetDivider(startIndent = 60.dp, endIndent = 0.dp)
                        AccountRow(
                            account = acc,
                            masked = masked,
                            onClick = { selectedAccount = acc }
                        )
                    }
                }
            }
        }

        if (creditAccounts.isNotEmpty()) {
            item {
                PreferenceSection("信用账户 · ${creditAccounts.size}") {
                    creditAccounts.forEachIndexed { idx, acc ->
                        if (idx > 0) InsetDivider(startIndent = 16.dp)
                        CreditAccountCardContent(
                            account = acc,
                            masked = masked,
                            onClick = { selectedAccount = acc }
                        )
                    }
                }
            }
        }
    }

    selectedAccount?.let { acc ->
        val freshAcc = state.accounts.firstOrNull { it.id == acc.id } ?: acc
        AccountDetailDialog(
            account = freshAcc,
            masked = masked,
            observeTransactions = observeAccountTransactions,
            onCalibrate = { targetCents ->
                onCalibrateBalance(freshAcc.id, freshAcc.name, targetCents)
            },
            onEdit = {
                selectedAccount = null
                editingAccount = freshAcc
            },
            onArchive = {
                selectedAccount = null
                onArchiveAccount(freshAcc.id, freshAcc.name)
            },
            onClickTransaction = { txId ->
                selectedAccount = null
                onClickTransaction(txId)
            },
            onDismiss = { selectedAccount = null }
        )
    }

    if (showCreateAccount || editingAccount != null) {
        AccountEditorDialog(
            initial = editingAccount,
            onDismiss = {
                showCreateAccount = false
                editingAccount = null
            },
            onSave = { account ->
                onSaveAccount(account)
                showCreateAccount = false
                editingAccount = null
            }
        )
    }
}

@Composable
private fun AccountRow(account: Account, masked: Boolean, onClick: () -> Unit) {
    val colors = LocalTraceColors.current
    val subLine = buildList {
        add(accountTypeLabel(account.type))
        if (!masked) account.cardLast4?.let { add("尾号 $it") }
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TraceSpacing.RowHeight)
            .applePressable(enableHaptic = true, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(TraceSpacing.IconContainerSize)
                .clip(RoundedCornerShape(TraceSpacing.IconContainerRadius))
                .background(colors.surfaceSub),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (account.type == AccountType.DEBIT_CARD) TraceIcons.CreditCard else TraceIcons.Wallet,
                contentDescription = account.name,
                tint = colors.inkPrimary,
                modifier = Modifier.size(16.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = account.name,
                style = TraceTypography.bodyPrimary,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subLine,
                style = TraceTypography.metaCaption,
                color = colors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = if (masked) "¥****" else MoneyFormatter.formatSigned(account.balanceCents, showPlusForPositive = false),
            style = TraceTypography.listAmount,
            color = if (account.balanceCents < 0L && !masked) colors.warningRed else colors.inkPrimary,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun CreditAccountCardContent(account: Account, masked: Boolean, onClick: () -> Unit) {
    val colors = LocalTraceColors.current
    val usedCents = (-account.balanceCents).coerceAtLeast(0L)
    val limitCents = account.creditLimitCents ?: 0L
    val usedRatio = if (limitCents > 0L) (usedCents.toFloat() / limitCents.toFloat()).coerceIn(0f, 1f) else 0f
    val availCents = (limitCents - usedCents).coerceAtLeast(0L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .applePressable(enableHaptic = true, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(TraceSpacing.IconContainerSize)
                    .clip(RoundedCornerShape(TraceSpacing.IconContainerRadius))
                    .background(colors.surfaceSub),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = TraceIcons.CreditCard,
                    contentDescription = account.name,
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = account.name,
                    style = TraceTypography.bodyPrimary,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = buildList {
                    if (!masked) account.cardLast4?.let { add("尾号 $it") }
                    if (account.billingDay != null && account.repaymentDay != null) {
                        add("账单日 ${account.billingDay}日 · 还款日 ${account.repaymentDay}日")
                    }
                }.joinToString(" · ")
                Text(
                    text = sub,
                    style = TraceTypography.metaCaption,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (masked) "¥****" else MoneyFormatter.formatSigned(account.balanceCents, showPlusForPositive = false),
                style = TraceTypography.listAmount,
                color = if (account.balanceCents < 0L && !masked) colors.warningRed else colors.inkPrimary,
                maxLines = 1,
                softWrap = false
            )
        }

        if (limitCents > 0L) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceSub)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(usedRatio.coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (usedRatio > 0.8f) colors.warningRed else colors.primaryCtaBg)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (masked) "可用额度 ¥****" else "可用额度 ¥${MoneyFormatter.formatUnsigned(availCents)}",
                    style = TraceTypography.metaCaption,
                    color = colors.inkSecondary
                )
                Text(
                    text = if (masked) "总额 ¥****" else "总额 ¥${MoneyFormatter.formatUnsigned(limitCents)}",
                    style = TraceTypography.monoCaption,
                    color = colors.inkMuted
                )
            }
        }
    }
}

@Composable
internal fun AccountDetailDialog(
    account: Account,
    masked: Boolean,
    observeTransactions: (Long) -> Flow<List<Transaction>>,
    onCalibrate: (Long) -> Unit,
    onEdit: () -> Unit,
    onArchive: () -> Unit,
    onClickTransaction: (Long) -> Unit,
    onDismiss: () -> Unit,
    initialCalibrateOpen: Boolean = false
) {
    val colors = LocalTraceColors.current
    val zone = remember { ZoneId.systemDefault() }
    val txs by observeTransactions(account.id).collectAsState(initial = emptyList())
    var showCalibrateBox by remember(account.id, initialCalibrateOpen) { mutableStateOf(initialCalibrateOpen) }
    var balanceInput by remember(account.balanceCents) {
        mutableStateOf(MoneyFormatter.formatSigned(account.balanceCents, showPlusForPositive = false).replace("¥", "").replace(",", ""))
    }
    var calibrateError by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(text = account.name, style = TraceTypography.titleMedium, color = colors.inkPrimary)
                        Text(text = accountTypeLabel(account.type), style = TraceTypography.metaCaption, color = colors.inkMuted)
                    }
                    Text(
                        text = "关闭",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        modifier = Modifier.applePressable(enableHaptic = true, onClick = onDismiss)
                    )
                }

                Text(
                    text = if (masked) "¥****" else MoneyFormatter.formatSigned(account.balanceCents, showPlusForPositive = false),
                    style = TraceTypography.displayAmount,
                    color = if (account.balanceCents < 0L && !masked) colors.warningRed else colors.inkPrimary
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearAttributeChip(
                        label = if (showCalibrateBox) "收起校准" else "校准余额",
                        highlighted = showCalibrateBox,
                        onClick = { showCalibrateBox = !showCalibrateBox }
                    )
                    LinearAttributeChip(
                        label = "编辑账户",
                        onClick = onEdit
                    )
                }

                if (showCalibrateBox) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceSub)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = balanceInput,
                            onValueChange = { balanceInput = it; calibrateError = null },
                            label = { Text("当前真实余额 (负债填负数)", style = TraceTypography.metaCaption) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.accentTeal,
                                unfocusedBorderColor = colors.hairline,
                                focusedTextColor = colors.inkPrimary,
                                unfocusedTextColor = colors.inkPrimary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        calibrateError?.let {
                            Text(text = it, style = TraceTypography.metaCaption, color = colors.warningRed)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.primaryCtaBg)
                                .applePressable(enableHaptic = true) {
                                    val trimmed = balanceInput.trim()
                                    val isNeg = trimmed.startsWith("-")
                                    val unsignedCents = MoneyFormatter.parseYuanToCents(trimmed.removePrefix("-"))
                                    if (unsignedCents == null) {
                                        calibrateError = "请输入有效金额"
                                    } else {
                                        onCalibrate(if (isNeg) -unsignedCents else unsignedCents)
                                        showCalibrateBox = false
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("应用余额", style = TraceTypography.sectionLabel, color = colors.primaryCtaText)
                        }
                    }
                }

                InsetDivider(startIndent = 0.dp, endIndent = 0.dp)

                Text(
                    text = "最近流水 (${txs.size})",
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary
                )
                if (txs.isEmpty()) {
                    Text(text = "暂无关联记录", style = TraceTypography.metaCaption, color = colors.inkMuted)
                } else {
                    txs.take(15).forEach { tx ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceSub)
                                .applePressable(enableHaptic = true) { onClickTransaction(tx.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = tx.merchant,
                                    style = TraceTypography.bodyPrimary,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = Instant.ofEpochMilli(tx.occurredAt).atZone(zone).format(AccountTxFmt),
                                    style = TraceTypography.metaCaption,
                                    color = colors.inkMuted
                                )
                            }
                            val amtText = MoneyFormatter.flow(tx.amountCents, tx.type, withSymbol = true)
                            Text(
                                text = if (masked) "¥****" else amtText,
                                style = TraceTypography.listAmount,
                                color = if (tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND) {
                                    colors.incomeGreen
                                } else {
                                    colors.inkPrimary
                                }
                            )
                        }
                    }
                }

                LongPressGuardButton(
                    text = "长按归档此账户",
                    holdingText = "继续按住以归档",
                    onConfirmed = onArchive
                )
            }
        }
    }
}

@Composable
internal fun AccountEditorDialog(
    initial: Account?,
    onDismiss: () -> Unit,
    onSave: (Account) -> Unit
) {
    val colors = LocalTraceColors.current
    val types = AccountType.entries
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var selectedType by remember { mutableStateOf(initial?.type ?: AccountType.DEBIT_CARD) }
    var balanceInput by remember {
        mutableStateOf(
            if (initial == null) "0"
            else MoneyFormatter.formatSigned(initial.balanceCents, showPlusForPositive = false).replace("¥", "").replace(",", "")
        )
    }
    var cardLast4 by remember { mutableStateOf(initial?.cardLast4 ?: "") }
    var creditLimitInput by remember {
        mutableStateOf(
            initial?.creditLimitCents?.let { MoneyFormatter.formatUnsigned(it).replace(",", "") } ?: "20000"
        )
    }
    var billingDayInput by remember { mutableStateOf(initial?.billingDay?.toString() ?: "5") }
    var repaymentDayInput by remember { mutableStateOf(initial?.repaymentDay?.toString() ?: "23") }
    var error by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (initial == null) "新增账户" else "编辑账户",
                    style = TraceTypography.titleMedium,
                    color = colors.inkPrimary
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = null },
                    label = { Text("账户名称", style = TraceTypography.metaCaption) },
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

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = "账户类型", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                    types.chunked(3).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            row.forEach { t ->
                                val active = t == selectedType
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) colors.primaryCtaBg else colors.surfaceSub)
                                        .border(
                                            TraceSpacing.HairlineWidth,
                                            if (active) colors.accentTeal else colors.hairline,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .applePressable(enableHaptic = true) { selectedType = t },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = accountTypeLabel(t),
                                        style = TraceTypography.metaCaption,
                                        color = if (active) colors.primaryCtaText else colors.inkPrimary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = balanceInput,
                        onValueChange = { balanceInput = it },
                        label = { Text("初始余额 (元)", style = TraceTypography.metaCaption) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
                        value = cardLast4,
                        onValueChange = { cardLast4 = it.filter { ch -> ch.isDigit() }.take(4) },
                        label = { Text("尾号 (可选)", style = TraceTypography.metaCaption) },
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

                if (selectedType == AccountType.CREDIT_CARD) {
                    OutlinedTextField(
                        value = creditLimitInput,
                        onValueChange = { creditLimitInput = it },
                        label = { Text("信用总额度 (元)", style = TraceTypography.metaCaption) },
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = billingDayInput,
                            onValueChange = { billingDayInput = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("账单日", style = TraceTypography.metaCaption) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
                            value = repaymentDayInput,
                            onValueChange = { repaymentDayInput = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("还款日", style = TraceTypography.metaCaption) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
                    }
                }

                error?.let {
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
                                if (name.isBlank()) {
                                    error = "请输入账户名称"
                                    return@applePressable
                                }
                                val trimmedBal = balanceInput.trim()
                                val isNeg = trimmedBal.startsWith("-")
                                val unsigned = MoneyFormatter.parseYuanToCents(trimmedBal.removePrefix("-"))
                                if (unsigned == null) {
                                    error = "余额格式无效"
                                    return@applePressable
                                }
                                val finalBal = if (isNeg) -unsigned else unsigned
                                val limitCents = if (selectedType == AccountType.CREDIT_CARD) {
                                    MoneyFormatter.parseYuanToCents(creditLimitInput)
                                } else null
                                val bDay = if (selectedType == AccountType.CREDIT_CARD) billingDayInput.toIntOrNull()?.coerceIn(1, 28) else null
                                val rDay = if (selectedType == AccountType.CREDIT_CARD) repaymentDayInput.toIntOrNull()?.coerceIn(1, 28) else null

                                onSave(
                                    Account(
                                        id = initial?.id ?: 0L,
                                        name = name.trim(),
                                        type = selectedType,
                                        cardLast4 = cardLast4.takeIf { it.isNotBlank() },
                                        balanceCents = finalBal,
                                        creditLimitCents = limitCents,
                                        billingDay = bDay,
                                        repaymentDay = rDay,
                                        isArchived = false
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

private fun accountTypeLabel(type: AccountType): String = when (type) {
    AccountType.WECHAT -> "微信支付"
    AccountType.ALIPAY -> "支付宝"
    AccountType.DEBIT_CARD -> "储蓄卡"
    AccountType.CREDIT_CARD -> "信用卡"
    AccountType.CAMPUS_CARD -> "校园卡"
    AccountType.CASH -> "现金"
}
