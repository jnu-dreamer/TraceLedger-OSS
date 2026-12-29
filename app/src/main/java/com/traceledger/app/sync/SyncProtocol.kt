package com.traceledger.app.sync

import com.traceledger.app.data.remote.CloudFailure
import com.traceledger.app.domain.backup.*
import kotlinx.serialization.Serializable

@Serializable
internal data class SyncCursor(val revision: Long, val ledger: LedgerBackupPayload)

@Serializable
internal data class SyncEntry(val revision: Long, val kind: String, val blob: String)

@Serializable
internal data class SyncBatch(val revision: Long, val entries: List<SyncEntry>)

@Serializable
internal data class PushBody(val base: Long, val kind: String, val blob: String)

@Serializable
internal data class Receipt(val revision: Long)

internal interface SyncTransport {
    fun get(after: Long): SyncBatch
    fun post(body: PushBody): Receipt
}

internal sealed interface SyncAttempt {
    class Ready(val cursor: SyncCursor) : SyncAttempt
    class Review(
        val current: LedgerBackupPayload,
        val remote: SyncCursor,
        val choices: List<String>,
        val whole: Boolean,
        val localChoice: LedgerBackupPayload,
        val remoteChoice: LedgerBackupPayload
    ) : SyncAttempt
}

/** 从加密检查点恢复，然后逐个应用后续增量。只在本地解密。 */
internal class SyncProtocol(private val remote: SyncTransport, private val password: String) {
    private fun fetch(previous: SyncCursor?): SyncCursor? {
        val after = previous?.revision ?: 0L
        val response = remote.get(after)
        require(response.revision >= after && response.entries.size <= 64)
        var head = previous
        for (entry in response.entries) {
            val last = head?.revision ?: 0L
            require(entry.revision > last && entry.revision <= response.revision)
            val clear = PortableBackup.decrypt(entry.blob, password)
            val data = when (entry.kind) {
                "snapshot" -> LedgerBackupSerializer.decodeJson(clear).getOrThrow()
                "delta" -> {
                    require(head != null && entry.revision == last + 1)
                    LedgerSync.apply(head.ledger, clear, last)
                }
                else -> throw IllegalArgumentException("未知的同步数据类型")
            }
            head = SyncCursor(entry.revision, data)
        }
        require(response.revision == (head?.revision ?: 0L))
        return head
    }

    fun publish(head: SyncCursor?, data: LedgerBackupPayload): SyncCursor {
        val revision = head?.revision ?: 0L
        if (head != null && LedgerSync.same(data, head.ledger)) {
            // 用户在冲突预览中等待时，其他设备可能已经继续写入。
            if (remote.get(revision).revision != revision) throw CloudFailure(409)
            return head
        }
        val next = data.copy(exportedAt = System.currentTimeMillis())
        fun send(snapshot: Boolean): Receipt {
            val content = if (snapshot) LedgerSync.snapshot(next)
                else LedgerSync.delta(requireNotNull(head).ledger, next, revision)
            val sealed = PortableBackup.encrypt(content, password)
            if (sealed.length > 16 * 1024 * 1024) throw CloudFailure(413)
            return remote.post(PushBody(revision, if (snapshot) "snapshot" else "delta", sealed))
        }
        val checkpoint = revision % 16L == 0L
        val result = try {
            send(checkpoint)
        } catch (e: CloudFailure) {
            if (checkpoint || e.status != 413) throw e
            send(true)
        }
        require(result.revision == revision + 1)
        return SyncCursor(result.revision, next)
    }

    fun exchange(previous: SyncCursor?, local: LedgerBackupPayload, requireExisting: Boolean = false): SyncAttempt {
        val head = fetch(previous)
        if (head == null) {
            // 解锁既有账本不是首次上传的授权。检查与拉取之间发现账本消失时停止。
            if (requireExisting) throw CloudFailure(409)
            return SyncAttempt.Ready(publish(null, local))
        }
        if (LedgerSync.same(head.ledger, local)) return SyncAttempt.Ready(head)
        if (previous == null) {
            return SyncAttempt.Review(local, head, listOf("首次连接"), true, local, head.ledger)
        }
        val decision = LedgerSync.merge(previous.ledger, local, head.ledger)
        if (decision.conflicts.isNotEmpty()) {
            val other = LedgerSync.merge(previous.ledger, local, head.ledger, preferRemote = true)
            val whole = decision.wholeLedger || other.wholeLedger
            return SyncAttempt.Review(local, head, decision.conflicts, whole,
                if (whole) local else decision.data, if (whole) head.ledger else other.data)
        }
        return SyncAttempt.Ready(if (LedgerSync.same(decision.data, head.ledger)) head else publish(head, decision.data))
    }
}
