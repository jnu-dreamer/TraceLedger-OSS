package com.traceledger.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.privacy.PrivacyAuditRecord
import com.traceledger.app.domain.privacy.PrivacyMode

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["occurred_at"], name = "idx_tx_occurred_at"),
        Index(value = ["amount_cents", "occurred_at"], name = "idx_tx_dedup_window"),
        Index(value = ["dedup_fingerprint"], name = "idx_tx_fingerprint")
    ]
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "amount_cents") val amountCents: Long,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    @ColumnInfo(name = "target_account_id") val targetAccountId: Long? = null,
    @ColumnInfo(name = "linked_transaction_id") val linkedTransactionId: Long? = null,
    @ColumnInfo(name = "merchant") val merchant: String,
    @ColumnInfo(name = "note") val note: String,
    @ColumnInfo(name = "tags_csv") val tagsCsv: String,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "source_channel") val sourceChannel: String,
    @ColumnInfo(name = "dedup_fingerprint") val dedupFingerprint: String,
    @ColumnInfo(name = "merge_confidence") val mergeConfidence: Float,
    @ColumnInfo(name = "affects_balance", defaultValue = "1") val affectsBalance: Boolean = true
)

@Entity(
    tableName = "capture_traces",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["transaction_id"], name = "idx_trace_tx_id")]
)
data class CaptureTraceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "channel") val channel: String,
    @ColumnInfo(name = "package_name") val packageName: String,
    @ColumnInfo(name = "sanitized_snippet") val sanitizedSnippet: String,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    @ColumnInfo(name = "rule_id") val ruleId: String,
    @ColumnInfo(name = "raw_evidence", defaultValue = "") val rawEvidence: String = ""
)

@Entity(
    tableName = "accounts",
    indices = [Index(value = ["card_last4"], name = "idx_account_last4")]
)
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "card_last4") val cardLast4: String? = null,
    @ColumnInfo(name = "balance_cents") val balanceCents: Long,
    @ColumnInfo(name = "credit_limit_cents") val creditLimitCents: Long? = null,
    @ColumnInfo(name = "billing_day") val billingDay: Int? = null,
    @ColumnInfo(name = "repayment_day") val repaymentDay: Int? = null,
    @ColumnInfo(name = "is_archived") val isArchived: Boolean = false
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "icon_key") val iconKey: String,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "is_system") val isSystem: Boolean = true
)

@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey val id: Long = 1L,
    @ColumnInfo(name = "category_id") val categoryId: Long? = null,
    @ColumnInfo(name = "limit_cents") val limitCents: Long
)

@Entity(
    tableName = "privacy_audit_logs",
    indices = [Index(value = ["created_at"], name = "idx_privacy_created_at")]
)
data class PrivacyAuditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "ratio_perturbed") val ratioPerturbed: Boolean,
    @ColumnInfo(name = "provider") val provider: String,
    @ColumnInfo(name = "sanitized_payload") val sanitizedPayload: String,
    @ColumnInfo(name = "stripped_field_count") val strippedFieldCount: Int,
    @ColumnInfo(name = "status") val status: String
)

fun PrivacyAuditEntity.toDomain() = PrivacyAuditRecord(
    id = id,
    createdAt = createdAt,
    mode = runCatching { PrivacyMode.valueOf(mode) }.getOrDefault(PrivacyMode.L1_AGGREGATE_ONLY),
    ratioPerturbed = ratioPerturbed,
    provider = provider,
    sanitizedPayload = sanitizedPayload,
    strippedFieldCount = strippedFieldCount,
    status = status
)

fun PrivacyAuditRecord.toEntity() = PrivacyAuditEntity(
    id = id,
    createdAt = createdAt,
    mode = mode.name,
    ratioPerturbed = ratioPerturbed,
    provider = provider,
    sanitizedPayload = sanitizedPayload,
    strippedFieldCount = strippedFieldCount,
    status = status
)

// Domain <-> Entity 映射
fun TransactionEntity.toDomain() = Transaction(
    id = id,
    amountCents = amountCents,
    type = TransactionType.valueOf(type),
    categoryId = categoryId,
    accountId = accountId,
    targetAccountId = targetAccountId,
    linkedTransactionId = linkedTransactionId,
    merchant = merchant,
    note = note,
    tagsCsv = tagsCsv,
    occurredAt = occurredAt,
    status = RecordStatus.valueOf(status),
    sourceChannel = CaptureChannel.valueOf(sourceChannel),
    dedupFingerprint = dedupFingerprint,
    mergeConfidence = mergeConfidence,
    affectsBalance = affectsBalance
)

fun Transaction.toEntity() = TransactionEntity(
    id = id,
    amountCents = amountCents,
    type = type.name,
    categoryId = categoryId,
    accountId = accountId,
    targetAccountId = targetAccountId,
    linkedTransactionId = linkedTransactionId,
    merchant = merchant,
    note = note,
    tagsCsv = tagsCsv,
    occurredAt = occurredAt,
    status = status.name,
    sourceChannel = sourceChannel.name,
    dedupFingerprint = dedupFingerprint,
    mergeConfidence = mergeConfidence,
    affectsBalance = affectsBalance
)

fun CaptureTraceEntity.toDomain() = CaptureTrace(
    id = id,
    transactionId = transactionId,
    channel = CaptureChannel.valueOf(channel),
    packageName = packageName,
    sanitizedSnippet = sanitizedSnippet,
    capturedAt = capturedAt,
    ruleId = ruleId,
    rawEvidence = rawEvidence
)

fun CaptureTrace.toEntity() = CaptureTraceEntity(
    id = id,
    transactionId = transactionId,
    channel = channel.name,
    packageName = packageName,
    sanitizedSnippet = sanitizedSnippet,
    capturedAt = capturedAt,
    ruleId = ruleId,
    rawEvidence = rawEvidence
)

fun AccountEntity.toDomain() = Account(
    id = id,
    name = name,
    type = AccountType.valueOf(type),
    cardLast4 = cardLast4,
    balanceCents = balanceCents,
    creditLimitCents = creditLimitCents,
    billingDay = billingDay,
    repaymentDay = repaymentDay,
    isArchived = isArchived
)

fun CategoryEntity.toDomain() = Category(
    id = id,
    name = name,
    type = TransactionType.valueOf(type),
    iconKey = iconKey,
    sortOrder = sortOrder,
    isSystem = isSystem
)

fun Account.toEntity() = AccountEntity(
    id = id,
    name = name,
    type = type.name,
    cardLast4 = cardLast4,
    balanceCents = balanceCents,
    creditLimitCents = creditLimitCents,
    billingDay = billingDay,
    repaymentDay = repaymentDay,
    isArchived = isArchived
)

fun Category.toEntity() = CategoryEntity(
    id = id,
    name = name,
    type = type.name,
    iconKey = iconKey,
    sortOrder = sortOrder,
    isSystem = isSystem
)

@Entity(
    tableName = "merchant_category_rules",
    indices = [Index(value = ["merchant_keyword"], unique = true, name = "idx_rule_merchant_keyword")]
)
data class MerchantRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "merchant_keyword") val merchantKeyword: String,
    @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "hit_count") val hitCount: Int = 1,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(tableName = "recurring_bills")
data class RecurringBillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "amount_cents") val amountCents: Long,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    @ColumnInfo(name = "day_of_month") val dayOfMonth: Int,
    @ColumnInfo(name = "last_posted_ym") val lastPostedYm: String = "",
    @ColumnInfo(name = "enabled") val enabled: Boolean = true,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

fun MerchantRuleEntity.toDomain() = MerchantRule(
    id = id,
    merchantKeyword = merchantKeyword,
    categoryId = categoryId,
    hitCount = hitCount,
    updatedAt = updatedAt
)

fun MerchantRule.toEntity() = MerchantRuleEntity(
    id = id,
    merchantKeyword = merchantKeyword,
    categoryId = categoryId,
    hitCount = hitCount,
    updatedAt = updatedAt
)

fun RecurringBillEntity.toDomain() = RecurringBill(
    id = id,
    name = name,
    amountCents = amountCents,
    type = runCatching { TransactionType.valueOf(type) }.getOrDefault(TransactionType.EXPENSE),
    categoryId = categoryId,
    accountId = accountId,
    dayOfMonth = dayOfMonth,
    lastPostedYm = lastPostedYm,
    enabled = enabled,
    createdAt = createdAt
)

fun RecurringBill.toEntity() = RecurringBillEntity(
    id = id,
    name = name,
    amountCents = amountCents,
    type = type.name,
    categoryId = categoryId,
    accountId = accountId,
    dayOfMonth = dayOfMonth,
    lastPostedYm = lastPostedYm,
    enabled = enabled,
    createdAt = createdAt
)
