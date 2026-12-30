package com.traceledger.app.domain.usecase

import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.rules.MerchantRuleMatcher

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
 * 在当前账户的近 30 天支出中选择退款原单。优先唯一同额消费，其次为唯一可部分退款的消费。
 * 商户不明或原单有歧义时保留独立退款，避免自动改错账。手工指定原单继续走单独的核对流程。
 */
object RefundOffsetEngine {

    private const val WINDOW_MS = 30L * 86_400_000L
    private const val FUTURE_TOLERANCE_MS = 60_000L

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
        if (refundAmountCents <= 0L) return null
        // 先去掉退款前缀，否则“退款-南园面包店”中的商户全名会被识别为分店后缀。
        val refundName = cleanRefundPrefix(refundMerchant.trim()).lowercase()
        val merchant = MerchantRuleMatcher.normalizeKeyword(refundName)
        if (merchant.isBlank()) return null

        var exact: Transaction? = null
        var partial: Transaction? = null
        var multiplePartial = false
        for (tx in candidates) {
            if (tx.type != TransactionType.EXPENSE || tx.status != RecordStatus.CONFIRMED || !tx.affectsBalance) continue
            if (tx.amountCents < refundAmountCents) continue
            if (tx.occurredAt > refundOccurredAt + FUTURE_TOLERANCE_MS ||
                tx.occurredAt < refundOccurredAt - WINDOW_MS) continue
            val originalName = tx.merchant.trim().lowercase()
            if (MerchantRuleMatcher.normalizeKeyword(originalName) != merchant) continue
            // 一端只有总店名时允许匹配。双方明确写出不同门店时不合并。
            if (refundName != merchant && originalName != merchant && originalName != refundName) continue

            if (tx.amountCents == refundAmountCents) {
                if (exact != null) return null
                exact = tx
            } else {
                if (partial != null) multiplePartial = true
                partial = tx
            }
        }

        return exact ?: partial.takeUnless { multiplePartial }
    }

    private fun cleanRefundPrefix(text: String): String =
        text.removePrefix("退款-")
            .removePrefix("退款")
            .removePrefix("退回-")
            .removePrefix("退回")
            .trim()
}
