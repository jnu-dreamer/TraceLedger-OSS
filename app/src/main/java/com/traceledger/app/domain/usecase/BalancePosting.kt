package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType

/** 正向记账、修改与撤销共用一份分录。缺少转入方的历史划转只作流水。 */
object BalancePosting {
    fun deltas(tx: Transaction, revert: Boolean = false): Map<Long, Long> {
        if (!tx.affectsBalance || tx.amountCents == 0L) return emptyMap()
        require(tx.amountCents > 0)
        val amount = if (revert) -tx.amountCents else tx.amountCents
        return when (tx.type) {
            TransactionType.EXPENSE -> mapOf(tx.accountId to -amount)
            TransactionType.INCOME, TransactionType.REFUND -> mapOf(tx.accountId to amount)
            TransactionType.TRANSFER -> {
                val to = tx.targetAccountId ?: return emptyMap()
                if (to == tx.accountId) return emptyMap()
                mapOf(tx.accountId to -amount, to to amount)
            }
        }
    }

    /** 保留余额时不能单独改变已入账流水的扣款方，否则删除会回补到错误账户。 */
    fun mergeAccount(old: Transaction, proposed: Long, adjustBalances: Boolean): Long =
        if (!adjustBalances && old.affectsBalance) old.accountId else proposed
}
