package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.sync.LedgerSyncManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.traceledger.app.core.designsystem.*
import com.traceledger.app.data.remote.AuthForm
import com.traceledger.app.data.remote.AuthMode
import com.traceledger.app.data.remote.DEFAULT_CLOUD_HOST
import com.traceledger.app.data.remote.isConfiguredCloudHost
import com.traceledger.app.data.remote.RecoveryCode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val cloudTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
private fun dateOf(seconds: Long) = cloudTime.format(Instant.ofEpochSecond(seconds))

/** 敏感输入只保留在当前页面的内存中，滚动或请求失败时保留，退出页面后清除。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudScreen(
    state: CloudState,
    controller: CloudController,
    onScan: () -> Unit,
    onPickInvite: () -> Unit,
    onImport: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val signedIn = state.username.isNotBlank()
    val manager = (LocalContext.current.applicationContext as TraceLedgerApplication).ledgerSync
    val sync by manager.ui.collectAsState()
    var lastRevision by remember(state.username) { mutableStateOf<Long?>(null) }
    var archive by remember(state.username) { mutableStateOf(false) }
    var security by remember(state.username) { mutableStateOf(false) }
    var advanced by remember(state.host) { mutableStateOf(false) }
    LaunchedEffect(sync.revision, signedIn) {
        if (signedIn && sync.enabled && sync.revision > 0) lastRevision = sync.revision
    }
    var details by remember(state.pin) { mutableStateOf(false) }
    var confirming by remember(state.username) { mutableStateOf("") }
    var form by remember(state.host, state.pin, state.entry, signedIn) {
        val invite = state.entry?.invite
        mutableStateOf(if (invite == null) AuthForm() else AuthForm(AuthMode.REGISTER, invite = invite))
    }
    var link by remember(state.entry, state.host, signedIn) { mutableStateOf<String?>(null) }
    var recovery by remember(state.username) { mutableStateOf<RecoveryCode?>(null) }
    if (signedIn) recovery?.let { RecoveryDialog(it) { recovery = null } }
    var checked by remember(state.username) { mutableStateOf(false) }
    LaunchedEffect(signedIn, state.busy) {
        if (signedIn && !state.busy && !checked) {
            checked = true
            if (state.syncRevision == null) controller.refresh()
        }
    }

    Column(modifier.fillMaxSize().imePadding().padding(horizontal = TraceSpacing.PageHorizontal)) {
        DetailHeader("同步与备份", onBack) {
            if (signedIn && !state.busy) HeaderAction("刷新", controller::refresh)
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accentTeal)
        if (state.message.isNotEmpty()) {
            Text(state.message, Modifier.padding(bottom = 10.dp), style = TraceTypography.bodySecondary,
                color = colors.inkSecondary)
        }
        LazyColumn(Modifier.weight(1f).verticalFadingEdges(), contentPadding = PaddingValues(top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(TraceSpacing.SectionGap)) {
            item {
                CloudCard(if (signedIn) state.username else state.host.ifEmpty { if (isConfiguredCloudHost(DEFAULT_CLOUD_HOST)) DEFAULT_CLOUD_HOST else "自托管站点" }) {
                    if (state.host.isEmpty()) {
                        Hint(if (state.canForget) "请先检查已有连接。" else if (!isConfiguredCloudHost(DEFAULT_CLOUD_HOST)) "请先导入服务器配置，再登录或注册。" else "与网页端共用账号")
                    } else {
                        if (signedIn) Hint(state.host)
                        val pin = state.pin
                        if (pin == null) Hint("HTTPS · 系统证书校验")
                        else {
                            CloudAction(if (details) "收起证书指纹" else "证书 SHA-256  ·  ${pin.take(12)}…") {
                                details = !details
                            }
                            if (details) Text(pin.chunked(16).joinToString("\n"),
                                color = colors.inkSecondary, style = TraceTypography.monoCaption)
                        }
                    }
                    if (!signedIn) {
                        val enabled = !state.busy && (state.host.isNotEmpty() || !state.canForget)
                        if (isConfiguredCloudHost(DEFAULT_CLOUD_HOST) && state.host.isNotEmpty() && state.host != DEFAULT_CLOUD_HOST) {
                            CloudAction("连接默认站点 $DEFAULT_CLOUD_HOST", enabled) {
                                controller.join { "traceledger://join" }
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            CloudAction("扫码注册", enabled, onClick = onScan)
                            CloudAction("识别图片", enabled, onClick = onPickInvite)
                            CloudAction(if (link == null) "粘贴链接" else "收起链接", enabled) {
                                link = if (link == null) "" else null
                            }
                        }
                        link?.let { value ->
                            CloudInput("完整邀请链接", value) { link = it }
                            CloudAction("验证并导入邀请", enabled && value.isNotBlank(), true) {
                                controller.join { value }
                            }
                        }
                        CloudAction(if (advanced) "收起连接设置" else "其他服务器", !state.busy) { advanced = !advanced }
                        if (advanced) CloudAction(if (state.host.isEmpty()) "导入连接文件" else "更换连接文件", enabled, onClick = onImport)
                    }
                }
            }
            if ((state.host.isNotEmpty() || !state.canForget) && !signedIn) {
                item {
                    AccountForm(form, state.busy, {
                        if (form.mode != it.mode) controller.clearFormMessage()
                        form = it
                    }, controller::authenticate)
                }
            }
            if (signedIn) {
                item {
                    CloudSyncPanel(controller, state.username, state.busy, state.syncRevision?.takeIf { it > 0 } ?: lastRevision ?: state.syncRevision)
                }
                item {
                    CloudCard("手动备份 · ${state.versions.size} 份") {
                        Hint("需要保留某一时点的副本时再使用。恢复前可以先预览。")
                        CloudAction(if (archive) "收起备份" else "新建或查看备份") {
                            archive = !archive
                            confirming = ""
                        }
                    }
                }
                if (archive) {
                    item { BackupForm(state.busy, controller, manager) }
                    item {
                        Hint("历史备份  ·  ${state.versions.size} / 20  ·  共用 128 MiB")
                        if (!state.busy && state.versions.isEmpty()) Hint("暂无已加载的版本，手动上传后可在这里恢复。")
                    }
                    items(state.versions, key = { "v" + it.id }) { version ->
                        CloudCard(dateOf(version.created)) {
                            Hint("${(version.bytes + 1023) / 1024} KiB  ·  SHA-256  ${version.sha256.take(12)}…")
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                CloudAction("解密预览", !state.busy) { controller.restore(version, manager) }
                                CloudAction(if (confirming == version.id) "取消" else "删除版本", !state.busy) {
                                    confirming = if (confirming == version.id) "" else version.id
                                }
                            }
                            if (confirming == version.id && !state.busy) {
                                LongPressGuardButton("长按永久删除此版本") {
                                    confirming = ""
                                    controller.delete(version)
                                }
                            }
                        }
                    }
                }
                item {
                    CloudCard("账号与安全") {
                        CloudAction(if (security) "收起安全设置" else "登录设备、恢复码与退出登录") { security = !security }
                    }
                }
                if (security) {
                    item { Hint("登录设备  ·  ${state.devices.size}") }
                    items(state.devices, key = { "d" + it.id }) { device ->
                        CloudCard(device.device + if (device.current) "  ·  本机" else "") {
                            Hint("${dateOf(device.created)} 登录\n${dateOf(device.expires)} 到期")
                            if (!device.current && !state.busy) LongPressGuardButton("长按撤销此登录") {
                                controller.revoke(device)
                            }
                        }
                    }
                    item {
                        CloudCard("账号恢复码") {
                            Hint("有效期 30 天，仅限一次。生成新码后旧码立即失效。请单独保管，恢复码不能解密旧备份。")
                            if (!state.busy) LongPressGuardButton("长按生成并替换恢复码") {
                                controller.issueRecoveryCode { recovery = it }
                            }
                        }
                    }
                }
            }
            if (state.canForget && (!signedIn || security)) {
                item {
                    CloudCard("本机连接") {
                        if (signedIn) CloudAction("退出登录", !state.busy, onClick = controller::logout)
                        Hint("清除连接会移除本机凭据并保留账本。离线清除后，原会话需在其他设备撤销或等待到期。")
                        if (!state.busy) LongPressGuardButton("长按清除本机连接", onConfirmed = controller::forget)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountForm(form: AuthForm, busy: Boolean, change: (AuthForm) -> Unit, submit: (AuthForm) -> Unit) {
    val reset = form.mode == AuthMode.RESET
    val register = form.mode == AuthMode.REGISTER
    val action = if (reset) "重置登录密码" else if (register) "注册并登录" else "登录"
    CloudCard(action) {
        if (reset) {
            Hint("可使用自行保存的恢复码，或线下核验身份后由管理员签发的 10 分钟临时码。")
            Hint("重置后所有设备将退出登录。仅更改登录密码，无法找回旧备份的解密密码。")
        }
        if (register || reset) Hint("账号为 3 至 32 位字母、数字或下划线。密码为 12 至 128 个字符。")
        CloudInput("账号", form.name, false) { change(form.copy(name = it)) }
        if (form.name.isNotEmpty() && !form.nameValid) Hint("账号需为 3 至 32 位字母、数字或下划线")
        if (register) {
            CloudInput("一次性邀请码（27 位）", form.invite) { change(form.copy(invite = it.trim())) }
            if (form.invite.isNotEmpty() && !form.inviteValid) Hint("请输入完整的 27 位邀请码，仅支持字母、数字、下划线和短横线")
        }
        if (reset) {
            CloudInput("恢复码（32 位）", form.recovery) { change(form.copy(recovery = it.trim())) }
            if (form.recovery.isNotEmpty() && !form.recoveryValid) Hint("请核对 32 位恢复码")
        }
        CloudInput(if (reset) "新登录密码" else "登录密码", form.password) { change(form.copy(password = it)) }
        if (form.password.isNotEmpty() && !form.passwordValid) Hint("密码长度应为 12 至 128 个字符")
        if (register || reset) {
            CloudInput("确认登录密码", form.confirmation) { change(form.copy(confirmation = it)) }
            if (form.confirmation.isNotEmpty() && form.password != form.confirmation) Hint("两次输入的密码不一致")
        }
        CloudAction(action, !busy && form.valid, true) { submit(form) }
        if (register || reset) CloudAction("返回登录", !busy) { change(form.switchTo(AuthMode.LOGIN)) }
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CloudAction("用邀请码注册", !busy) { change(form.switchTo(AuthMode.REGISTER)) }
            CloudAction("忘记密码", !busy) { change(form.switchTo(AuthMode.RESET)) }
        }
    }
}

@Composable
private fun RecoveryDialog(result: RecoveryCode, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("请保存单次恢复码") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("此码只显示一次，请存入密码管理器，勿发给他人。")
                SelectionContainer { Text(result.code, style = TraceTypography.monoCaption) }
                Text("有效至 ${dateOf(result.expires)}。仅用于重置登录密码，不能解密备份。")
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("已保存，关闭") } }
    )
}

@Composable
private fun BackupForm(busy: Boolean, controller: CloudController, manager: LedgerSyncManager) {
    val sync by manager.ui.collectAsState()
    val reuse = sync.enabled && sync.review == null
    var expanded by remember { mutableStateOf(false) }
    CloudCard("加密备份") {
        Hint("手动备份包含账户、交易、原始证据和规则，单份上限 16 MiB。")
        if (!expanded) {
            if (reuse) {
                Hint("用现有同步密码加密本次副本，恢复时仍需保管好该密码。")
                CloudAction("沿用同步密码并备份", !busy && !sync.busy, true) { controller.uploadWithSync(manager) }
            }
            CloudAction(if (reuse) "另设备份密码" else "新建备份", !busy, !reuse) { expanded = true }
        } else {
            var first by remember { mutableStateOf("") }
            var second by remember { mutableStateOf("") }
            Hint("请单独设置至少 8 位的备份密码，勿与登录密码相同。备份密码仅在本机使用，遗失无法找回。")
            CloudInput("备份密码", first) { first = it }
            CloudInput("重复备份密码", second) { second = it }
            if (second.isNotEmpty() && first != second) Hint("两次输入的密码不一致")
            CloudAction("加密并上传", !busy && first.trim().length >= 8 && first == second, true) {
                controller.upload(first)
                expanded = false
            }
            CloudAction("取消") { expanded = false }
        }
    }
}

@Composable
internal fun CloudInput(label: String, value: String, secret: Boolean = true, change: (String) -> Unit) {
    val colors = LocalTraceColors.current
    OutlinedTextField(
        value, change, modifier = Modifier.fillMaxWidth(), singleLine = true,
        textStyle = TraceTypography.bodyPrimary,
        label = { Text(label, style = TraceTypography.bodySecondary) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.inkPrimary, unfocusedTextColor = colors.inkPrimary,
            focusedBorderColor = colors.accentTeal, unfocusedBorderColor = colors.inkMuted,
            focusedLabelColor = colors.accentTeal, unfocusedLabelColor = colors.inkSecondary,
            cursorColor = colors.accentTeal
        )
    )
}

@Composable
internal fun CloudCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    GroupedSurfaceCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = TraceTypography.titleMedium, color = LocalTraceColors.current.inkPrimary)
            content()
        }
    }
}

@Composable
internal fun Hint(text: String) {
    Text(text, style = TraceTypography.bodySecondary, color = LocalTraceColors.current.inkSecondary)
}

@Composable
internal fun CloudAction(text: String, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    val colors = LocalTraceColors.current
    val base = Modifier.applePressable(enabled, enableHaptic = true, onClick = onClick)
    val modifier = if (primary) base.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(colors.primaryCtaBg.copy(alpha = if (enabled) 1f else 0.30f)) else base
    Box(modifier.heightIn(min = if (primary) 48.dp else 40.dp), contentAlignment = Alignment.Center) {
        Text(text, style = TraceTypography.bodyPrimary,
            color = if (primary) colors.primaryCtaText else if (enabled) colors.accentTeal else colors.inkMuted)
    }
}
