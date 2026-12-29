package com.traceledger.app.domain.model

enum class TransactionType {
    EXPENSE,
    INCOME,
    TRANSFER,
    REFUND
}

enum class RecordStatus {
    CONFIRMED,
    PENDING
}

enum class CaptureChannel {
    MANUAL,
    NOTIFICATION,
    SMS,
    ACCESSIBILITY,
    OCR,
    CSV_IMPORT
}

enum class AccountType {
    WECHAT,
    ALIPAY,
    DEBIT_CARD,
    CREDIT_CARD,
    CAMPUS_CARD,
    CASH
}

/**
 * 账单核心领域模型。金额统一采用 Long（分），严禁浮点。
 */
data class Transaction(
    val id: Long = 0L,
    val amountCents: Long,
    val type: TransactionType,
    val categoryId: Long,
    val accountId: Long,
    val targetAccountId: Long? = null,
    val linkedTransactionId: Long? = null,
    val merchant: String,
    val note: String = "",
    val tagsCsv: String = "",
    val occurredAt: Long,
    val status: RecordStatus = RecordStatus.CONFIRMED,
    val sourceChannel: CaptureChannel = CaptureChannel.MANUAL,
    val dedupFingerprint: String = "",
    val mergeConfidence: Float = 1.0f,
    val affectsBalance: Boolean = true
)

/**
 * 溯源证据链条目（1:N 关联 Transaction），记录跨通道捕获与合并轨迹。
 */
data class CaptureTrace(
    val id: Long = 0L,
    val transactionId: Long,
    val channel: CaptureChannel,
    val packageName: String,
    val sanitizedSnippet: String,
    val capturedAt: Long,
    val ruleId: String = "manual",
    val rawEvidence: String = ""
)

data class Account(
    val id: Long = 0L,
    val name: String,
    val type: AccountType,
    val cardLast4: String? = null,
    val balanceCents: Long = 0L,
    val creditLimitCents: Long? = null,
    val billingDay: Int? = null,
    val repaymentDay: Int? = null,
    val isArchived: Boolean = false
)

data class Category(
    val id: Long = 0L,
    val name: String,
    val type: TransactionType,
    val iconKey: String,
    val sortOrder: Int = 0,
    val isSystem: Boolean = true
)

data class Budget(
    val id: Long = 0L,
    val categoryId: Long? = null,
    val limitCents: Long
)

data class TransactionItem(
    val transaction: Transaction,
    val categoryName: String,
    val categoryIconKey: String,
    val accountName: String,
    val traceCount: Int
)

data class CategoryBreakdown(
    val categoryId: Long,
    val categoryName: String,
    val iconKey: String,
    val totalCents: Long,
    val ratio: Float
)

data class MonthlySummary(
    val grossExpenseCents: Long,
    val refundCents: Long,
    val netExpenseCents: Long,
    val incomeCents: Long,
    val balanceCents: Long,
    val budgetLimitCents: Long,
    val budgetUsedRatio: Float,
    val dailySafeToSpendCents: Long,
    val averageExpenseCents: Long? = null
)

/**
 * 商户自动归类学习规则（由用户修正分类行为自动沉淀）。
 */
data class MerchantRule(
    val id: Long = 0L,
    val merchantKeyword: String,
    val categoryId: Long,
    val hitCount: Int = 1,
    val updatedAt: Long
)

/**
 * 周期性固定账单 / 订阅管理（话费、校园网、会员、房租等）。
 */
data class RecurringBill(
    val id: Long = 0L,
    val name: String,
    val amountCents: Long,
    val type: TransactionType = TransactionType.EXPENSE,
    val categoryId: Long,
    val accountId: Long,
    val dayOfMonth: Int,
    val lastPostedYm: String = "",
    val enabled: Boolean = true,
    val createdAt: Long
)

/**
 * 单项分类预算月度执行进度（支持 80% 预警与 >100% 超支告警）。
 */
data class CategoryBudgetProgress(
    val categoryId: Long,
    val categoryName: String,
    val iconKey: String,
    val spentCents: Long,
    val limitCents: Long,
    val ratio: Float
) {
    val isOverBudget: Boolean get() = ratio > 1f
    val isWarning: Boolean get() = ratio >= 0.8f && ratio <= 1f
}
