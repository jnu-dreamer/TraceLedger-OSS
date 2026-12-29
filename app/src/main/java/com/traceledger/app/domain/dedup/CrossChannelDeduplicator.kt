package com.traceledger.app.domain.dedup

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.usecase.AccountResolver
import kotlin.math.abs

/**
 * 跨通道滑动时间窗去重决策结果。
 */
sealed interface MergeDecision {
    /** 判定为全新独立账单，执行新建入库 */
    data object CreateNew : MergeDecision

    /** 判定为同一笔消费的跨通道重复事件，执行原地合并与字段补全 */
    data class MergeIntoExisting(
        val existingTransactionId: Long,
        val mergedMerchant: String,
        val mergedAccountId: Long,
        val confidence: Float
    ) : MergeDecision
}

/**
 * 批量导入（官方账单 CSV/XLSX、历史短信扫描）的去重与跨渠道合并决策。
 */
sealed interface ImportMatchDecision {
    data object CreateNew : ImportMatchDecision
    data object Review : ImportMatchDecision
    data class ExactDuplicate(val reason: String) : ImportMatchDecision
    data class MergeIntoExisting(
        val existingTransactionId: Long,
        val existingMerchant: String,
        val mergedMerchant: String,
        val mergedAccountId: Long,
        val mergedNote: String,
        val mergedFingerprint: String,
        val confidence: Float
    ) : ImportMatchDecision
}

/**
 * 账本内已有跨渠道重复记录的一键整理合并方案。
 */
data class CrossChannelMergePlan(
    val keeperId: Long,
    val absorbedId: Long,
    val mergedMerchant: String,
    val mergedAccountId: Long,
    val mergedNote: String,
    val mergedFingerprint: String,
    val confidence: Float
)

/**
 * 核心算法亮点：跨通道滑动时间窗去重与融合引擎（Cross-Channel Deduplicator）。
 *
 * 同时覆盖三大场景：
 * 1. 实时捕获（±90 秒）：微信通知（实体商户名）+ 银行短信（卡尾号）自动合一；
 * 2. 批量导入（±5 分钟）：官方账单 / 历史短信遇到不同渠道已捕获流水时，原地融合商户/尾号/备注/单号而不累加；
 *    仅确定的同一标识跳过，证据不足的匹配交给用户确认；
 * 3. 存量整理：自动识别账本中跨渠道重复记录并合并（同通道连刷两笔绝不误合并）。
 */
class CrossChannelDeduplicator(
    private val windowMillis: Long = 90_000L
) {

    private val genericMerchantKeywords = setOf(
        "财付通", "微信消费", "微信支付", "支付宝消费", "支付宝",
        "银行卡消费", "银行卡入账", "银行卡退款", "银行卡",
        "云闪付消费", "特约商户", "网联", "自动捕获支出", "日常消费",
        "导入账单", "截图识别账单"
    )

    private fun official(id: String) = id.startsWith("wx:") || id.startsWith("ali:")

    /** 金额和时间仅用于召回。明确冲突、手记、内部转账及两个模糊商户均排除。 */
    private fun compatible(tx: Transaction, draft: ParsedDraft, accounts: List<Account>): Boolean {
        if (tx.dedupFingerprint.startsWith("demo_seed_") || draft.dedupFingerprint.startsWith("demo_seed_")) return false
        if (tx.type == TransactionType.TRANSFER || tx.linkedTransactionId != null ||
            tx.sourceChannel == CaptureChannel.MANUAL || draft.sourceChannel == CaptureChannel.MANUAL ||
            tx.sourceChannel == draft.sourceChannel || tx.amountCents <= 0 ||
            (official(tx.dedupFingerprint) && official(draft.dedupFingerprint))) return false
        val account = accounts.firstOrNull { it.id == tx.accountId }
        val oldTail = account?.cardLast4
        if (oldTail != null && draft.cardLast4 != null &&
            (oldTail != draft.cardLast4 || AccountResolver.matchingCard(draft, accounts)?.id != account.id)) return false
        val a = tx.merchant.trim()
        val b = draft.merchant.trim()
        val aGeneric = isGenericMerchant(a)
        val bGeneric = isGenericMerchant(b)
        if (aGeneric && bGeneric) return false
        val distance = abs(tx.occurredAt - draft.occurredAt)
        if (aGeneric || bGeneric) {
            return (tx.sourceChannel == CaptureChannel.SMS || draft.sourceChannel == CaptureChannel.SMS) &&
                (distance <= 30_000L || (oldTail != null && oldTail == draft.cardLast4))
        }
        return a.equals(b, ignoreCase = true) && (distance <= windowMillis || (oldTail != null && oldTail == draft.cardLast4))
    }

    fun evaluate(
        draft: ParsedDraft,
        recentSameAmountCandidates: List<Transaction>,
        accounts: List<Account>
    ): MergeDecision {
        val matchedAccountByCard = AccountResolver.matchingCard(draft, accounts)
        val bestCandidate = recentSameAmountCandidates.singleOrNull { tx ->
            tx.amountCents == draft.amountCents && tx.type == draft.type &&
                abs(tx.occurredAt - draft.occurredAt) <= windowMillis && compatible(tx, draft, accounts)
        } ?: return MergeDecision.CreateNew

        val timeDeltaSec = abs(bestCandidate.occurredAt - draft.occurredAt) / 1000L
        val confidence = when {
            timeDeltaSec <= 10L -> 0.98f
            timeDeltaSec <= 30L -> 0.95f
            else -> 0.90f
        }

        val mergedMerchant = chooseRicherMerchant(bestCandidate.merchant, draft.merchant)
        val mergedAccountId = matchedAccountByCard?.id ?: bestCandidate.accountId

        return MergeDecision.MergeIntoExisting(
            existingTransactionId = bestCandidate.id,
            mergedMerchant = mergedMerchant,
            mergedAccountId = mergedAccountId,
            confidence = confidence
        )
    }

    /**
     * 用于官方账单导入 & 历史短信扫描的三态判定：完全重复跳过 / 不同渠道合并补全 / 全新入库。
     */
    fun matchForImport(
        draft: ParsedDraft,
        existingTransactions: List<Transaction>,
        accounts: List<Account>,
        existingFingerprints: Set<String> = emptySet(),
        importWindowMillis: Long = 5 * 60 * 1000L
    ): ImportMatchDecision {
        if (draft.dedupFingerprint.isNotEmpty() &&
            (draft.dedupFingerprint in existingFingerprints ||
                existingTransactions.any { it.dedupFingerprint == draft.dedupFingerprint })
        ) {
            return ImportMatchDecision.ExactDuplicate("官方单号/短信指纹已存在")
        }

        val nearby = existingTransactions.filter { tx ->
            !tx.dedupFingerprint.startsWith("demo_seed_") &&
            tx.amountCents == draft.amountCents && tx.type == draft.type &&
                abs(tx.occurredAt - draft.occurredAt) <= importWindowMillis &&
                !(official(tx.dedupFingerprint) && official(draft.dedupFingerprint)) &&
                (tx.sourceChannel != draft.sourceChannel || tx.dedupFingerprint.isBlank() || draft.dedupFingerprint.isBlank())
        }
        if (nearby.isEmpty()) return ImportMatchDecision.CreateNew
        val candidate = nearby.singleOrNull { compatible(it, draft, accounts) }
            ?: return ImportMatchDecision.Review
        val matchedAccountByCard = AccountResolver.matchingCard(draft, accounts)
        val mergedMerchant = chooseRicherMerchant(candidate.merchant, draft.merchant)
        val mergedAccountId = matchedAccountByCard?.id ?: candidate.accountId
        val mergedNote = mergeNotes(candidate.note, draft.note)
        val mergedFingerprint = if (official(draft.dedupFingerprint)) draft.dedupFingerprint
            else candidate.dedupFingerprint.ifBlank { draft.dedupFingerprint }
        val deltaSec = abs(candidate.occurredAt - draft.occurredAt) / 1000L
        val confidence = when {
            deltaSec <= 30L -> 0.98f
            deltaSec <= 120L -> 0.95f
            else -> 0.91f
        }

        return ImportMatchDecision.MergeIntoExisting(
            existingTransactionId = candidate.id,
            existingMerchant = candidate.merchant,
            mergedMerchant = mergedMerchant,
            mergedAccountId = mergedAccountId,
            mergedNote = mergedNote,
            mergedFingerprint = mergedFingerprint,
            confidence = confidence
        )
    }

    /**
     * 扫描账本内已有历史流水，为同金额同方向、时间窗内来自不同渠道的重复记录生成合并方案。
     */
    fun planExistingCrossChannelMerges(
        transactions: List<Transaction>,
        accounts: List<Account>,
        windowMillis: Long = 5 * 60 * 1000L
    ): List<CrossChannelMergePlan> {
        val bankCardAccountIds = accounts
            .filter { !it.isArchived && (it.type == AccountType.CREDIT_CARD || it.type == AccountType.DEBIT_CARD || !it.cardLast4.isNullOrBlank()) }
            .map { it.id }
            .toSet()

        val plans = mutableListOf<CrossChannelMergePlan>()
        val linked = transactions.mapNotNullTo(hashSetOf()) { it.linkedTransactionId }
        val byId = accounts.associateBy { it.id }
        val grouped = transactions.filter { it.id !in linked && it.linkedTransactionId == null }
            .groupBy { it.amountCents to it.type }
        for (bucket in grouped.values) {
            if (bucket.size < 2) continue
            val sorted = bucket.sortedBy { it.occurredAt }
            // 双向唯一匹配才可进入预览，避免三笔候选中按排序随意取一对。
            val degree = IntArray(sorted.size)
            val partner = IntArray(sorted.size) { -1 }
            for ((i, first) in sorted.withIndex()) {
                for (j in i + 1 until sorted.size) {
                    val second = sorted[j]
                    if (second.occurredAt - first.occurredAt > windowMillis) break
                    val a = byId[first.accountId]
                    val b = byId[second.accountId]
                    if (a?.cardLast4 != null && b?.cardLast4 != null && a.id != b.id) continue
                    val draft = ParsedDraft(second.amountCents, second.type, second.merchant, "",
                        cardLast4 = b?.cardLast4, dedupFingerprint = second.dedupFingerprint,
                        sourceChannel = second.sourceChannel, sourcePackage = "", ruleId = "",
                        occurredAt = second.occurredAt, sanitizedSnippet = "")
                    if (!compatible(first, draft, accounts)) continue
                    degree[i]++
                    degree[j]++
                    partner[i] = j
                }
            }
            for ((i, first) in sorted.withIndex()) {
                val j = partner[i]
                if (j < 0 || degree[i] != 1 || degree[j] != 1) continue
                val second = sorted[j]
                val bestDelta = second.occurredAt - first.occurredAt
                val (keeper, absorbed) = chooseKeeperAndAbsorbed(first, second)

                val mergedMerchant = chooseRicherMerchant(keeper.merchant, absorbed.merchant)
                val mergedAccountId = when {
                    keeper.affectsBalance != absorbed.affectsBalance -> keeper.accountId
                    keeper.accountId in bankCardAccountIds -> keeper.accountId
                    absorbed.accountId in bankCardAccountIds -> absorbed.accountId
                    else -> keeper.accountId
                }
                val mergedNote = mergeNotes(keeper.note, absorbed.note)
                val mergedFingerprint = if (official(absorbed.dedupFingerprint)) absorbed.dedupFingerprint
                    else keeper.dedupFingerprint.ifBlank { absorbed.dedupFingerprint }
                val confidence = if (bestDelta <= 90_000L) 0.98f else 0.92f

                plans += CrossChannelMergePlan(
                    keeperId = keeper.id,
                    absorbedId = absorbed.id,
                    mergedMerchant = mergedMerchant,
                    mergedAccountId = mergedAccountId,
                    mergedNote = mergedNote,
                    mergedFingerprint = mergedFingerprint,
                    confidence = confidence
                )
            }
        }
        return plans
    }

    private fun chooseKeeperAndAbsorbed(a: Transaction, b: Transaction): Pair<Transaction, Transaction> {
        // 只有一侧已入账时保留实际扣款的账户和入账标志，历史单仅提供补充信息。
        if (a.affectsBalance != b.affectsBalance) return if (a.affectsBalance) a to b else b to a
        fun richnessScore(tx: Transaction): Int {
            var score = 0
            if (tx.dedupFingerprint.isNotBlank()) score += 40
            if (tx.sourceChannel == CaptureChannel.CSV_IMPORT) score += 25
            if (!isGenericMerchant(tx.merchant)) score += 15
            if (tx.note.isNotBlank()) score += 5
            return score
        }
        val sa = richnessScore(a)
        val sb = richnessScore(b)
        return if (sa > sb || (sa == sb && a.id <= b.id)) a to b else b to a
    }

    private fun mergeNotes(existingNote: String, incomingNote: String): String {
        val a = existingNote.trim()
        val b = incomingNote.trim()
        return when {
            a.isEmpty() -> b.take(120)
            b.isEmpty() -> a.take(120)
            b in a -> a.take(120)
            a in b -> b.take(120)
            else -> "$a · $b".take(120)
        }
    }

    private fun chooseRicherMerchant(existing: String, incoming: String): String {
        val existingGeneric = isGenericMerchant(existing)
        val incomingGeneric = isGenericMerchant(incoming)
        return when {
            existingGeneric && !incomingGeneric -> incoming
            !existingGeneric && incomingGeneric -> existing
            incoming.length > existing.length -> incoming
            else -> existing
        }
    }

    private fun isGenericMerchant(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isEmpty() || trimmed in genericMerchantKeywords
    }
}
