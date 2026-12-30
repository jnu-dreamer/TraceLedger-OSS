package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.core.designsystem.verticalFadingEdges
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.usecase.OcrAccountMatcher
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 截图核对只展示必要字段。正文可滚动，取消与确认始终留在底部。 */
@Composable
internal fun OcrReviewDialog(
    review: OcrReview,
    accounts: List<Account>,
    masked: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val colors = LocalTraceColors.current
    val draft = review.draft
    val form by review.form.collectAsState()
    val proposed = OcrAccountMatcher.newAccount(draft, accounts)
    val canCreate = proposed != null
    val validChoice = if (form.createAccount) canCreate else accounts.any { it.id == form.accountId }
    val enabled = form.canSubmit && validChoice
    val time = remember(draft.occurredAt) {
        Instant.ofEpochMilli(draft.occurredAt).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    }
    val method = draft.paymentMethodHint?.takeIf { it.isNotBlank() } ?: "未识别"
    val scroll = rememberScrollState()
    val inset = TraceSpacing.PageHorizontal
    val shape = TraceSpacing.cardShape(TraceSpacing.concentricInner(TraceSpacing.SheetRadius, inset))

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            dismissOnBackPress = !form.saving,
            dismissOnClickOutside = !form.saving,
            securePolicy = SecureFlagPolicy.Inherit
        )
    ) {
        GroupedSurfaceCard(radius = TraceSpacing.SheetRadius) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalFadingEdges(
                        topEdgeHeight = if (scroll.canScrollBackward) 12.dp else 0.dp,
                        bottomEdgeHeight = if (scroll.canScrollForward) 12.dp else 0.dp
                    )
                    .verticalScroll(scroll)
                    .padding(inset),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("核对截图", style = TraceTypography.titleMedium, color = colors.inkPrimary)
                Text(
                    text = MoneyFormatter.flow(draft.amountCents, draft.type, withSymbol = true, masked = masked),
                    style = TraceTypography.displayAmount,
                    color = if (draft.type == TransactionType.INCOME) colors.incomeGreen else colors.inkPrimary,
                    modifier = Modifier.widthIn(min = TraceSpacing.AmountMinWidth)
                )
                Text(time, style = TraceTypography.metaCaption, color = colors.inkSecondary)
                Text(
                    text = "付款方式  " + if (masked) method.map { if (it.isDigit()) '*' else it }.joinToString("") else method,
                    style = TraceTypography.bodySecondary,
                    color = colors.inkPrimary
                )
                OutlinedTextField(
                    value = form.merchant,
                    onValueChange = review::editMerchant,
                    enabled = !form.saving,
                    singleLine = true,
                    label = { Text("商户名称", style = TraceTypography.metaCaption) },
                    textStyle = TraceTypography.bodyPrimary,
                    shape = shape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accentTeal,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.inkPrimary,
                        unfocusedTextColor = colors.inkPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                if (form.merchant.isBlank()) {
                    Text("请填写商户名称", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                }
                if (!masked) review.imageUri?.let { OcrReviewPreview(it) }
                val names = remember(review) {
                    (draft.merchantAlternatives + draft.merchant)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                }
                names.filter { it != form.merchant.trim() }.forEach { name ->
                    Text(
                        text = "备选  $name",
                        style = TraceTypography.bodySecondary,
                        color = colors.accentTeal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().applePressable(enabled = !form.saving) {
                            review.editMerchant(name)
                        }.padding(vertical = 8.dp)
                    )
                }
                InsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                Text("记账账户", style = TraceTypography.sectionLabel, color = colors.inkSecondary)
                if (!validChoice) {
                    val reason = when {
                        accounts.isEmpty() && !canCreate -> "没有可用账户，请先在资产页添加账户。"
                        form.accountId != null || form.createAccount -> "账户已变更，请重新选择。"
                        proposed != null -> "没有匹配的${proposed.name}，请选择新建或使用已有账户。"
                        else -> "无法唯一匹配付款账户，请手动选择。"
                    }
                    Text(reason, style = TraceTypography.metaCaption, color = colors.inkSecondary)
                }
                Column(Modifier.selectableGroup()) {
                    if (proposed != null) {
                        AccountOption("新建${proposed.name}并记账", form.createAccount, !form.saving, review::selectNewAccount)
                    }
                    accounts.forEach { account ->
                        val tail = account.cardLast4?.takeUnless { masked || it.isBlank() }
                        AccountOption(
                            label = if (tail == null) account.name else "${account.name} · $tail",
                            checked = form.accountId == account.id,
                            enabled = !form.saving,
                            onSelect = { review.selectAccount(account.id) }
                        )
                    }
                }
            }
            InsetDivider(startIndent = inset, endIndent = inset)
            if (form.failed) {
                Text(
                    "保存失败，请核对账户后重试",
                    style = TraceTypography.bodySecondary,
                    color = colors.inkPrimary,
                    modifier = Modifier.padding(start = inset, top = 10.dp, end = inset)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(inset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "取消",
                    style = TraceTypography.bodyPrimary,
                    color = colors.inkSecondary,
                    modifier = Modifier.applePressable(enabled = !form.saving, onClick = onCancel)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
                Box(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .applePressable(enabled = enabled, onClick = onConfirm)
                        .background(if (enabled) colors.primaryCtaBg else colors.surfaceSub, shape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (form.saving) "保存中…" else "确认记账",
                        style = TraceTypography.bodyPrimary,
                        color = if (enabled) colors.primaryCtaText else colors.inkMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountOption(label: String, checked: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = LocalTraceColors.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics {
                role = Role.RadioButton
                selected = checked
            }
            .applePressable(enabled = enabled, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RadioButton(
            selected = checked,
            enabled = enabled,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = colors.accentTeal, unselectedColor = colors.inkMuted)
        )
        Text(label, style = TraceTypography.bodySecondary, color = colors.inkPrimary)
    }
}
