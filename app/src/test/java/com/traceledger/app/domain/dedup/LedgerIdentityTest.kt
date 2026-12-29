package com.traceledger.app.domain.dedup

import com.traceledger.app.domain.model.*
import com.traceledger.app.domain.parser.ParsedDraft
import org.junit.Assert.*
import org.junit.Test

class LedgerIdentityTest {
    private val engine = CrossChannelDeduplicator()
    private val accounts = listOf(
        Account(1, "微信", AccountType.WECHAT),
        Account(2, "借记卡", AccountType.DEBIT_CARD, "4097"),
        Account(3, "储蓄卡", AccountType.DEBIT_CARD, "7615")
    )
    private val old = Transaction(1, 4290, TransactionType.EXPENSE, 1, 2,
        merchant = "汐岸书店", occurredAt = 3470000, sourceChannel = CaptureChannel.CSV_IMPORT,
        dedupFingerprint = "wx:k")
    private val sms = ParsedDraft(4290, TransactionType.EXPENSE, "汐岸书店", "学习", "4097",
        sourceChannel = CaptureChannel.SMS, sourcePackage = "sms", ruleId = "sms",
        occurredAt = 3490000, sanitizedSnippet = "", dedupFingerprint = "sms:8")
    private val bill = sms.copy(sourceChannel = CaptureChannel.CSV_IMPORT, dedupFingerprint = "wx:q")
    private fun live(row: ParsedDraft = sms, tx: Transaction = old) = engine.evaluate(row, listOf(tx), accounts)
    private fun imported(row: ParsedDraft, tx: Transaction = old) = engine.matchForImport(row, listOf(tx), accounts)
    private fun plans(vararg txs: Transaction) = engine.planExistingCrossChannelMerges(txs.toList(), accounts)
    private val other = old.copy(id = 2, sourceChannel = CaptureChannel.SMS, dedupFingerprint = "sms:6")

    @Test fun distinctOrderEvenAtSameInstant() = assertEquals(ImportMatchDecision.CreateNew, imported(bill.copy(occurredAt = old.occurredAt)))
    @Test fun distinctOrderAfterTwoMinutes() = assertEquals(ImportMatchDecision.CreateNew, imported(bill.copy(occurredAt = 3590000)))
    @Test fun distinctPlatformsPreserveBoth() = assertEquals(ImportMatchDecision.CreateNew, imported(bill.copy(dedupFingerprint = "ali:q")))
    @Test fun exactOrderBeatsClockDrift() = assertTrue(imported(bill.copy(dedupFingerprint = "wx:k", occurredAt = 1)) is ImportMatchDecision.ExactDuplicate)
    @Test fun previouslyMergedSmsDoesNotSwallowNewOrder() = assertEquals(ImportMatchDecision.CreateNew, imported(bill, old.copy(sourceChannel = CaptureChannel.SMS)))
    @Test fun liveCardConflict() = assertEquals(MergeDecision.CreateNew, live(sms.copy(cardLast4 = "7615")))
    @Test fun liveMerchantConflict() = assertEquals(MergeDecision.CreateNew, live(sms.copy(merchant = "岩星药店")))
    @Test fun liveManualProtected() = assertEquals(MergeDecision.CreateNew, live(tx = old.copy(sourceChannel = CaptureChannel.MANUAL)))
    @Test fun liveTransfersProtected() = assertEquals(MergeDecision.CreateNew, live(sms.copy(type = TransactionType.TRANSFER), old.copy(type = TransactionType.TRANSFER)))
    @Test fun liveAmbiguityNeverPicksFirst() = assertEquals(MergeDecision.CreateNew, engine.evaluate(sms, listOf(old,old.copy(id = 2)), accounts))
    @Test fun liveAtBoundary() = assertTrue(live(sms.copy(occurredAt = 3380000)) is MergeDecision.MergeIntoExisting)
    @Test fun liveOutsideBoundary() = assertEquals(MergeDecision.CreateNew, live(sms.copy(occurredAt = 3379999)))
    @Test fun twoGenericNamesInsufficient() = assertEquals(MergeDecision.CreateNew, live(sms.copy(merchant = "银行卡消费"), old.copy(merchant = "微信支付")))
    @Test fun sameAmountWithOtherMerchantNeverAutomaticallyMerged() = assertFalse(imported(sms.copy(merchant = "林影文具店")) is ImportMatchDecision.MergeIntoExisting)
    @Test fun importCardConflict() = assertFalse(imported(sms.copy(cardLast4 = "7615")) is ImportMatchDecision.MergeIntoExisting)
    @Test fun officialIdTakesPriorityOverSms() = assertEquals("wx:q", (imported(bill, other) as ImportMatchDecision.MergeIntoExisting).mergedFingerprint)
    @Test fun batchManualProtected() = assertTrue(plans(old,other.copy(sourceChannel = CaptureChannel.MANUAL)).isEmpty())
    @Test fun batchCardConflict() = assertTrue(plans(old,other.copy(accountId = 3)).isEmpty())
    @Test fun batchMerchantConflict() = assertTrue(plans(old,other.copy(merchant = "晴禾便利店")).isEmpty())
    @Test fun batchThreeWayAmbiguity() = assertTrue(plans(old,other,old.copy(id = 3)).isEmpty())
    @Test fun batchNoLinkedRefundLoss() = assertTrue(plans(old,other,old.copy(id = 3, amountCents = 38, type = TransactionType.REFUND, linkedTransactionId = 2)).isEmpty())
    @Test fun batchNoTransferCollapse() = assertTrue(plans(old.copy(type = TransactionType.TRANSFER),other.copy(type = TransactionType.TRANSFER)).isEmpty())
    @Test fun batchBothSignedOrdersStaySeparate() = assertTrue(plans(old,other.copy(dedupFingerprint = "wx:q")).isEmpty())
}
