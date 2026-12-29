package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType.*
import org.junit.Assert.*
import org.junit.Test

class BalancePostingTest {
    private val spend = Transaction(amountCents = 145, type = EXPENSE, categoryId = 1, accountId = 3,
        merchant = "公交", occurredAt = 1)
    @Test fun spendChargesSource() = assertEquals(mapOf(3L to -145L), BalancePosting.deltas(spend))
    @Test fun incomeReversalDebits() = assertEquals(mapOf(3L to -145L), BalancePosting.deltas(spend.copy(type = INCOME), true))
    @Test fun refundCredits() = assertEquals(mapOf(3L to 145L), BalancePosting.deltas(spend.copy(type = REFUND)))
    @Test fun historyDeletionDoesNothing() = assertTrue(BalancePosting.deltas(spend.copy(affectsBalance = false), true).isEmpty())
    @Test fun transferRequiresDestination() = assertTrue(BalancePosting.deltas(spend.copy(type = TRANSFER)).isEmpty())
    @Test fun transferPostsToBoth() = assertEquals(mapOf(3L to -145L, 5L to 145L), BalancePosting.deltas(spend.copy(type = TRANSFER, targetAccountId = 5)))
    @Test fun selfTransferIgnored() = assertTrue(BalancePosting.deltas(spend.copy(type = TRANSFER, targetAccountId = 3)).isEmpty())
    @Test fun preserveDoesNotReassignPostedPayment() = assertEquals(3L, BalancePosting.mergeAccount(spend, 4, false))
    @Test fun enrichmentOfHistoryIsSafe() = assertEquals(4L, BalancePosting.mergeAccount(spend.copy(affectsBalance = false), 4, false))
    @Test fun relocationWithPostingAllowed() = assertEquals(4L, BalancePosting.mergeAccount(spend, 4, true))
}
