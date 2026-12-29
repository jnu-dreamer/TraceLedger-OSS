package com.traceledger.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.*

/** 所有覆盖操作统一经过预览和长按。密码只保留在对话框生命周期内。 */
@Composable
internal fun LedgerActionDialog(maintenance: LedgerMaintenance, masked: Boolean) {
    val current by maintenance.action.collectAsState()
    val request = current ?: return
    val context = LocalContext.current.applicationContext
    val colors = LocalTraceColors.current
    var password by remember(request) { mutableStateOf("") }
    var repeatPassword by remember(request) { mutableStateOf("") }
    val isExport = request is LedgerAction.Export
    val title = when (request) {
        LedgerAction.Busy -> "正在处理账本"
        is LedgerAction.Export -> "加密备份"
        is LedgerAction.Unlock -> "打开加密备份"
        is LedgerAction.Restore -> "恢复预览"
        is LedgerAction.Reset -> "重置账本"
        is LedgerAction.Merge -> "核对 ${request.plans.size} 组合并"
        is LedgerAction.Message -> "账本管理"
    }
    Dialog(onDismissRequest = maintenance::cancel) {
        GroupedSurfaceCard {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(title, color = colors.inkPrimary, style = TraceTypography.titleLarge)
                if (request == LedgerAction.Busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accentTeal)
                    return@Column
                }
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val text = when (request) {
                        is LedgerAction.Export -> "包含账户、账单、原始证据与规则。设置至少 8 位密码，遗失后无法找回。"
                        is LedgerAction.Unlock -> "解密后可先核对笔数和账户。"
                        is LedgerAction.Restore -> "将用 ${request.incoming.accounts.size} 个账户、${request.incoming.transactions.size} 笔交易替换当前 ${request.previous.transactions.size} 笔。\n本机会加密保存替换前的账本，覆盖上次安全副本。若已开启自动同步，恢复结果也会同步至其他设备。"
                        is LedgerAction.Reset -> "将清除 ${request.previous.transactions.size} 笔流水、账户、分类、预算、规则和审计，重建默认账本。保留应用设置与本机加密副本。审计记录不支持恢复。"
                        is LedgerAction.Merge -> "每组保留一笔，合并来源并回退重复扣款。取消可保留全部原记录。"
                        is LedgerAction.Message -> request.text
                        else -> ""
                    }
                    Text(text, color = colors.inkSecondary, style = TraceTypography.bodyPrimary)
                    if (request is LedgerAction.Merge) {
                        val transactions = remember(request) { request.previous.transactions.associateBy { it.id } }
                        val accounts = remember(request) { request.previous.accounts.associateBy { it.id } }
                        for (plan in request.plans) {
                            val a = transactions.getValue(plan.keeperId)
                            val b = transactions.getValue(plan.absorbedId)
                            val amount = if (masked) "****" else "¥" + MoneyFormatter.formatUnsigned(a.amountCents)
                            Text("${a.merchant} + ${b.merchant}  ·  $amount\n归入 ${accounts[plan.mergedAccountId]?.name ?: "原账户"}",
                                color = colors.inkPrimary, style = TraceTypography.metaCaption)
                        }
                    }
                    if (isExport || request is LedgerAction.Unlock) {
                        val inputColors = OutlinedTextFieldDefaults.colors(focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary, focusedBorderColor = colors.accentTeal,
                            focusedLabelColor = colors.accentTeal, unfocusedLabelColor = colors.inkSecondary)
                        OutlinedTextField(password, { password = it }, singleLine = true, colors = inputColors,
                            label = { Text("备份密码") }, visualTransformation = PasswordVisualTransformation())
                        if (isExport) OutlinedTextField(repeatPassword, { repeatPassword = it }, singleLine = true,
                            colors = inputColors, label = { Text("重复密码") }, visualTransformation = PasswordVisualTransformation())
                    }
                }
                when (request) {
                    is LedgerAction.Export -> TextButton(
                        enabled = password.trim().length >= 8 && password == repeatPassword,
                        onClick = { maintenance.export(context, request, password) }
                    ) { Text("加密并保存") }
                    is LedgerAction.Unlock -> TextButton(enabled = password.isNotBlank(),
                        onClick = { maintenance.unlock(request, password) }) { Text("解密预览") }
                    is LedgerAction.Message -> Unit
                    else -> LongPressGuardButton(
                        text = when (request) {
                            is LedgerAction.Merge -> "长按合并"
                            is LedgerAction.Reset -> "长按重置"
                            else -> "长按覆盖恢复"
                        }, holdingText = "继续按住确认", onConfirmed = { maintenance.confirm(context, request) })
                }
                TextButton(onClick = maintenance::cancel) {
                    Text(if (request is LedgerAction.Message) "完成" else "取消", color = colors.inkSecondary)
                }
            }
        }
    }
}
