package com.traceledger.app.ui

import android.content.Context
import android.net.Uri
import com.traceledger.app.data.local.LocalRollback
import com.traceledger.app.domain.backup.LedgerBackupPayload
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.PortableBackup
import com.traceledger.app.domain.dedup.CrossChannelDeduplicator
import com.traceledger.app.domain.dedup.CrossChannelMergePlan
import com.traceledger.app.domain.repository.LedgerRepository
import com.traceledger.app.sync.LedgerSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface LedgerAction {
    data object Busy : LedgerAction
    data class Export(val target: Uri) : LedgerAction
    data class Unlock(val encoded: String) : LedgerAction
    data class Restore(val previous: LedgerBackupPayload, val incoming: LedgerBackupPayload) : LedgerAction
    data class Reset(val previous: LedgerBackupPayload) : LedgerAction
    data class Merge(val previous: LedgerBackupPayload, val plans: List<CrossChannelMergePlan>) : LedgerAction
    data class Message(val text: String) : LedgerAction
}

/**
 * 将文件选择、解密、预览和确认拆开。用户看到的快照必须仍与数据库一致，
 * 才能覆盖或合并。大文件读写与密钥派生在后台线程执行。
 */
internal class LedgerMaintenance(
    private val repository: LedgerRepository,
    private val scope: CoroutineScope,
    private val onChanged: (String, suspend () -> Unit) -> Unit
) {
    private val pending = MutableStateFlow<LedgerAction?>(null)
    val action = pending.asStateFlow()

    fun cancel() {
        if (pending.value != LedgerAction.Busy) pending.value = null
    }

    private fun work(failure: String, block: suspend () -> LedgerAction?) {
        if (pending.value == LedgerAction.Busy) return
        pending.value = LedgerAction.Busy
        scope.launch {
            pending.value = try {
                withContext(Dispatchers.IO) { block() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                LedgerAction.Message(failure)
            }
        }
    }

    fun exportTo(uri: Uri) { pending.value = LedgerAction.Export(uri) }

    fun export(context: Context, request: LedgerAction.Export, password: String) {
        work("未能导出。请检查存储空间和写入权限。") {
            val data = repository.exportBackupPayload()
            LedgerBackupSerializer.validate(data)
            val content = PortableBackup.encrypt(LedgerBackupSerializer.encodeJson(data), password)
            requireNotNull(context.contentResolver.openOutputStream(request.target, "wt")).use {
                it.write(content.toByteArray())
            }
            LedgerAction.Message("已加密导出 ${data.transactions.size} 笔交易。请妥善保管密码。")
        }
    }

    private suspend fun preview(json: String): LedgerAction {
        val incoming = LedgerBackupSerializer.decodeJson(json).getOrThrow()
        return LedgerAction.Restore(repository.exportBackupPayload(), incoming)
    }

    /** 只接收已校验的密文，禁止云端数据直接覆盖本地账本。 */
    fun openCloud(encoded: String, decrypted: String? = null) {
        require(encoded.startsWith(PortableBackup.HEADER))
        check(pending.value == null)
        if (decrypted == null) pending.value = LedgerAction.Unlock(encoded)
        else work("备份内容无法解析，当前账本未改变。") { preview(decrypted) }
    }

    fun open(context: Context, uri: Uri) {
        work("备份不完整、格式不兼容或文件过大。当前账本未改变。") {
            val text = requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { reader ->
                val buf = CharArray(8192)
                buildString {
                    while (true) {
                        val n = reader.read(buf)
                        if (n == -1) break
                        require(length + n <= 32 * 1024 * 1024)
                        append(buf, 0, n)
                    }
                }
            }
            if (text.startsWith(PortableBackup.HEADER)) LedgerAction.Unlock(text) else preview(text)
        }
    }

    fun unlock(request: LedgerAction.Unlock, password: String) {
        work("密码不正确或备份损坏。当前账本未改变。") {
            preview(PortableBackup.decrypt(request.encoded, password))
        }
    }

    fun rollback(context: Context) {
        work("没有可用的本机安全副本。") { preview(LocalRollback(context).read()) }
    }

    /** 只打开冲突前云端账本的预览，不直接替换本机数据。 */
    fun previewConflict(manager: LedgerSyncManager) {
        work("无法读取冲突副本，请确认已登录原账号。") { preview(manager.readConflictCopy()) }
    }

    fun reset() {
        work("无法读取当前账本。") { LedgerAction.Reset(repository.exportBackupPayload()) }
    }

    fun planMerge() {
        work("未能生成合并预览。") {
            val before = repository.exportBackupPayload()
            val plans = CrossChannelDeduplicator().planExistingCrossChannelMerges(
                repository.getAllTransactionsSnapshot(), repository.getAccountsSnapshot()
            )
            if (plans.isEmpty()) LedgerAction.Message("没有可安全配对的跨渠道账单。")
            else LedgerAction.Merge(before, plans)
        }
    }

    private suspend fun ensureUnchanged(expected: LedgerBackupPayload) {
        check(repository.exportBackupPayload().copy(exportedAt = expected.exportedAt) == expected)
    }

    /** 旧账本写入本机加密副本后才允许改库。撤销不覆盖后来产生的新交易。 */
    fun confirm(context: Context, request: LedgerAction) {
        val before = when (request) {
            is LedgerAction.Restore -> request.previous
            is LedgerAction.Reset -> request.previous
            is LedgerAction.Merge -> request.previous
            else -> return
        }
        work("未能保存安全副本或账本已有变化，操作未执行。请重新预览。") {
            val (message, after) = repository.atomically {
                ensureUnchanged(before)
                LedgerBackupSerializer.validate(before)
                LocalRollback(context).save(LedgerBackupSerializer.encodeJson(before))
                val message = when (request) {
                    is LedgerAction.Restore -> {
                        repository.restoreBackupPayload(request.incoming)
                        "已恢复 ${request.incoming.transactions.size} 笔交易"
                    }
                    is LedgerAction.Reset -> {
                        repository.resetLedger()
                        "账本已重置"
                    }
                    is LedgerAction.Merge -> {
                        val n = repository.executeCrossChannelMergePlans(request.plans)
                        check(n == request.plans.size)
                        "已合并 $n 组交易"
                    }
                    else -> error("无效操作")
                }
                message to repository.exportBackupPayload()
            }
            withContext(Dispatchers.Main) {
                onChanged(message) {
                    repository.atomically {
                        ensureUnchanged(after)
                        repository.restoreBackupPayload(before)
                    }
                }
            }
            null
        }
    }
}
