package com.traceledger.app.data.repository

import androidx.room.withTransaction
import com.traceledger.app.domain.usecase.BalancePosting
import com.traceledger.app.data.local.AccountEntity
import com.traceledger.app.data.local.BudgetEntity
import com.traceledger.app.data.local.CaptureTraceEntity
import com.traceledger.app.data.local.CategoryEntity
import com.traceledger.app.data.local.MerchantRuleEntity
import com.traceledger.app.data.local.TraceLedgerDatabase
import com.traceledger.app.data.local.toDomain
import com.traceledger.app.data.local.toEntity
import com.traceledger.app.domain.backup.LedgerBackupPayload
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.toBackupDto
import com.traceledger.app.domain.backup.toDomainModel
import com.traceledger.app.domain.dedup.CrossChannelMergePlan
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.Budget
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.privacy.PrivacyAuditRecord
import com.traceledger.app.domain.repository.CaptureChange
import com.traceledger.app.domain.repository.CategoryCorrection
import com.traceledger.app.domain.repository.DeletedTransactionSnapshot
import com.traceledger.app.domain.repository.LedgerClearSnapshot
import com.traceledger.app.domain.repository.LedgerRepository
import com.traceledger.app.domain.repository.RefundOffsetSnapshot
import com.traceledger.app.domain.rules.MerchantRuleMatcher
import com.traceledger.app.domain.usecase.RefundOffsetEngine
import com.traceledger.app.domain.usecase.RefundOffsetPlan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Room 本地单一事实源仓储实现（Broker）。
 * 所有账单增删改、余额校准、分类整理与整库恢复均在 SQLite 事务内执行，保证强一致性。
 */
class RoomLedgerRepository(
    private val db: TraceLedgerDatabase
) : LedgerRepository {

    override suspend fun <T> atomically(block: suspend () -> T): T = db.withTransaction(block)

    override suspend fun resetLedger() = db.withTransaction {
        db.captureTraceDao().deleteAll()
        db.transactionDao().deleteAll()
        db.budgetDao().deleteAll()
        db.merchantRuleDao().deleteAll()
        db.recurringBillDao().deleteAll()
        db.privacyAuditDao().deleteAll()
        db.categoryDao().deleteAll()
        db.accountDao().deleteAll()
        ensureBaseAccountsAndCategories()
    }

    override fun observeTransactionsBetween(startMillis: Long, endMillis: Long): Flow<List<Transaction>> =
        db.transactionDao().observeBetween(startMillis, endMillis).map { list ->
            list.map { it.toDomain() }
        }

    override fun observeTransactionById(id: Long): Flow<Transaction?> =
        db.transactionDao().observeById(id).map { it?.toDomain() }

    override fun observeTransactionsByAccount(accountId: Long): Flow<List<Transaction>> =
        db.transactionDao().observeByAccount(accountId).map { list ->
            list.map { it.toDomain() }
        }

    override fun observeTracesByTransaction(transactionId: Long): Flow<List<CaptureTrace>> =
        db.captureTraceDao().observeByTransaction(transactionId).map { list ->
            list.map { it.toDomain() }
        }

    override fun observeAllTraceCounts(): Flow<Map<Long, Int>> =
        db.captureTraceDao().observeAllCounts().map { list ->
            list.associate { it.transaction_id to it.cnt }
        }

    override fun observeAccounts(): Flow<List<Account>> =
        db.accountDao().observeActive().map { list -> list.map { it.toDomain() } }

    override fun observeCategories(): Flow<List<Category>> =
        db.categoryDao().observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeMonthlyBudgetLimitCents(): Flow<Long> =
        db.budgetDao().observeGlobalMonthlyLimit().map { it ?: 300_000L }

    override fun observeCategoryBudgets(): Flow<List<Budget>> =
        db.budgetDao().observeCategoryBudgets().map { list ->
            list.map { Budget(id = it.id, categoryId = it.categoryId, limitCents = it.limitCents) }
        }

    override fun observePrivacyAuditLogs(): Flow<List<PrivacyAuditRecord>> =
        db.privacyAuditDao().observeRecent().map { list -> list.map { it.toDomain() } }

    override fun observeMerchantRules(): Flow<List<MerchantRule>> =
        db.merchantRuleDao().observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeRecurringBills(): Flow<List<RecurringBill>> =
        db.recurringBillDao().observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun recordPrivacyAudit(record: PrivacyAuditRecord): Long =
        db.privacyAuditDao().insert(record.toEntity())

    override suspend fun recordTransaction(
        transaction: Transaction,
        initialTrace: CaptureTrace?
    ): Long = db.withTransaction {
        val txId = db.transactionDao().insert(transaction.toEntity())
        applyAccountBalanceDelta(transaction, revert = false)
        if (initialTrace != null) {
            db.captureTraceDao().insert(initialTrace.copy(transactionId = txId).toEntity())
        }
        txId
    }

    override suspend fun findSameAmountInWindow(
        amountCents: Long,
        startMillis: Long,
        endMillis: Long
    ): List<Transaction> = db.transactionDao()
        .findSameAmountInWindow(amountCents, startMillis, endMillis)
        .map { it.toDomain() }

    /**
     * 跨通道去重合并原子事务：
     * 若新通道携带精确银行卡尾号导致归属账户切换，先回滚旧账户余额再计入新账户，保证总资产零漂移。
     */
    override suspend fun mergeIntoExistingTransaction(
        existingTransactionId: Long,
        mergedMerchant: String,
        mergedAccountId: Long,
        mergedConfidence: Float,
        appendedTrace: CaptureTrace
    ): CaptureChange? =
        db.withTransaction {
            val oldTx = db.transactionDao().getById(existingTransactionId)?.toDomain() ?: return@withTransaction null
            if (oldTx.affectsBalance && oldTx.accountId != mergedAccountId) {
                applyAccountBalanceDelta(oldTx, revert = true)
                applyAccountBalanceDelta(oldTx.copy(accountId = mergedAccountId), revert = false)
            }
            db.transactionDao().updateMergedFields(
                id = existingTransactionId,
                merchant = mergedMerchant,
                accountId = mergedAccountId,
                confidence = mergedConfidence
            )
            val trace = appendedTrace.copy(id = 0, transactionId = existingTransactionId)
            val traceId = db.captureTraceDao().insert(trace.toEntity())
            val after = oldTx.copy(merchant = mergedMerchant, accountId = mergedAccountId, mergeConfidence = mergedConfidence)
            CaptureChange(oldTx, after, trace.copy(id = traceId))
        }

    override suspend fun captureTraces(transactionId: Long) =
        db.captureTraceDao().getByTransactionOnce(transactionId).map { it.toDomain() }

    override suspend fun undoCapture(change: CaptureChange): Boolean = db.withTransaction {
        val id = change.after.id
        if (db.transactionDao().getById(id)?.toDomain() != change.after) return@withTransaction false
        val traces = captureTraces(id)
        if (traces.maxByOrNull { it.id } != change.trace) return@withTransaction false
        val old = change.before
        if (old == null) {
            if (traces.size != 1 || db.transactionDao().linkedIds(id).isNotEmpty()) return@withTransaction false
            deleteTransaction(id)
        } else {
            if (old.id != id) return@withTransaction false
            if (old.accountId != change.after.accountId) {
                applyAccountBalanceDelta(change.after, revert = true)
                applyAccountBalanceDelta(old, revert = false)
            }
            db.transactionDao().updateMergedFields(id, old.merchant, old.accountId, old.mergeConfidence)
            db.captureTraceDao().deleteById(change.trace.id)
        }
        true
    }

    override suspend fun updateTransactionCategory(transactionId: Long, categoryId: Long) {
        db.transactionDao().updateCategory(transactionId, categoryId)
    }

    override suspend fun correctCategory(
        transactionId: Long, categoryId: Long, remember: Boolean
    ): CategoryCorrection? = db.withTransaction {
        val before = db.transactionDao().getById(transactionId)?.toDomain() ?: return@withTransaction null
        val expected = if (before.type == TransactionType.REFUND) TransactionType.EXPENSE else before.type
        if (before.categoryId == categoryId || db.categoryDao().getAllOnce().none {
                it.id == categoryId && it.type == expected.name
            }) return@withTransaction null
        val keyword = MerchantRuleMatcher.normalizeKeyword(before.merchant)
        val learn = remember && keyword.length >= 2 && before.type == TransactionType.EXPENSE
        val previous = if (learn) db.merchantRuleDao().findByKeyword(keyword)?.toDomain() else null
        db.transactionDao().updateCategory(transactionId, categoryId)
        val rule = if (learn) {
            learnMerchantRule(before.merchant, categoryId)
            checkNotNull(db.merchantRuleDao().findByKeyword(keyword)).toDomain()
        } else null
        CategoryCorrection(before, categoryId, previous, rule)
    }

    override suspend fun undoCategoryCorrection(change: CategoryCorrection): Boolean = db.withTransaction {
        val old = change.before
        val current = db.transactionDao().getById(old.id)?.toDomain()
        if (current != old.copy(categoryId = change.newCategoryId)) return@withTransaction false
        if (db.categoryDao().getAllOnce().none { it.id == old.categoryId }) return@withTransaction false
        val rule = change.learnedRule
        if (rule != null) {
            val dao = db.merchantRuleDao()
            if (dao.findByKeyword(rule.merchantKeyword)?.toDomain() != rule) return@withTransaction false
            val previous = change.previousRule
            if (previous == null) dao.deleteById(rule.id)
            else {
                if (db.categoryDao().getAllOnce().none { it.id == previous.categoryId }) return@withTransaction false
                dao.upsert(previous.toEntity())
            }
        }
        db.transactionDao().updateCategory(old.id, old.categoryId)
        true
    }

    override suspend fun updateTransactionFull(updated: Transaction): Transaction? =
        db.withTransaction {
            val old = db.transactionDao().getById(updated.id)?.toDomain() ?: return@withTransaction null
            val effectiveUpdated = updated.copy(affectsBalance = old.affectsBalance)
            if (old.affectsBalance) {
                applyAccountBalanceDelta(old, revert = true)
            }
            db.transactionDao().updateFull(
                id = effectiveUpdated.id,
                amountCents = effectiveUpdated.amountCents,
                type = effectiveUpdated.type.name,
                categoryId = effectiveUpdated.categoryId,
                accountId = effectiveUpdated.accountId,
                targetAccountId = effectiveUpdated.targetAccountId,
                linkedTransactionId = effectiveUpdated.linkedTransactionId,
                merchant = effectiveUpdated.merchant,
                note = effectiveUpdated.note,
                tagsCsv = effectiveUpdated.tagsCsv,
                occurredAt = effectiveUpdated.occurredAt
            )
            if (effectiveUpdated.affectsBalance) {
                applyAccountBalanceDelta(effectiveUpdated, revert = false)
            }
            old
        }

    override suspend fun linkRefundToTransaction(refundTxId: Long, originalTxId: Long?) {
        db.transactionDao().updateLinkedTransaction(refundTxId, originalTxId)
    }

    override suspend fun applyRefundOffsetOnExisting(
        originalTxId: Long,
        refundAmountCents: Long,
        existingRefundTxId: Long?
    ): RefundOffsetSnapshot? = db.withTransaction {
        val original = db.transactionDao().getById(originalTxId)?.toDomain() ?: return@withTransaction null
        if (original.type != TransactionType.EXPENSE || refundAmountCents !in 1..original.amountCents ||
            db.transactionDao().linkedIds(originalTxId).any { it != existingRefundTxId }
        ) return@withTransaction null
        val originalTraces = db.captureTraceDao().getByTransactionOnce(originalTxId).map { it.toDomain() }
        val deletedRefund = if (existingRefundTxId != null) {
            val refund = db.transactionDao().getById(existingRefundTxId)?.toDomain() ?: return@withTransaction null
            if (refund.type != TransactionType.REFUND || refund.amountCents != refundAmountCents ||
                refund.accountId != original.accountId || refund.affectsBalance != original.affectsBalance ||
                (refund.linkedTransactionId != null && refund.linkedTransactionId != original.id)
            ) return@withTransaction null
            deleteTransaction(existingRefundTxId)
        } else {
            // 新退款不能直接冲减未影响余额的历史导入，否则会漏记实际到账。
            if (!original.affectsBalance) return@withTransaction null
            null
        }

        when (val plan = RefundOffsetEngine.computeOffsetPlan(original, refundAmountCents)) {
            RefundOffsetPlan.FullCancel -> {
                applyAccountBalanceDelta(original, revert = true)
                db.transactionDao().deleteById(original.id)
            }
            is RefundOffsetPlan.PartialReduce -> {
                applyAccountBalanceDelta(original, revert = true)
                val updatedOriginal = original.copy(
                    amountCents = plan.remainingAmountCents,
                    note = plan.updatedNote
                )
                db.transactionDao().updateFull(
                    id = updatedOriginal.id,
                    amountCents = updatedOriginal.amountCents,
                    type = updatedOriginal.type.name,
                    categoryId = updatedOriginal.categoryId,
                    accountId = updatedOriginal.accountId,
                    targetAccountId = updatedOriginal.targetAccountId,
                    linkedTransactionId = updatedOriginal.linkedTransactionId,
                    merchant = updatedOriginal.merchant,
                    note = updatedOriginal.note,
                    tagsCsv = updatedOriginal.tagsCsv,
                    occurredAt = updatedOriginal.occurredAt
                )
                applyAccountBalanceDelta(updatedOriginal, revert = false)
            }
        }

        RefundOffsetSnapshot(
            originalTransaction = original,
            originalTraces = originalTraces,
            deletedRefund = deletedRefund,
            remainingOriginal = db.transactionDao().getById(originalTxId)?.toDomain()
        )
    }

    override suspend fun restoreRefundOffsetSnapshot(snapshot: RefundOffsetSnapshot) {
        db.withTransaction {
            val existingOrig = db.transactionDao().getById(snapshot.originalTransaction.id)?.toDomain()
            // 撤销不得覆盖后续编辑或再次记入已恢复的退款。
            if (existingOrig != snapshot.remainingOriginal) return@withTransaction
            if (snapshot.deletedRefund?.let { db.transactionDao().getById(it.transaction.id) } != null) {
                return@withTransaction
            }
            if (existingOrig == null) {
                restoreTransactionSnapshot(DeletedTransactionSnapshot(snapshot.originalTransaction, snapshot.originalTraces))
            } else {
                updateTransactionFull(snapshot.originalTransaction)
            }
            snapshot.deletedRefund?.let { restoreTransactionSnapshot(it) }
        }
    }

    override suspend fun getAccountsSnapshot(): List<Account> =
        db.accountDao().getActiveOnce().map { it.toDomain() }

    override suspend fun getCategoriesSnapshot(): List<Category> =
        db.categoryDao().getAllOnce().map { it.toDomain() }

    override suspend fun getExistingFingerprintsSnapshot(): Set<String> =
        db.transactionDao().getAllNonEmptyFingerprints().toHashSet()

    override suspend fun getAllTransactionsSnapshot(): List<Transaction> =
        db.transactionDao().getAllOnce().map { it.toDomain() }

    override suspend fun importTransactionsBatch(
        items: List<Pair<Transaction, CaptureTrace>>,
        adjustBalances: Boolean
    ): Int {
        if (items.isEmpty()) return 0
        return db.withTransaction {
            val seen = db.transactionDao().getAllNonEmptyFingerprints().toMutableSet()
            var count = 0
            for ((tx, trace) in items) {
                if (tx.dedupFingerprint.isNotBlank() && !seen.add(tx.dedupFingerprint)) continue
                val effectiveTx = tx.copy(affectsBalance = adjustBalances && tx.affectsBalance &&
                    (tx.type != TransactionType.TRANSFER || tx.targetAccountId != null))
                val txId = db.transactionDao().insert(effectiveTx.toEntity())
                if (adjustBalances) {
                    applyAccountBalanceDelta(effectiveTx, revert = false)
                }
                db.captureTraceDao().insert(trace.copy(transactionId = txId).toEntity())
                count++
            }
            count
        }
    }

    override suspend fun enrichMergedTransaction(
        existingTransactionId: Long,
        mergedMerchant: String,
        mergedAccountId: Long,
        mergedNote: String,
        mergedFingerprint: String,
        mergedConfidence: Float,
        appendedTrace: CaptureTrace,
        adjustBalances: Boolean
    ) {
        db.withTransaction {
            val oldTx = db.transactionDao().getById(existingTransactionId)?.toDomain() ?: return@withTransaction
            val effectiveAccountId = BalancePosting.mergeAccount(oldTx, mergedAccountId, adjustBalances)
            if (adjustBalances && oldTx.affectsBalance && oldTx.accountId != mergedAccountId) {
                applyAccountBalanceDelta(oldTx, revert = true)
                applyAccountBalanceDelta(oldTx.copy(accountId = mergedAccountId), revert = false)
            }
            db.transactionDao().updateMergedEnrichedFields(
                id = existingTransactionId,
                merchant = mergedMerchant,
                accountId = effectiveAccountId,
                note = mergedNote,
                dedupFingerprint = mergedFingerprint,
                confidence = mergedConfidence
            )
            db.captureTraceDao().insert(appendedTrace.copy(transactionId = existingTransactionId).toEntity())
        }
    }

    override suspend fun executeCrossChannelMergePlans(plans: List<CrossChannelMergePlan>): Int {
        if (plans.isEmpty()) return 0
        return db.withTransaction {
            var mergedCount = 0
            for (plan in plans) {
                val keeper = db.transactionDao().getById(plan.keeperId)?.toDomain() ?: continue
                val absorbed = db.transactionDao().getById(plan.absorbedId)?.toDomain() ?: continue

                if (keeper.id == absorbed.id || (!keeper.affectsBalance && absorbed.affectsBalance) ||
                    keeper.type != absorbed.type || keeper.amountCents != absorbed.amountCents ||
                    db.transactionDao().linkedIds(absorbed.id).isNotEmpty() || absorbed.linkedTransactionId != null
                ) continue
                if (keeper.affectsBalance && keeper.accountId != plan.mergedAccountId) {
                    applyAccountBalanceDelta(keeper, revert = true)
                    applyAccountBalanceDelta(keeper.copy(accountId = plan.mergedAccountId), revert = false)
                }
                db.transactionDao().updateMergedEnrichedFields(
                    id = keeper.id,
                    merchant = plan.mergedMerchant,
                    accountId = plan.mergedAccountId,
                    note = plan.mergedNote,
                    dedupFingerprint = plan.mergedFingerprint,
                    confidence = plan.confidence
                )
                db.captureTraceDao().reassignTransaction(fromTxId = absorbed.id, toTxId = keeper.id)
                if (absorbed.affectsBalance) {
                    applyAccountBalanceDelta(absorbed, revert = true)
                }
                db.transactionDao().deleteById(absorbed.id)
                mergedCount++
            }
            mergedCount
        }
    }

    override suspend fun deleteTransaction(transactionId: Long): DeletedTransactionSnapshot? =
        db.withTransaction {
            val existing = db.transactionDao().getById(transactionId)?.toDomain() ?: return@withTransaction null
            val traces = db.captureTraceDao().getByTransactionOnce(transactionId).map { it.toDomain() }
            if (existing.affectsBalance) {
                applyAccountBalanceDelta(existing, revert = true)
            }
            val linked = db.transactionDao().linkedIds(transactionId)
            linked.forEach { db.transactionDao().updateLinkedTransaction(it, null) }
            db.transactionDao().deleteById(transactionId)
            DeletedTransactionSnapshot(existing, traces, linked)
        }

    override suspend fun restoreTransactionSnapshot(snapshot: DeletedTransactionSnapshot): Long =
        db.withTransaction {
            val dao = db.transactionDao()
            val transaction = snapshot.transaction
            if (dao.getById(transaction.id) != null) return@withTransaction transaction.id
            val link = transaction.linkedTransactionId?.takeIf { dao.getById(it) != null }
            val txId = dao.insert(transaction.copy(linkedTransactionId = link).toEntity())
            for (id in snapshot.linkedRefundIds) {
                val refund = dao.getById(id)?.toDomain() ?: continue
                if (refund.type == TransactionType.REFUND && refund.linkedTransactionId == null) {
                    dao.updateLinkedTransaction(id, txId)
                }
            }
            if (snapshot.transaction.affectsBalance) {
                applyAccountBalanceDelta(snapshot.transaction, revert = false)
            }
            snapshot.traces.forEach { trace ->
                db.captureTraceDao().insert(trace.copy(id = 0L, transactionId = txId).toEntity())
            }
            txId
        }

    override suspend fun clearDemoTransactions(): LedgerClearSnapshot =
        db.withTransaction {
            val allTxs = db.transactionDao().getAllOnce().map { it.toDomain() }
            val demoTxs = allTxs.filter { isDemoSeedTransaction(it) }
            if (demoTxs.isEmpty()) {
                return@withTransaction LedgerClearSnapshot(emptyList(), emptyList(), emptyMap())
            }
            val accountBalances = db.accountDao().getActiveOnce().associate { it.id to it.balanceCents }
            val demoIds = demoTxs.map { it.id }.toHashSet()
            val allTraces = db.captureTraceDao().getAllOnce().map { it.toDomain() }
            val demoTraces = allTraces.filter { it.transactionId in demoIds }

            demoTxs.forEach { tx ->
                applyAccountBalanceDelta(tx, revert = true)
                db.transactionDao().deleteById(tx.id)
            }
            LedgerClearSnapshot(
                transactions = demoTxs,
                traces = demoTraces,
                accountBalances = accountBalances
            )
        }

    override suspend fun clearAllTransactions(): LedgerClearSnapshot =
        db.withTransaction {
            val allTxs = db.transactionDao().getAllOnce().map { it.toDomain() }
            val allTraces = db.captureTraceDao().getAllOnce().map { it.toDomain() }
            val accountBalances = db.accountDao().getActiveOnce().associate { it.id to it.balanceCents }

            allTxs.forEach { tx ->
                applyAccountBalanceDelta(tx, revert = true)
            }
            db.captureTraceDao().deleteAll()
            db.transactionDao().deleteAll()

            LedgerClearSnapshot(
                transactions = allTxs,
                traces = allTraces,
                accountBalances = accountBalances
            )
        }

    override suspend fun restoreClearSnapshot(snapshot: LedgerClearSnapshot) {
        if (snapshot.transactions.isEmpty() && snapshot.accountBalances.isEmpty()) return
        db.withTransaction {
            val tracesByOldTxId = snapshot.traces.groupBy { it.transactionId }
            snapshot.transactions.forEach { tx ->
                if (db.transactionDao().getById(tx.id) != null) return@forEach
                val newId = db.transactionDao().insert(tx.toEntity())
                applyAccountBalanceDelta(tx, revert = false)
                tracesByOldTxId[tx.id].orEmpty().forEach { trace ->
                    db.captureTraceDao().insert(trace.copy(id = 0L, transactionId = newId).toEntity())
                }
            }
        }
    }

    override suspend fun injectDemoTransactions(): List<Long> =
        db.withTransaction {
            ensureBaseAccountsAndCategories()
            insertDemoSampleRows()
        }

    override suspend fun updateMonthlyBudget(limitCents: Long) {
        db.budgetDao().upsert(BudgetEntity(id = 1L, categoryId = null, limitCents = limitCents.coerceAtLeast(0L)))
    }

    override suspend fun setCategoryBudget(categoryId: Long, limitCents: Long) {
        db.budgetDao().upsert(
            BudgetEntity(
                id = 1000L + categoryId,
                categoryId = categoryId,
                limitCents = limitCents.coerceAtLeast(0L)
            )
        )
    }

    override suspend fun clearCategoryBudget(categoryId: Long) {
        db.budgetDao().deleteByCategoryId(categoryId)
    }

    override suspend fun upsertAccount(account: Account): Long = db.withTransaction {
        if (account.id <= 0L) {
            db.accountDao().insertOne(account.copy(id = 0L).toEntity())
        } else {
            db.accountDao().updateOne(account.toEntity())
            account.id
        }
    }

    override suspend fun calibrateAccountBalance(accountId: Long, targetBalanceCents: Long): Long? =
        db.withTransaction {
            val existing = db.accountDao().getActiveOnce().firstOrNull { it.id == accountId } ?: return@withTransaction null
            db.accountDao().setBalance(accountId, targetBalanceCents)
            existing.balanceCents
        }

    override suspend fun archiveAccount(accountId: Long) {
        db.accountDao().archive(accountId)
    }

    override suspend fun addCustomCategory(name: String, type: TransactionType, iconKey: String): Long =
        db.withTransaction {
            val existing = db.categoryDao().getAllOnce()
            val nextSort = (existing.maxOfOrNull { it.sortOrder } ?: 8) + 1
            db.categoryDao().insertOne(
                CategoryEntity(
                    name = name.trim(),
                    type = type.name,
                    iconKey = iconKey,
                    sortOrder = nextSort,
                    isSystem = false
                )
            )
        }

    override suspend fun renameCategory(categoryId: Long, name: String, iconKey: String) {
        db.categoryDao().updateNameAndIcon(categoryId, name.trim(), iconKey)
    }

    override suspend fun deleteCustomCategory(categoryId: Long, fallbackCategoryId: Long) {
        db.withTransaction {
            val categories = db.categoryDao().getAllOnce()
            if (categoryId == fallbackCategoryId || categories.none { it.id == categoryId && !it.isSystem } ||
                categories.none { it.id == fallbackCategoryId }
            ) return@withTransaction
            db.transactionDao().reassignCategory(categoryId, fallbackCategoryId)
            db.merchantRuleDao().reassignCategory(categoryId, fallbackCategoryId)
            db.recurringBillDao().reassignCategory(categoryId, fallbackCategoryId)
            db.budgetDao().deleteByCategoryId(categoryId)
            db.categoryDao().deleteCustomById(categoryId)
        }
    }

    override suspend fun learnMerchantRule(merchant: String, categoryId: Long) {
        val keyword = MerchantRuleMatcher.normalizeKeyword(merchant)
        if (keyword.length < 2) return
        val now = System.currentTimeMillis()
        db.withTransaction {
            val existing = db.merchantRuleDao().findByKeyword(keyword)
            if (existing != null) {
                db.merchantRuleDao().upsert(
                    existing.copy(
                        categoryId = categoryId,
                        hitCount = existing.hitCount + 1,
                        updatedAt = now
                    )
                )
            } else {
                db.merchantRuleDao().upsert(
                    MerchantRuleEntity(
                        merchantKeyword = keyword,
                        categoryId = categoryId,
                        hitCount = 1,
                        updatedAt = now
                    )
                )
            }
        }
    }

    override suspend fun deleteMerchantRule(ruleId: Long) {
        db.merchantRuleDao().deleteById(ruleId)
    }

    override suspend fun matchLearnedCategoryId(merchant: String, type: TransactionType): Long? {
        if (type != TransactionType.EXPENSE) return null
        return db.withTransaction {
            val rules = db.merchantRuleDao().getAllOnce()
            if (rules.isEmpty()) return@withTransaction null
            val allowed = db.categoryDao().getAllOnce().filter { it.type == type.name }.map { it.id }.toSet()
            val matched = MerchantRuleMatcher.matchRule(
                merchant, rules.filter { it.categoryId in allowed }.map { it.toDomain() }
            ) ?: return@withTransaction null
            db.merchantRuleDao().incrementHit(matched.id, System.currentTimeMillis())
            matched.categoryId
        }
    }

    override suspend fun upsertRecurringBill(bill: RecurringBill): Long =
        db.recurringBillDao().upsert(bill.toEntity())

    override suspend fun setRecurringBillEnabled(billId: Long, enabled: Boolean) {
        db.recurringBillDao().setEnabled(billId, enabled)
    }

    override suspend fun deleteRecurringBill(billId: Long) {
        db.recurringBillDao().deleteById(billId)
    }

    override suspend fun postRecurringBillNow(billId: Long, ym: String): Long? =
        db.withTransaction {
            val bill = db.recurringBillDao().getById(billId)?.toDomain() ?: return@withTransaction null
            if (!bill.enabled || bill.lastPostedYm == ym) return@withTransaction null
            val now = System.currentTimeMillis()
            val tx = Transaction(
                amountCents = bill.amountCents,
                type = bill.type,
                categoryId = bill.categoryId,
                accountId = bill.accountId,
                merchant = bill.name,
                note = "周期账单 ($ym)",
                tagsCsv = "周期订阅",
                occurredAt = now,
                sourceChannel = CaptureChannel.MANUAL,
                dedupFingerprint = "recurring_${bill.id}_$ym"
            )
            val txId = db.transactionDao().insert(tx.toEntity())
            applyAccountBalanceDelta(tx, revert = false)
            db.captureTraceDao().insert(
                CaptureTraceEntity(
                    transactionId = txId,
                    channel = CaptureChannel.MANUAL.name,
                    packageName = "com.traceledger.app",
                    sanitizedSnippet = "周期订阅入账 · ${bill.name} ($ym)",
                    capturedAt = now,
                    ruleId = "recurring_bill_${bill.id}"
                )
            )
            db.recurringBillDao().markPosted(billId, ym)
            txId
        }

    override suspend fun exportBackupPayload(): LedgerBackupPayload = db.withTransaction {
        ensureBaseAccountsAndCategories()
        LedgerBackupPayload(
            schemaVersion = 1,
            exportedAt = System.currentTimeMillis(),
            accounts = db.accountDao().getAllIncludingArchivedOnce().map { it.toDomain().toBackupDto() },
            categories = db.categoryDao().getAllOnce().map { it.toDomain().toBackupDto() },
            budgets = db.budgetDao().getAllOnce().map {
                Budget(id = it.id, categoryId = it.categoryId, limitCents = it.limitCents).toBackupDto()
            },
            transactions = db.transactionDao().getAllOnce().map { it.toDomain().toBackupDto() },
            captureTraces = db.captureTraceDao().getAllOnce().map { it.toDomain().toBackupDto() },
            merchantRules = db.merchantRuleDao().getAllOnce().map { it.toDomain().toBackupDto() },
            recurringBills = db.recurringBillDao().getAllOnce().map { it.toDomain().toBackupDto() }
        )
    }

    override suspend fun restoreBackupPayload(payload: LedgerBackupPayload): LedgerBackupPayload =
        db.withTransaction {
            LedgerBackupSerializer.validate(payload)
            val previous = exportBackupPayload()
            db.captureTraceDao().deleteAll()
            db.transactionDao().deleteAll()
            db.budgetDao().deleteAll()
            db.merchantRuleDao().deleteAll()
            db.recurringBillDao().deleteAll()
            db.categoryDao().deleteAll()
            db.accountDao().deleteAll()

            if (payload.accounts.isNotEmpty()) {
                db.accountDao().insertAll(payload.accounts.map { it.toDomainModel().toEntity() })
            }
            if (payload.categories.isNotEmpty()) {
                db.categoryDao().insertAll(payload.categories.map { it.toDomainModel().toEntity() })
            }
            payload.budgets.forEach { b ->
                val domain = b.toDomainModel()
                db.budgetDao().upsert(BudgetEntity(id = domain.id, categoryId = domain.categoryId, limitCents = domain.limitCents))
            }
            payload.transactions.forEach { txDto ->
                db.transactionDao().insert(txDto.toDomainModel().toEntity())
            }
            payload.captureTraces.forEach { trDto ->
                db.captureTraceDao().insert(trDto.toDomainModel().toEntity())
            }
            payload.merchantRules.forEach { ruleDto ->
                db.merchantRuleDao().upsert(ruleDto.toDomainModel().toEntity())
            }
            payload.recurringBills.forEach { billDto ->
                db.recurringBillDao().upsert(billDto.toDomainModel().toEntity())
            }
            ensureBaseAccountsAndCategories()
            previous
        }

    private suspend fun applyAccountBalanceDelta(tx: Transaction, revert: Boolean) {
        for ((id, delta) in BalancePosting.deltas(tx, revert)) {
            db.accountDao().adjustBalance(id, delta)
        }
    }

    /**
     * 初始化系统预置分类、默认账户与预算（纯矢量 iconKey，零 Emoji）。
     * 当 allowDemoTransactions = false 时，绝不自动重新灌入演示账单，确保用户清空后保持干净账本。
     */
    override suspend fun ensureSeedData(allowDemoTransactions: Boolean) {
        db.withTransaction {
            ensureBaseAccountsAndCategories()
            if (allowDemoTransactions && db.transactionDao().countAll() == 0) {
                insertDemoSampleRows()
            }
        }
    }

    override suspend fun cleanupLegacyDemoBankAccounts(): Int = db.withTransaction {
        val active = db.accountDao().getActiveOnce()
        val legacyTargets = active.filter {
            (it.name == "招商银行信用卡" && it.cardLast4 == "8848") ||
                (it.name == "建设银行借记卡" && it.cardLast4 == "3019")
        }
        legacyTargets.forEach { db.accountDao().archive(it.id) }
        legacyTargets.size
    }

    private suspend fun ensureBaseAccountsAndCategories() {
        if (db.categoryDao().countAll() == 0) {
            db.categoryDao().insertAll(
                listOf(
                    CategoryEntity(id = 1, name = "餐饮", type = TransactionType.EXPENSE.name, iconKey = "dining", sortOrder = 1),
                    CategoryEntity(id = 2, name = "饮品", type = TransactionType.EXPENSE.name, iconKey = "coffee", sortOrder = 2),
                    CategoryEntity(id = 3, name = "交通", type = TransactionType.EXPENSE.name, iconKey = "transport", sortOrder = 3),
                    CategoryEntity(id = 4, name = "日用", type = TransactionType.EXPENSE.name, iconKey = "shopping", sortOrder = 4),
                    CategoryEntity(id = 5, name = "学习", type = TransactionType.EXPENSE.name, iconKey = "study", sortOrder = 5),
                    CategoryEntity(id = 6, name = "居家", type = TransactionType.EXPENSE.name, iconKey = "home", sortOrder = 6),
                    CategoryEntity(id = 7, name = "收入", type = TransactionType.INCOME.name, iconKey = "income", sortOrder = 7),
                    CategoryEntity(id = 8, name = "转账", type = TransactionType.TRANSFER.name, iconKey = "transfer", sortOrder = 8)
                )
            )
        }
        if (db.accountDao().countAll() == 0) {
            db.accountDao().insertAll(
                listOf(
                    AccountEntity(id = 1, name = "微信零钱", type = AccountType.WECHAT.name, balanceCents = 0L),
                    AccountEntity(id = 2, name = "支付宝余额", type = AccountType.ALIPAY.name, balanceCents = 0L)
                )
            )
            db.budgetDao().upsert(BudgetEntity(id = 1L, categoryId = null, limitCents = 300_000L))
        }
    }

    private suspend fun insertDemoSampleRows(): List<Long> {
        if (db.transactionDao().getAllNonEmptyFingerprints().any { it.startsWith("demo_seed_") }) {
            return emptyList()
        }
        val now = System.currentTimeMillis()
        val monthStart = java.time.LocalDate.now().withDayOfMonth(1)
            .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun timeBefore(minutes: Long) = maxOf(monthStart, now - minutes * 60_000)
        val inserted = mutableListOf<Long>()
        val activeAccounts = db.accountDao().getActiveOnce()
        val primaryAccId = activeAccounts.firstOrNull()?.id ?: 1L
        val secondaryAccId = activeAccounts.getOrNull(1)?.id ?: primaryAccId

        val tx1Model = Transaction(
            amountCents = 1850L,
            type = TransactionType.EXPENSE,
            categoryId = 2L,
            accountId = primaryAccId,
            merchant = "霸王茶姬 · 高新店",
            note = "伯牙绝弦 少冰三分糖",
            occurredAt = timeBefore(60),
            sourceChannel = CaptureChannel.NOTIFICATION,
            affectsBalance = false,
            dedupFingerprint = "demo_seed_chajee_$now",
            mergeConfidence = 0.98f
        )
        val tx1 = db.transactionDao().insert(tx1Model.toEntity())
        applyAccountBalanceDelta(tx1Model, revert = false)
        inserted += tx1
        db.captureTraceDao().insert(
            CaptureTraceEntity(
                transactionId = tx1,
                channel = CaptureChannel.NOTIFICATION.name,
                packageName = "com.tencent.mm",
                sanitizedSnippet = "微信通知监听 · 提取商户「霸王茶姬高新店」金额 18.50",
                capturedAt = timeBefore(60),
                ruleId = "wechat_pay_notify_v1"
            )
        )
        db.captureTraceDao().insert(
            CaptureTraceEntity(
                transactionId = tx1,
                channel = CaptureChannel.SMS.name,
                packageName = "sms",
                sanitizedSnippet = "短信通知 (+3s) · 匹配同一笔支付并合并",
                capturedAt = minOf(now, timeBefore(60) + 3000L),
                ruleId = "cmb_sms_expense_v1"
            )
        )

        val tx2Model = Transaction(
            amountCents = 1600L,
            type = TransactionType.EXPENSE,
            categoryId = 1L,
            accountId = secondaryAccId,
            merchant = "校内一食堂二楼",
            occurredAt = timeBefore(180),
            sourceChannel = CaptureChannel.NOTIFICATION,
            affectsBalance = false,
            dedupFingerprint = "demo_seed_canteen_$now"
        )
        val tx2 = db.transactionDao().insert(tx2Model.toEntity())
        applyAccountBalanceDelta(tx2Model, revert = false)
        inserted += tx2

        val tx3Model = Transaction(
            amountCents = 35000L,
            type = TransactionType.INCOME,
            categoryId = 7L,
            accountId = primaryAccId,
            merchant = "助研津贴发放",
            occurredAt = timeBefore(1440),
            sourceChannel = CaptureChannel.SMS,
            affectsBalance = false,
            dedupFingerprint = "demo_seed_stipend_$now"
        )
        val tx3 = db.transactionDao().insert(tx3Model.toEntity())
        applyAccountBalanceDelta(tx3Model, revert = false)
        inserted += tx3

        // 让小额、日常和较大支出以及独立的高额标记在本月统计中均可演示。
        val examples = listOf(
            Triple("校园巴士", 250L, 3L), Triple("打印店", 300L, 5L),
            Triple("早餐铺", 400L, 1L), Triple("地铁", 550L, 3L),
            Triple("咖啡站", 700L, 2L), Triple("校园食堂", 1250L, 1L),
            Triple("文具店", 2450L, 5L), Triple("校园超市", 3050L, 4L),
            Triple("专业教材", 18900L, 5L)
        )
        examples.forEachIndexed { index, (merchant, amount, category) ->
            val example = tx2Model.copy(
                merchant = merchant, amountCents = amount, categoryId = category,
                // 在本月内分散演示支付日，让日均估算和热力图有足够样本。
                occurredAt = timeBefore(240L + index * 1440L),
                dedupFingerprint = "demo_seed_${index}_$now",
                note = "聚类演示样本"
            )
            inserted += db.transactionDao().insert(example.toEntity())
        }
        return inserted
    }

    private fun isDemoSeedTransaction(tx: Transaction): Boolean {
        return tx.dedupFingerprint.startsWith("demo_seed_")
    }
}
