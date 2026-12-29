package com.traceledger.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class TraceCountTuple(
    val transaction_id: Long,
    val cnt: Int
)

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions WHERE occurred_at BETWEEN :startMillis AND :endMillis ORDER BY occurred_at DESC")
    fun observeBetween(startMillis: Long, endMillis: Long): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    fun observeById(id: Long): Flow<TransactionEntity?>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE account_id = :accountId OR target_account_id = :accountId ORDER BY occurred_at DESC")
    fun observeByAccount(accountId: Long): Flow<List<TransactionEntity>>

    @Query(
        "SELECT * FROM transactions " +
            "WHERE amount_cents = :amountCents AND occurred_at BETWEEN :startMillis AND :endMillis " +
            "ORDER BY occurred_at DESC"
    )
    suspend fun findSameAmountInWindow(
        amountCents: Long,
        startMillis: Long,
        endMillis: Long
    ): List<TransactionEntity>

    @Query(
        "UPDATE transactions SET merchant = :merchant, account_id = :accountId, merge_confidence = :confidence " +
            "WHERE id = :id"
    )
    suspend fun updateMergedFields(id: Long, merchant: String, accountId: Long, confidence: Float)

    @Query(
        "UPDATE transactions SET merchant = :merchant, account_id = :accountId, " +
            "note = :note, dedup_fingerprint = :dedupFingerprint, merge_confidence = :confidence " +
            "WHERE id = :id"
    )
    suspend fun updateMergedEnrichedFields(
        id: Long,
        merchant: String,
        accountId: Long,
        note: String,
        dedupFingerprint: String,
        confidence: Float
    )

    @Query("UPDATE transactions SET category_id = :categoryId WHERE id = :id")
    suspend fun updateCategory(id: Long, categoryId: Long)

    @Query(
        "UPDATE transactions SET amount_cents = :amountCents, type = :type, category_id = :categoryId, " +
            "account_id = :accountId, target_account_id = :targetAccountId, linked_transaction_id = :linkedTransactionId, " +
            "merchant = :merchant, note = :note, tags_csv = :tagsCsv, occurred_at = :occurredAt WHERE id = :id"
    )
    suspend fun updateFull(
        id: Long,
        amountCents: Long,
        type: String,
        categoryId: Long,
        accountId: Long,
        targetAccountId: Long?,
        linkedTransactionId: Long?,
        merchant: String,
        note: String,
        tagsCsv: String,
        occurredAt: Long
    )

    @Query("SELECT id FROM transactions WHERE linked_transaction_id = :originalId")
    suspend fun linkedIds(originalId: Long): List<Long>

    @Query("UPDATE transactions SET linked_transaction_id = :linkedTransactionId WHERE id = :id")
    suspend fun updateLinkedTransaction(id: Long, linkedTransactionId: Long?)

    @Query("UPDATE transactions SET category_id = :newCategoryId WHERE category_id = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: Long, newCategoryId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TransactionEntity): Long

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun countAll(): Int

    @Query("SELECT dedup_fingerprint FROM transactions WHERE dedup_fingerprint != ''")
    suspend fun getAllNonEmptyFingerprints(): List<String>

    @Query("SELECT * FROM transactions ORDER BY occurred_at DESC")
    suspend fun getAllOnce(): List<TransactionEntity>
}

@Dao
interface CaptureTraceDao {
    @Query("SELECT * FROM capture_traces WHERE transaction_id = :transactionId ORDER BY captured_at ASC")
    fun observeByTransaction(transactionId: Long): Flow<List<CaptureTraceEntity>>

    @Query("SELECT * FROM capture_traces WHERE transaction_id = :transactionId ORDER BY captured_at ASC")
    suspend fun getByTransactionOnce(transactionId: Long): List<CaptureTraceEntity>

    @Query("SELECT * FROM capture_traces ORDER BY captured_at ASC")
    suspend fun getAllOnce(): List<CaptureTraceEntity>

    @Query("SELECT transaction_id, COUNT(*) AS cnt FROM capture_traces GROUP BY transaction_id")
    fun observeAllCounts(): Flow<List<TraceCountTuple>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: CaptureTraceEntity): Long

    @Query("UPDATE capture_traces SET transaction_id = :toTxId WHERE transaction_id = :fromTxId")
    suspend fun reassignTransaction(fromTxId: Long, toTxId: Long)

    @Query("DELETE FROM capture_traces WHERE id = :traceId")
    suspend fun deleteById(traceId: Long)

    @Query("DELETE FROM capture_traces")
    suspend fun deleteAll()
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts WHERE is_archived = 0 ORDER BY id ASC")
    fun observeActive(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE is_archived = 0 ORDER BY id ASC")
    suspend fun getActiveOnce(): List<AccountEntity>

    @Query("SELECT * FROM accounts ORDER BY id ASC")
    suspend fun getAllIncludingArchivedOnce(): List<AccountEntity>

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(accounts: List<AccountEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOne(entity: AccountEntity): Long

    @Update
    suspend fun updateOne(entity: AccountEntity)

    @Query("UPDATE accounts SET is_archived = 1 WHERE id = :accountId")
    suspend fun archive(accountId: Long)

    @Query("UPDATE accounts SET balance_cents = balance_cents + :deltaCents WHERE id = :accountId")
    suspend fun adjustBalance(accountId: Long, deltaCents: Long)

    @Query("UPDATE accounts SET balance_cents = :balanceCents WHERE id = :accountId")
    suspend fun setBalance(accountId: Long, balanceCents: Long)

    @Query("DELETE FROM accounts")
    suspend fun deleteAll()
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY sort_order ASC, id ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY sort_order ASC, id ASC")
    suspend fun getAllOnce(): List<CategoryEntity>

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(categories: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOne(entity: CategoryEntity): Long

    @Query("UPDATE categories SET name = :name, icon_key = :iconKey WHERE id = :id")
    suspend fun updateNameAndIcon(id: Long, name: String, iconKey: String)

    @Query("DELETE FROM categories WHERE id = :id AND is_system = 0")
    suspend fun deleteCustomById(id: Long)

    @Query("DELETE FROM categories")
    suspend fun deleteAll()
}

@Dao
interface BudgetDao {
    @Query("SELECT limit_cents FROM budgets WHERE id = 1 LIMIT 1")
    fun observeGlobalMonthlyLimit(): Flow<Long?>

    @Query("SELECT * FROM budgets WHERE category_id IS NOT NULL ORDER BY category_id ASC")
    fun observeCategoryBudgets(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets ORDER BY id ASC")
    suspend fun getAllOnce(): List<BudgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BudgetEntity)

    @Query("DELETE FROM budgets WHERE category_id = :categoryId")
    suspend fun deleteByCategoryId(categoryId: Long)

    @Query("DELETE FROM budgets")
    suspend fun deleteAll()
}

@Dao
interface PrivacyAuditDao {
    @Query("DELETE FROM privacy_audit_logs")
    suspend fun deleteAll()

    @Query("SELECT * FROM privacy_audit_logs ORDER BY created_at DESC LIMIT 30")
    fun observeRecent(): Flow<List<PrivacyAuditEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PrivacyAuditEntity): Long
}

@Dao
interface MerchantRuleDao {
    @Query("SELECT * FROM merchant_category_rules ORDER BY hit_count DESC, updated_at DESC")
    fun observeAll(): Flow<List<MerchantRuleEntity>>

    @Query("SELECT * FROM merchant_category_rules ORDER BY hit_count DESC, updated_at DESC")
    suspend fun getAllOnce(): List<MerchantRuleEntity>

    @Query("SELECT * FROM merchant_category_rules WHERE merchant_keyword = :keyword LIMIT 1")
    suspend fun findByKeyword(keyword: String): MerchantRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MerchantRuleEntity): Long

    @Query("UPDATE merchant_category_rules SET hit_count = hit_count + 1, updated_at = :updatedAt WHERE id = :id")
    suspend fun incrementHit(id: Long, updatedAt: Long)

    @Query("UPDATE merchant_category_rules SET category_id = :newCategoryId WHERE category_id = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("DELETE FROM merchant_category_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM merchant_category_rules")
    suspend fun deleteAll()
}

@Dao
interface RecurringBillDao {
    @Query("SELECT * FROM recurring_bills ORDER BY day_of_month ASC, id ASC")
    fun observeAll(): Flow<List<RecurringBillEntity>>

    @Query("SELECT * FROM recurring_bills ORDER BY day_of_month ASC, id ASC")
    suspend fun getAllOnce(): List<RecurringBillEntity>

    @Query("SELECT * FROM recurring_bills WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): RecurringBillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RecurringBillEntity): Long

    @Query("UPDATE recurring_bills SET last_posted_ym = :ym WHERE id = :id")
    suspend fun markPosted(id: Long, ym: String)

    @Query("UPDATE recurring_bills SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE recurring_bills SET category_id = :newCategoryId WHERE category_id = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("DELETE FROM recurring_bills WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM recurring_bills")
    suspend fun deleteAll()
}
