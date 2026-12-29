package com.traceledger.app.domain.backup

import org.junit.Assert.*
import org.junit.Test

class LedgerSyncTest {
    private val a = BackupTransactionDto(1,100,"EXPENSE",1,1,merchant="食堂",occurredAt=10)
    private val b = a.copy(id=2,merchant="奶茶",amountCents=200)
    private val base = LedgerBackupPayload(exportedAt=23,
        accounts=listOf(BackupAccountDto(1,"现金","CASH",balanceCents=700)),
        categories=listOf(BackupCategoryDto(1,"餐饮","EXPENSE","food")),
        transactions=listOf(a,b))
    private fun ledger(vararg tx: BackupTransactionDto) = base.copy(
        transactions=tx.toList(), exportedAt=45, accounts=listOf(base.accounts.first().copy(
            balanceCents=1000L-tx.filter { it.affectsBalance }.sumOf { it.amountCents })))
    @Test fun incrementalDeletesAndEditsRoundTrip() {
        val data=ledger(b.copy(amountCents=210))
        val patch=LedgerSync.delta(base,data,3)
        assertFalse("食堂" in patch)
        assertTrue("奶茶" in patch)
        assertEquals(data,LedgerSync.apply(base,patch,3))
        assertThrows(IllegalArgumentException::class.java) { LedgerSync.apply(base,patch,4) }
    }
    @Test fun ignoreExportTimeAndOrdering() {
        assertTrue(LedgerSync.same(base,ledger(b,a)))
    }
    @Test fun lostReceiptThenLocalEditDoesNotPostTwice() {
        // 首次上传已入库但响应中断，用户随即改了同一笔新交易的金额。
        val posted = a.copy(id=3,merchant="校车",occurredAt=987)
        val local = ledger(a,b,posted.copy(amountCents=180))
        val remote = ledger(a,b,posted)
        val review = LedgerSync.merge(base,local,remote)
        assertEquals(listOf("交易 #3"),review.conflicts)
        assertTrue(LedgerSync.same(local,review.data))
        assertTrue(LedgerSync.same(remote,LedgerSync.merge(base,local,remote,true).data))
    }
    @Test fun concurrentCreationOfDifferentAccountsDoesNotRedirectPayments() {
        val account = base.accounts.first().copy(id=2,balanceCents=0)
        val left = base.copy(accounts=base.accounts+account.copy(name="饭卡"))
        val right = base.copy(accounts=base.accounts+account.copy(name="储蓄卡",balanceCents=-100),
            transactions=base.transactions+a.copy(id=4,accountId=2))
        val result = LedgerSync.merge(base,left,right)
        assertTrue(result.wholeLedger)
        assertTrue(LedgerSync.same(result.data,left))
    }
    @Test fun independentTransfersKeepBothBalancesAndNetAssets() {
        val target=base.accounts.first().copy(id=2,balanceCents=0,name="钱包")
        val before=base.copy(accounts=base.accounts+target)
        val transfer=a.copy(id=3,type="TRANSFER",targetAccountId=2,amountCents=200)
        val left=before.copy(accounts=listOf(before.accounts.first().copy(balanceCents=500),target.copy(balanceCents=200)),
            transactions=before.transactions+transfer)
        val right=before.copy(accounts=listOf(before.accounts.first().copy(balanceCents=780),target),
            transactions=before.transactions+a.copy(id=4,amountCents=80,type="REFUND",linkedTransactionId=1))
        val result=LedgerSync.merge(before,left,right)
        assertTrue(result.conflicts.isEmpty())
        assertEquals(listOf(580L,200L),result.data.accounts.map{it.balanceCents})
    }
    @Test fun distinctEditsRebaseBalances() {
        val left=ledger(a.copy(amountCents=500),b)
        val right=ledger(a,b.copy(amountCents=300))
        val result=LedgerSync.merge(base,left,right)
        assertTrue(result.conflicts.isEmpty())
        assertEquals(200L,result.data.accounts.single().balanceCents)
        assertEquals(2,result.data.transactions.size)
    }
    @Test fun cannotSilentlyRestoreDeletedPayment() {
        val left=ledger(b)
        val right=ledger(a.copy(note="报销"),b.copy(merchant="便利店"))
        val result=LedgerSync.merge(base,left,right)
        assertEquals(1,result.conflicts.size)
        assertEquals("便利店",result.data.transactions.single().merchant)
        assertEquals(800L,result.data.accounts.single().balanceCents)
        val other=LedgerSync.merge(base,left,right,preferRemote=true)
        assertTrue(LedgerSync.same(right,other.data))
    }
    @Test fun simultaneousInsertsKeepBothAndRemapEvidence() {
        val x=a.copy(id=3,merchant="书店")
        val y=b.copy(id=3,merchant="车站")
        val evidence=BackupCaptureTraceDto(1,3,"SMS","sms","",1,"sample")
        val result=LedgerSync.merge(base,ledger(a,b,x).copy(captureTraces=listOf(evidence)),ledger(a,b,y))
        assertEquals(4,result.data.transactions.size)
        assertEquals(400L,result.data.accounts.single().balanceCents)
        assertEquals(result.data.transactions.first{it.merchant=="书店"}.id,result.data.captureTraces.single().transactionId)
    }
    @Test fun retainedHistoryNotCharged() {
        val x=a.copy(id=5,affectsBalance=false)
        val data=LedgerSync.merge(base,ledger(a,b,x),ledger(b)).data
        assertEquals(800L,data.accounts.single().balanceCents)
    }
    @Test fun duplicateDeltaRowsRejected() {
        val json="""{"base":2,"schemaVersion":1,"exportedAt":5,"upserts":{},"deletes":{"transactions":[1,1]}}"""
        assertThrows(IllegalArgumentException::class.java){ LedgerSync.apply(base,json,2) }
    }
    @Test fun calibrationSurvivesAnotherDeviceExpense() {
        val left=base.copy(accounts=listOf(base.accounts.first().copy(balanceCents=800)))
        val merged=LedgerSync.merge(base,left,ledger(a,b.copy(amountCents=201))).data
        assertEquals(799L,merged.accounts.single().balanceCents)
    }
}
