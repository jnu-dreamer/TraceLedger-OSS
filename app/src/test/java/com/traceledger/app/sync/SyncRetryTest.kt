package com.traceledger.app.sync

import com.traceledger.app.data.remote.CloudFailure
import com.traceledger.app.domain.backup.BackupAccountDto
import com.traceledger.app.domain.backup.BackupCategoryDto
import com.traceledger.app.domain.backup.BackupTransactionDto
import com.traceledger.app.domain.backup.LedgerBackupPayload
import com.traceledger.app.domain.backup.LedgerSync
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 模拟服务端写入后回执丢失，本机仍持有离线时的游标和自增编号。 */
class SyncRetryTest {
    private val entries = mutableListOf<SyncEntry>()
    private var loseReceipt = false
    private val transport = object : SyncTransport {
        override fun get(after: Long) =
            SyncBatch(entries.size.toLong(), entries.filter { it.revision > after })

        override fun post(body: PushBody): Receipt {
            if (body.base != entries.size.toLong()) throw CloudFailure(409)
            entries += SyncEntry(body.base + 1, body.kind, body.blob)
            if (loseReceipt) throw IOException()
            return Receipt(body.base + 1)
        }
    }
    private val protocol = SyncProtocol(transport, UUID.randomUUID().toString())
    private val base = LedgerBackupPayload(
        exportedAt = 1,
        accounts = listOf(BackupAccountDto(1, "现金", "CASH", balanceCents = 1000)),
        categories = listOf(BackupCategoryDto(1, "日用", "EXPENSE", "shopping"))
    )
    private val row = BackupTransactionDto(1, 100, "EXPENSE", 1, 1, merchant = "甲", occurredAt = 10)
    private val local = base.copy(
        accounts = listOf(base.accounts.single().copy(balanceCents = 900)),
        transactions = listOf(row)
    )

    @Test
    fun lostReceiptAfterRenumberingCannotPublishTheSamePaymentAgain() {
        val before = protocol.publish(null, base)
        val other = local.copy(transactions = listOf(row.copy(merchant = "乙", occurredAt = 20)))
        protocol.publish(before, other)
        loseReceipt = true
        assertThrows(IOException::class.java) { protocol.exchange(before, local) }
        loseReceipt = false
        assertEquals(3, entries.size)

        val retry = protocol.exchange(before, local)
        assertEquals(3, entries.size)
        assertTrue(retry is SyncAttempt.Review)
        val review = retry as SyncAttempt.Review
        assertTrue(review.whole)
        assertTrue(LedgerSync.same(local, review.localChoice))
        assertEquals(2, review.remoteChoice.transactions.size)
        assertEquals(setOf("乙", "甲"), review.remoteChoice.transactions.map { it.merchant }.toSet())
        assertEquals(800L, review.remoteChoice.accounts.single().balanceCents)
        assertEquals(3L, protocol.publish(review.remote, review.remoteChoice).revision)
        assertEquals(3, entries.size)
    }

    @Test
    fun historicalPaymentWithSameMerchantAndTimeDoesNotBlockIndependentInserts() {
        val extra = row.copy(id = 2)
        val left = local.copy(
            accounts = listOf(base.accounts.single().copy(balanceCents = 800)),
            transactions = listOf(row, extra)
        )
        val right = left.copy(transactions = listOf(row, extra.copy(merchant = "乙")))
        val result = LedgerSync.merge(local, left, right)
        assertTrue(result.conflicts.isEmpty())
        assertEquals(3, result.data.transactions.size)
        assertEquals(700L, result.data.accounts.single().balanceCents)
    }

    @Test
    fun neitherChoiceCanCommitAfterHeadChangesDuringReview() {
        val before = protocol.publish(null, local)
        val other = local.copy(transactions = listOf(row.copy(note = "远端修改")))
        val remote = protocol.publish(before, other)
        val review = protocol.exchange(before, base) as SyncAttempt.Review
        protocol.publish(remote, other.copy(transactions = listOf(row.copy(note = "再次修改"))))

        for (choice in listOf(review.remoteChoice, review.localChoice)) {
            val failure = assertThrows(CloudFailure::class.java) {
                protocol.publish(review.remote, choice)
            }
            assertEquals(409, failure.status)
        }
        assertEquals(3, entries.size)
    }

    @Test
    fun lostReceiptWithoutRenumberingConvergesWithoutPrompt() {
        val before = protocol.publish(null, base)
        loseReceipt = true
        assertThrows(IOException::class.java) { protocol.exchange(before, local) }
        loseReceipt = false
        val retry = protocol.exchange(before, local) as SyncAttempt.Ready
        assertTrue(LedgerSync.same(local, retry.cursor.ledger))
        assertEquals(2, entries.size)
    }
}
