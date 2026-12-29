package com.traceledger.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.domain.backup.LedgerBackupPayload

@Composable
internal fun CloudSyncPanel(controller: CloudController, username: String, busy: Boolean, revision: Long?) {
    val application = LocalContext.current.applicationContext as TraceLedgerApplication
    val manager = application.ledgerSync
    val state by manager.ui.collectAsState()
    var opening by remember(username, controller) { mutableStateOf(false) }
    var password by remember(username, controller) { mutableStateOf("") }
    var confirmation by remember(username, controller) { mutableStateOf("") }
    var unlockExisting by remember(username, controller) { mutableStateOf(false) }
    val review = state.review
    var confirmRemote by remember(review) { mutableStateOf<Boolean?>(null) }
    val enabled = !busy && !state.busy
    CloudCard("多设备同步") {
        if (state.busy) Hint("正在核对账本…")
        else if (state.message.isNotBlank()) Hint(state.message)
        when {
            review != null -> {
                fun stats(data: LedgerBackupPayload) = data.transactions.size.toString() + " 笔 · " + data.accounts.size + " 个账户"
                Hint("本机 " + stats(review.current) + "　云端 " + stats(review.remote.ledger))
                if (review.whole) {
                    Hint("两份账本无法逐笔合并，请确认使用哪一整份。替换前会保留上次账本副本。")
                } else {
                    Hint("有 " + review.choices.size + " 项冲突。仅选择冲突项的保留方式，其余改动会合并。")
                    Hint(review.choices.take(4).joinToString("、"))
                    val first = review.choices.firstOrNull { it.startsWith("交易 #") }?.substringAfter("#")?.toLongOrNull()
                    if (first != null) {
                        fun summary(data: LedgerBackupPayload): String {
                            val row = data.transactions.find { it.id == first } ?: return "已删除"
                            return row.merchant.take(12) + " · " + row.amountCents.toBigDecimal().movePointLeft(2).toPlainString() +
                                " 元 · 分类 " + (data.categories.find { it.id == row.categoryId }?.name ?: "未分类") +
                                if (row.note.isBlank()) "" else " · " + row.note.take(15)
                        }
                        Hint("本机：" + summary(review.current))
                        Hint("云端：" + summary(review.remote.ledger))
                    }
                }
                CloudAction(if (review.whole) "使用云端账本" else "冲突项采用云端", enabled) { confirmRemote = true }
                CloudAction(if (review.whole) "保留本机并更新云端" else "冲突项保留本机", enabled) { confirmRemote = false }
                CloudAction("取消并关闭同步", enabled) { manager.disable() }
                if (confirmRemote != null) {
                    val remote = confirmRemote == true
                    AlertDialog(
                        onDismissRequest = { confirmRemote = null },
                        title = { Text(if (remote) "采用云端内容？" else "更新云端内容？") },
                        text = { Text(if (review.whole) "将替换另一端整份账本，变更会同步到其他设备。请先确认已备份重要记录。"
                            else "所有冲突项将以" + (if (remote) "云端" else "本机") + "为准，其他记录保留两端的改动。") },
                        confirmButton = { TextButton(onClick = { confirmRemote = null; manager.choose(remote, review) }) { Text("确认同步") } },
                        dismissButton = { TextButton(onClick = { confirmRemote = null }) { Text("返回核对") } }
                    )
                }
            }
            state.enabled -> {
                Hint("自动同步已开启 · 版本 " + state.revision + "。修改后自动上传，前台定期接收其他设备的修改。")
                CloudAction("立即同步", enabled, true) { manager.now() }
                CloudAction("关闭自动同步", enabled) { manager.disable() }
            }
            opening -> {
                if (unlockExisting) {
                    Hint("输入原同步密码即可连接。两端账本不同时会先让你核对。")
                } else {
                    Hint("将本机账本加密同步到 " + username + "。设置至少 8 位同步密码，遗失后无法找回。")
                }
                CloudInput("同步密码", password) { password = it }
                if (!unlockExisting) {
                    CloudInput("确认同步密码", confirmation) { confirmation = it }
                    if (confirmation.isNotEmpty() && confirmation != password) Hint("两次密码不一致")
                }
                Hint("同步密码由本机密钥保护，关闭同步或退出登录时移除。")
                CloudAction(if (unlockExisting) "解锁并同步" else "确认开启",
                    enabled && password.trim().length >= 8 && (unlockExisting || password == confirmation), true) {
                    manager.startWith(password, requireExisting = unlockExisting)
                    opening = false
                    password = ""
                    confirmation = ""
                }
                CloudAction("取消", enabled) { opening = false; password = ""; confirmation = "" }
            }
            else -> {
                val existing = revision != null && revision > 0
                when {
                    busy -> Hint("正在检查同步状态…")
                    existing -> Hint("已有第 " + revision + " 版云端账本。连接后自动同步，无需另做备份。")
                    revision == null -> Hint("暂时无法检查云端状态。请刷新，或确认已有同步账本后直接解锁。")
                    else -> Hint("开启后自动同步到网页和其他手机，日常记账无需手动上传。")
                }
                if (!busy) {
                    CloudAction(if (existing || revision == null) "连接已有账本" else "开启自动同步", enabled, true) {
                        unlockExisting = existing || revision == null
                        opening = true
                    }
                    if (revision == null) CloudAction("重新检查", enabled, onClick = controller::refresh)
                }
            }
        }
    }
}
