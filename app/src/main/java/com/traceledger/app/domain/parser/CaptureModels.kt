package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType

/**
 * 多通道统一捕获事件（适配器模式目标接口）。
 * 通知栏、银行短信、无障碍页面、OCR 识别结果均规整为本模型后进入责任链管线。
 */
data class RawCaptureEvent(
    val channel: CaptureChannel,
    val sourcePackage: String,
    val title: String,
    val content: String,
    val timestamp: Long
) {
    val combinedText: String
        get() = if (title.isBlank()) content else "$title $content"
}

/**
 * 规则引擎解析产出的结构化草稿。
 */
data class ParsedDraft(
    val amountCents: Long,
    val type: TransactionType,
    val merchant: String,
    val suggestedCategoryName: String,
    val cardLast4: String? = null,
    val paymentMethodHint: String? = null,
    val note: String = "",
    val dedupFingerprint: String = "",
    val sourceChannel: CaptureChannel,
    val sourcePackage: String,
    val ruleId: String,
    val occurredAt: Long,
    val sanitizedSnippet: String,
    val rawEvidence: String = "",
    val merchantAlternatives: List<String> = emptyList()
)

/**
 * 解析管线三态结果。
 */
sealed interface ParseResult {
    data class Matched(val draft: ParsedDraft) : ParseResult
    data class FilteredNoise(val reason: String) : ParseResult
    data object Unmatched : ParseResult
}
