package com.traceledger.app.sync

import com.traceledger.app.data.remote.CloudFailure
import com.traceledger.app.domain.backup.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SyncProtocolTest {
    private val tx = BackupTransactionDto(1,178,"EXPENSE",1,1,merchant="食堂",occurredAt=10,affectsBalance=false)
    private val empty = LedgerBackupPayload(exportedAt=23,
        accounts=listOf(BackupAccountDto(1,"现金","CASH",balanceCents=700)),
        categories=listOf(BackupCategoryDto(1,"餐饮","EXPENSE","food")))
    private val full = empty.copy(transactions=listOf(tx))
    private val entries = mutableListOf<SyncEntry>()
    private val transport = object : SyncTransport {
        override fun get(after: Long) = SyncBatch(entries.size.toLong(), entries.filter { it.revision>after })
        override fun post(body: PushBody): Receipt {
            if (body.base!=entries.size.toLong()) throw CloudFailure(409)
            assertFalse(body.blob.contains(tx.merchant))
            entries.add(SyncEntry(body.base+1,body.kind,body.blob))
            return Receipt(body.base+1)
        }
    }
    private val engine = SyncProtocol(transport,UUID.randomUUID().toString())
    @Test fun connectingToExistingLedgerNeverCreatesOneAfterItDisappears() {
        assertThrows(CloudFailure::class.java) { engine.exchange(null, full, requireExisting = true) }
        assertTrue(entries.isEmpty())
        engine.publish(null, full)
        assertTrue(engine.exchange(null, full, requireExisting = true) is SyncAttempt.Ready)
        assertEquals(1, entries.size)
    }
    @Test fun twoDevicesExchangeOnlyChangesAndRefuseStaleWrites() {
        val first=(engine.exchange(null,empty) as SyncAttempt.Ready).cursor
        val second=(engine.exchange(first,full) as SyncAttempt.Ready).cursor
        assertEquals(listOf("snapshot","delta"),entries.map { it.kind })
        val pulled=(engine.exchange(first,empty) as SyncAttempt.Ready).cursor
        assertEquals(second,pulled)
        assertEquals(2,entries.size)
        assertTrue(engine.exchange(null,empty) is SyncAttempt.Review)
        assertThrows(CloudFailure::class.java){ engine.publish(first,full) }
    }
    @Test fun conflictingChangesPauseUntilUserDecision() {
        val first=engine.publish(null,full)
        val changed=full.copy(transactions=listOf(tx.copy(note="另一端")))
        engine.publish(first,changed)
        val review=engine.exchange(first,empty) as SyncAttempt.Review
        assertEquals(2,entries.size)
        assertTrue(review.localChoice.transactions.isEmpty())
        assertTrue(LedgerSync.same(changed,review.remoteChoice))
        val chosen=engine.publish(review.remote,review.localChoice)
        assertEquals(3L,chosen.revision)
        assertTrue(chosen.ledger.transactions.isEmpty())
    }
    @Test fun badPasswordCannotCreateNewHead() {
        engine.publish(null,full)
        assertTrue(runCatching { SyncProtocol(transport,"wrong-secret").exchange(null,empty) }.isFailure)
        assertEquals(1,entries.size)
    }
}
