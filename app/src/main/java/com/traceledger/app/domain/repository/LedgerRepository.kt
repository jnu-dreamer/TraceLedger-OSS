package com.traceledger.app.domain.repository

import com.traceledger.app.domain.backup.LedgerBackupPayload
import com.traceledger.app.domain.dedup.CrossChannelMergePlan
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.Budget
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.privacy.PrivacyAuditRecord
import kotlinx.coroutines.flow.Flow

/** 分类更改的前后状态。只保留在当前撤销操作中。 */
data class CategoryCorrection(
    val before: Transaction,
    val newCategoryId: Long,
    val previousRule: MerchantRule?,
    val learnedRule: MerchantRule?
)

/** 悬浮窗短时撤销用。保存操作后的流水和最后一条新增证据，拒绝覆盖后续修改。 */
data class CaptureChange(val before: Transaction?, val after: Transaction, val trace: CaptureTrace)

/**
 * 单笔账单删除快照（用于 Undo 撤销无损恢复流水、账户余额与完整溯源证据链）。
 */
data class DeletedTransactionSnapshot(
    val transaction: Transaction,
    val traces: List<CaptureTrace>,
    val linkedRefundIds: List<Long> = emptyList()
)

/**
 * 批量清理账单快照（用于清空测试数据或清空全部账单后的即时撤销恢复）。
 */
data class LedgerClearSnapshot(
    val transactions: List<Transaction>,
    val traces: List<CaptureTrace>,
    val accountBalances: Map<Long, Long>
)

/**
 * 退款抵消原消费单快照（支持全额销单或部分扣减的 6 秒无损 Undo）。
 */
data class RefundOffsetSnapshot(
    val originalTransaction: Transaction,
    val originalTraces: List<CaptureTrace>,
    val deletedRefund: DeletedTransactionSnapshot? = null,
    val remainingOriginal: Transaction? = null
)

/**
 * 账本仓储抽象接口（Broker-Replica 单一事实源契约）。
 */
interface LedgerRepository {
    /** 在同一事务中确认预览、写入流水和对应账户，异常时全部回滚。 */
    suspend fun <T> atomically(block: suspend () -> T): T
    suspend fun resetLedger()

    fun observeTransactionsBetween(startMillis: Long, endMillis: Long): Flow<List<Transaction>>
    fun observeTransactionById(id: Long): Flow<Transaction?>
    fun observeTransactionsByAccount(accountId: Long): Flow<List<Transaction>>
    fun observeTracesByTransaction(transactionId: Long): Flow<List<CaptureTrace>>
    fun observeAllTraceCounts(): Flow<Map<Long, Int>>
    fun observeAccounts(): Flow<List<Account>>
    fun observeCategories(): Flow<List<Category>>
    fun observeMonthlyBudgetLimitCents(): Flow<Long>
    fun observeCategoryBudgets(): Flow<List<Budget>>
    fun observePrivacyAuditLogs(): Flow<List<PrivacyAuditRecord>>
    fun observeMerchantRules(): Flow<List<MerchantRule>>
    fun observeRecurringBills(): Flow<List<RecurringBill>>

    suspend fun recordPrivacyAudit(record: PrivacyAuditRecord): Long

    suspend fun recordTransaction(
        transaction: Transaction,
        initialTrace: CaptureTrace? = null
    ): Long

    suspend fun findSameAmountInWindow(
        amountCents: Long,
        startMillis: Long,
        endMillis: Long
    ): List<Transaction>

    suspend fun mergeIntoExistingTransaction(
        existingTransactionId: Long,
        mergedMerchant: String,
        mergedAccountId: Long,
        mergedConfidence: Float,
        appendedTrace: CaptureTrace
    ): CaptureChange?

    suspend fun captureTraces(transactionId: Long): List<CaptureTrace>
    suspend fun undoCapture(change: CaptureChange): Boolean

    suspend fun updateTransactionCategory(transactionId: Long, categoryId: Long)
    /** 分类与可选商户规则一起提交，并返回可撤销的快照。 */
    suspend fun correctCategory(transactionId: Long, categoryId: Long, remember: Boolean): CategoryCorrection?
    /** 后续有编辑时拒绝覆盖，账单和商户规则同时恢复。 */
    suspend fun undoCategoryCorrection(change: CategoryCorrection): Boolean
    suspend fun updateTransactionFull(updated: Transaction): Transaction?
    suspend fun linkRefundToTransaction(refundTxId: Long, originalTxId: Long?)
    suspend fun applyRefundOffsetOnExisting(
        originalTxId: Long,
        refundAmountCents: Long,
        existingRefundTxId: Long? = null
    ): RefundOffsetSnapshot?
    suspend fun restoreRefundOffsetSnapshot(snapshot: RefundOffsetSnapshot)

    suspend fun getAccountsSnapshot(): List<Account>
    suspend fun getCategoriesSnapshot(): List<Category>
    suspend fun getExistingFingerprintsSnapshot(): Set<String>
    suspend fun getAllTransactionsSnapshot(): List<Transaction>
    suspend fun importTransactionsBatch(
        items: List<Pair<Transaction, CaptureTrace>>,
        adjustBalances: Boolean = true
    ): Int
    suspend fun enrichMergedTransaction(
        existingTransactionId: Long,
        mergedMerchant: String,
        mergedAccountId: Long,
        mergedNote: String,
        mergedFingerprint: String,
        mergedConfidence: Float,
        appendedTrace: CaptureTrace,
        adjustBalances: Boolean = false
    )
    suspend fun executeCrossChannelMergePlans(plans: List<CrossChannelMergePlan>): Int
    suspend fun deleteTransaction(transactionId: Long): DeletedTransactionSnapshot?
    suspend fun restoreTransactionSnapshot(snapshot: DeletedTransactionSnapshot): Long
    suspend fun clearDemoTransactions(): LedgerClearSnapshot
    suspend fun clearAllTransactions(): LedgerClearSnapshot
    suspend fun restoreClearSnapshot(snapshot: LedgerClearSnapshot)
    suspend fun injectDemoTransactions(): List<Long>

    suspend fun updateMonthlyBudget(limitCents: Long)
    suspend fun setCategoryBudget(categoryId: Long, limitCents: Long)
    suspend fun clearCategoryBudget(categoryId: Long)

    suspend fun upsertAccount(account: Account): Long
    suspend fun calibrateAccountBalance(accountId: Long, targetBalanceCents: Long): Long?
    suspend fun archiveAccount(accountId: Long)

    suspend fun addCustomCategory(name: String, type: TransactionType, iconKey: String): Long
    suspend fun renameCategory(categoryId: Long, name: String, iconKey: String)
    suspend fun deleteCustomCategory(categoryId: Long, fallbackCategoryId: Long)

    suspend fun learnMerchantRule(merchant: String, categoryId: Long)
    suspend fun deleteMerchantRule(ruleId: Long)
    suspend fun matchLearnedCategoryId(merchant: String, type: TransactionType = TransactionType.EXPENSE): Long?

    suspend fun upsertRecurringBill(bill: RecurringBill): Long
    suspend fun setRecurringBillEnabled(billId: Long, enabled: Boolean)
    suspend fun deleteRecurringBill(billId: Long)
    suspend fun postRecurringBillNow(billId: Long, ym: String): Long?

    suspend fun exportBackupPayload(): LedgerBackupPayload
    suspend fun restoreBackupPayload(payload: LedgerBackupPayload): LedgerBackupPayload

    suspend fun ensureSeedData(allowDemoTransactions: Boolean = false)
    suspend fun cleanupLegacyDemoBankAccounts(): Int
}
