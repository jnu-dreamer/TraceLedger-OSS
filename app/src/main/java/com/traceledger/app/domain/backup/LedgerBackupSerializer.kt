package com.traceledger.app.domain.backup

import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.Budget
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
data class BackupAccountDto(
    val id: Long,
    val name: String,
    val type: String,
    val cardLast4: String? = null,
    val balanceCents: Long,
    val creditLimitCents: Long? = null,
    val billingDay: Int? = null,
    val repaymentDay: Int? = null,
    val isArchived: Boolean = false
)

@Serializable
data class BackupCategoryDto(
    val id: Long,
    val name: String,
    val type: String,
    val iconKey: String,
    val sortOrder: Int = 0,
    val isSystem: Boolean = true
)

@Serializable
data class BackupBudgetDto(
    val id: Long,
    val categoryId: Long? = null,
    val limitCents: Long
)

@Serializable
data class BackupTransactionDto(
    val id: Long,
    val amountCents: Long,
    val type: String,
    val categoryId: Long,
    val accountId: Long,
    val targetAccountId: Long? = null,
    val linkedTransactionId: Long? = null,
    val merchant: String,
    val note: String = "",
    val tagsCsv: String = "",
    val occurredAt: Long,
    val status: String = RecordStatus.CONFIRMED.name,
    val sourceChannel: String = CaptureChannel.MANUAL.name,
    val dedupFingerprint: String = "",
    val mergeConfidence: Float = 1.0f,
    val affectsBalance: Boolean = true
)

@Serializable
data class BackupCaptureTraceDto(
    val id: Long,
    val transactionId: Long,
    val channel: String,
    val packageName: String,
    val sanitizedSnippet: String,
    val capturedAt: Long,
    val ruleId: String,
    val rawEvidence: String = ""
)

@Serializable
data class BackupMerchantRuleDto(
    val id: Long = 0L,
    val merchantKeyword: String,
    val categoryId: Long,
    val hitCount: Int = 1,
    val updatedAt: Long
)

@Serializable
data class BackupRecurringBillDto(
    val id: Long = 0L,
    val name: String,
    val amountCents: Long,
    val type: String = TransactionType.EXPENSE.name,
    val categoryId: Long,
    val accountId: Long,
    val dayOfMonth: Int,
    val lastPostedYm: String = "",
    val enabled: Boolean = true,
    val createdAt: Long
)

@Serializable
data class LedgerBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val accounts: List<BackupAccountDto> = emptyList(),
    val categories: List<BackupCategoryDto> = emptyList(),
    val budgets: List<BackupBudgetDto> = emptyList(),
    val transactions: List<BackupTransactionDto> = emptyList(),
    val captureTraces: List<BackupCaptureTraceDto> = emptyList(),
    val merchantRules: List<BackupMerchantRuleDto> = emptyList(),
    val recurringBills: List<BackupRecurringBillDto> = emptyList()
)

/**
 * 本地整库 JSON 备份序列化 & 标准 RFC 4180 CSV 导出器。
 */
object LedgerBackupSerializer {

    private val backupJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val csvDateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** 在构造 JSON 对象前检查根字段，防止同名空表覆盖前一张表。 */
    private object BackupRoot : DeserializationStrategy<JsonObject> {
        override val descriptor = MapSerializer(String.serializer(), JsonElement.serializer()).descriptor

        override fun deserialize(decoder: Decoder): JsonObject = decoder.decodeStructure(descriptor) {
            val fields = mutableMapOf<String, JsonElement>()
            while (true) {
                val index = decodeElementIndex(descriptor)
                if (index == CompositeDecoder.DECODE_DONE) break
                val key = decodeStringElement(descriptor, index)
                require(key !in fields) { "备份字段重复，已停止恢复" }
                val valueIndex = decodeElementIndex(descriptor)
                require(valueIndex == index + 1)
                fields[key] = decodeSerializableElement(descriptor, valueIndex, JsonElement.serializer())
            }
            JsonObject(fields)
        }
    }

    fun encodeJson(payload: LedgerBackupPayload): String =
        backupJson.encodeToString(LedgerBackupPayload.serializer(), payload)

    fun decodeJson(raw: String): Result<LedgerBackupPayload> = runCatching {
        require(raw.isNotBlank()) { "备份文件为空" }
        val root = backupJson.decodeFromString(BackupRoot, raw)
        // v1 导出启用 encodeDefaults，缺少任意表都不是完整的备份。
        val fields = setOf("schemaVersion", "exportedAt", "accounts", "categories", "budgets",
            "transactions", "captureTraces", "merchantRules", "recurringBills")
        require(root.keys.containsAll(fields)) { "文件不完整，已停止恢复" }
        val payload = backupJson.decodeFromJsonElement(LedgerBackupPayload.serializer(), root)
        validate(payload)
        payload
    }

    /** 写库之前验证主键、跨表引用及账务字段，拒绝部分可解析的残缺文件。 */
    fun validate(data: LedgerBackupPayload) {
        require(data.schemaVersion == 1 && data.exportedAt > 0) { "不支持的备份版本或时间" }
        fun keys(ids: List<Long>): Set<Long> {
            val set = ids.toSet()
            require(set.size == ids.size && set.all { it > 0 }) { "存在重复或无效编号" }
            return set
        }
        val accounts = keys(data.accounts.map { it.id })
        val categories = keys(data.categories.map { it.id })
        val transactions = keys(data.transactions.map { it.id })
        require(accounts.isNotEmpty() && categories.isNotEmpty()) { "账户或分类表缺失" }
        keys(data.budgets.map { it.id })
        keys(data.captureTraces.map { it.id })
        keys(data.merchantRules.map { it.id })
        keys(data.recurringBills.map { it.id })
        data.accounts.forEach { AccountType.valueOf(it.type) }
        data.categories.forEach { TransactionType.valueOf(it.type) }
        data.transactions.forEach { tx ->
            TransactionType.valueOf(tx.type)
            CaptureChannel.valueOf(tx.sourceChannel)
            RecordStatus.valueOf(tx.status)
            require(tx.amountCents >= 0 && tx.accountId in accounts && tx.categoryId in categories) { "交易金额或关联无效" }
            require(tx.targetAccountId == null || (tx.targetAccountId in accounts && tx.targetAccountId != tx.accountId))
            require(tx.linkedTransactionId == null || (tx.linkedTransactionId in transactions && tx.linkedTransactionId != tx.id))
        }
        data.captureTraces.forEach {
            CaptureChannel.valueOf(it.channel)
            require(it.transactionId in transactions) { "账单来源缺少对应交易" }
        }
        data.budgets.forEach { require(it.categoryId == null || it.categoryId in categories) }
        data.merchantRules.forEach { require(it.categoryId in categories) }
        require(data.merchantRules.distinctBy { it.merchantKeyword }.size == data.merchantRules.size)
        data.recurringBills.forEach {
            TransactionType.valueOf(it.type)
            require(it.accountId in accounts && it.categoryId in categories && it.dayOfMonth in 1..31 && it.amountCents > 0)
        }
    }

    fun exportTransactionsCsv(
        transactions: List<Transaction>,
        accounts: List<Account>,
        categories: List<Category>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val accountMap = accounts.associateBy { it.id }
        val categoryMap = categories.associateBy { it.id }
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.appendLine("日期时间,类型,商户,分类,金额(元),账户,标签,备注,来源")

        for (tx in transactions.sortedByDescending { it.occurredAt }) {
            val dateStr = Instant.ofEpochMilli(tx.occurredAt).atZone(zoneId).format(csvDateFmt)
            val typeStr = when (tx.type) {
                TransactionType.EXPENSE -> "支出"
                TransactionType.INCOME -> "收入"
                TransactionType.REFUND -> "退款"
                TransactionType.TRANSFER -> "转账"
            }
            val catName = categoryMap[tx.categoryId]?.name ?: "其他"
            val accName = accountMap[tx.accountId]?.name ?: "默认账户"
            val amountYuan = MoneyFormatter.formatUnsigned(tx.amountCents).replace(",", "")
            val channelLabel = when (tx.sourceChannel) {
                CaptureChannel.MANUAL -> "手动记账"
                CaptureChannel.NOTIFICATION -> "通知监听"
                CaptureChannel.SMS -> "银行短信"
                CaptureChannel.ACCESSIBILITY -> "无障碍捕获"
                CaptureChannel.OCR -> "截屏OCR"
                CaptureChannel.CSV_IMPORT -> "账单导入"
            }

            sb.append(csvEscape(dateStr)).append(',')
                .append(csvEscape(typeStr)).append(',')
                .append(csvEscape(tx.merchant)).append(',')
                .append(csvEscape(catName)).append(',')
                .append(csvEscape(amountYuan)).append(',')
                .append(csvEscape(accName)).append(',')
                .append(csvEscape(tx.tagsCsv)).append(',')
                .append(csvEscape(tx.note)).append(',')
                .append(csvEscape(channelLabel))
                .append('\n')
        }
        return sb.toString()
    }

    private fun csvEscape(value: String): String {
        val needsQuote = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        if (!needsQuote) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }
}

fun Account.toBackupDto() = BackupAccountDto(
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

fun BackupAccountDto.toDomainModel() = Account(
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

fun Category.toBackupDto() = BackupCategoryDto(
    id = id,
    name = name,
    type = type.name,
    iconKey = iconKey,
    sortOrder = sortOrder,
    isSystem = isSystem
)

fun BackupCategoryDto.toDomainModel() = Category(
    id = id,
    name = name,
    type = TransactionType.valueOf(type),
    iconKey = iconKey,
    sortOrder = sortOrder,
    isSystem = isSystem
)

fun Budget.toBackupDto() = BackupBudgetDto(id = id, categoryId = categoryId, limitCents = limitCents)
fun BackupBudgetDto.toDomainModel() = Budget(id = id, categoryId = categoryId, limitCents = limitCents)

fun Transaction.toBackupDto() = BackupTransactionDto(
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

fun BackupTransactionDto.toDomainModel() = Transaction(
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

fun CaptureTrace.toBackupDto() = BackupCaptureTraceDto(
    id = id,
    transactionId = transactionId,
    channel = channel.name,
    packageName = packageName,
    sanitizedSnippet = sanitizedSnippet,
    capturedAt = capturedAt,
    ruleId = ruleId,
    rawEvidence = rawEvidence
)

fun BackupCaptureTraceDto.toDomainModel() = CaptureTrace(
    id = id,
    transactionId = transactionId,
    channel = CaptureChannel.valueOf(channel),
    packageName = packageName,
    sanitizedSnippet = sanitizedSnippet,
    capturedAt = capturedAt,
    ruleId = ruleId,
    rawEvidence = rawEvidence
)

fun MerchantRule.toBackupDto() = BackupMerchantRuleDto(
    id = id,
    merchantKeyword = merchantKeyword,
    categoryId = categoryId,
    hitCount = hitCount,
    updatedAt = updatedAt
)

fun BackupMerchantRuleDto.toDomainModel() = MerchantRule(
    id = id,
    merchantKeyword = merchantKeyword,
    categoryId = categoryId,
    hitCount = hitCount,
    updatedAt = updatedAt
)

fun RecurringBill.toBackupDto() = BackupRecurringBillDto(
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

fun BackupRecurringBillDto.toDomainModel() = RecurringBill(
    id = id,
    name = name,
    amountCents = amountCents,
    type = TransactionType.valueOf(type),
    categoryId = categoryId,
    accountId = accountId,
    dayOfMonth = dayOfMonth,
    lastPostedYm = lastPostedYm,
    enabled = enabled,
    createdAt = createdAt
)
