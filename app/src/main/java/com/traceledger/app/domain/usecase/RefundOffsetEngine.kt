package com.traceledger.app.domain.usecase

import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.rules.MerchantRuleMatcher
import kotlin.math.abs

sealed interface RefundOffsetPlan {
    /** 退款全额（或超出）原消费，直接抹除原消费并不留退款记录 */
    data object FullCancel : RefundOffsetPlan

    /** 部分退款，从原消费扣除并保留更新后的净额与说明 */
    data class PartialReduce(
        val remainingAmountCents: Long,
        val updatedNote: String
    ) : RefundOffsetPlan
}

/**
 * 退款抵消原账单引擎（纯 Kotlin，可 100% 单元测试）：
 * - 在退款发生前 30 天内检索可冲抵的原消费单；
 * - 综合商户相似度、等额优先、时间贴近度打分，仅高置信命中才自动抵消；
 * - 全额退款直接消单，部分退款就地扣减原支出金额，绝不留一正一负两条冗余账目。
 */
object RefundOffsetEngine {

    private const val WINDOW_MS = 30L * 86_400_000L
    private const val FUTURE_TOLERANCE_MS = 60_000L
    private const val MIN_MATCH_SCORE = 40

    fun computeOffsetPlan(original: Transaction, refundAmountCents: Long): RefundOffsetPlan {
        if (refundAmountCents >= original.amountCents) {
            return RefundOffsetPlan.FullCancel
        }
        val remaining = (original.amountCents - refundAmountCents).coerceAtLeast(0L)
        val deductedText = "已抵消退款 ¥${MoneyFormatter.formatUnsigned(refundAmountCents)}"
        val mergedNote = if (original.note.isBlank()) {
            deductedText
        } else if (original.note.contains(deductedText)) {
            original.note
        } else {
            "${original.note} · $deductedText"
        }
        return RefundOffsetPlan.PartialReduce(
            remainingAmountCents = remaining,
            updatedNote = mergedNote
        )
    }

    fun findBestOriginalExpense(
        refundAmountCents: Long,
        refundMerchant: String,
        refundOccurredAt: Long,
        candidates: List<Transaction>
    ): Transaction? {
        if (refundAmountCents <= 0L || candidates.isEmpty()) return null
        // 先移除退款前缀，否则“退款-某某店”会把整个商户名识别为分店后缀。
        val normRefund = MerchantRuleMatcher.normalizeKeyword(cleanRefundPrefix(refundMerchant.trim()))

        var best: Transaction? = null
        var bestScore = MIN_MATCH_SCORE - 1

        for (tx in candidates) {
            if (tx.type != TransactionType.EXPENSE) continue
            if (tx.amountCents < refundAmountCents) continue
            if (tx.occurredAt > refundOccurredAt + FUTURE_TOLERANCE_MS) continue
            val deltaMs = (refundOccurredAt - tx.occurredAt).coerceAtLeast(0L)
            if (deltaMs > WINDOW_MS) continue

            val normOrig = MerchantRuleMatcher.normalizeKeyword(tx.merchant)
            var score = 0

            if (normRefund.isNotEmpty() && normOrig.isNotEmpty()) {
                when {
                    normRefund == normOrig -> score += 100
                    normRefund.contains(normOrig) || normOrig.contains(normRefund) -> score += 60
                    normRefund.length >= 2 && normOrig.length >= 2 &&
                        normRefund.take(2) == normOrig.take(2) -> score += 25
                }
            }

            if (tx.amountCents == refundAmountCents) {
                score += 40
            } else if (abs(tx.amountCents - refundAmountCents) <= tx.amountCents / 2L) {
                score += 10
            }

            // 时间越贴近分数越高（最高 +20）
            val daysAgo = (deltaMs / 86_400_000L).toInt()
            score += (20 - daysAgo).coerceAtLeast(0)

            if (score >= MIN_MATCH_SCORE && score > bestScore) {
                bestScore = score
                best = tx
            }
        }
        return best
    }

    private fun cleanRefundPrefix(text: String): String =
        text.removePrefix("退款-")
            .removePrefix("退款")
            .removePrefix("退回-")
            .removePrefix("退回")
            .trim()
}
