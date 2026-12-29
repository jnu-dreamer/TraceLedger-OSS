package com.traceledger.app.domain.parser

import com.traceledger.app.domain.rules.LocalCategoryHints
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType

/**
 * 自然语言一句记多笔解析器（Text-to-Ledger，纯本地零延迟离线运行）。
 *
 * 示例：
 * "中午和室友吃火锅AA我付了86，微信付款，顺便买了两瓶水6块5"
 * → 自动拆分为 2 条结构化 ParsedDraft：
 *   1. 吃火锅AA - ¥86.00（餐饮 · 微信）
 *   2. 买两瓶水 - ¥6.50（饮品 · 微信）
 */
class NaturalLanguageLedgerParser {

    private val clauseSplitter = Regex("""[，,。；;\n]+|(?:\s*(?:然后|顺便|还有|另外|以及|又)\s*)""")

    // 支持 "86.50元"、"86块5"、"6块"、"¥18.5"、"花了32"、"付了86"
    private val yuanJiaoRegex = Regex("""(\d+)\s*[块元]\s*(\d)""")
    private val standardAmountRegex = Regex(
        """(?:¥|￥|花了|付了|消费|支出|支付|买了|收入|赚了|收到|转入|退了|退款|共|合计)?\s*(\d+(?:\.\d{1,2})?)\s*(?:元|块|RMB)?"""
    )

    private val incomeKeywords = listOf("工资", "津贴", "奖学金", "兼职", "收入", "收到", "赚了", "红包收入", "报销到账")
    private val refundKeywords = listOf("退款", "退了", "退回", "退货")

    fun parseMultiple(rawSentence: String, nowMillis: Long = System.currentTimeMillis()): List<ParsedDraft> {
        val trimmed = rawSentence.trim()
        if (trimmed.isEmpty()) return emptyList()

        val globalPackage = detectSourcePackage(trimmed)
        val rawClauses = clauseSplitter.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }

        val results = mutableListOf<ParsedDraft>()
        for (clause in rawClauses) {
            val amountCents = extractAmountCents(clause) ?: continue
            if (amountCents <= 0L) continue

            val type = when {
                refundKeywords.any { clause.contains(it) } -> TransactionType.REFUND
                incomeKeywords.any { clause.contains(it) } -> TransactionType.INCOME
                else -> TransactionType.EXPENSE
            }

            val pkg = detectSourcePackage(clause).ifEmpty { globalPackage }
            val merchant = extractCleanMerchant(clause)
            val category = LocalCategoryHints.suggest(merchant, type, detail = clause)

            results += ParsedDraft(
                amountCents = amountCents,
                type = type,
                merchant = merchant,
                suggestedCategoryName = category,
                cardLast4 = Regex("""尾号\s*(\d{4})""").find(clause)?.groupValues?.get(1),
                sourceChannel = CaptureChannel.MANUAL,
                sourcePackage = pkg.ifEmpty { "com.traceledger.app" },
                ruleId = "nlp_local_v1",
                occurredAt = nowMillis,
                sanitizedSnippet = "自然语言解析 · 「$merchant」¥${MoneyFormatter.formatUnsigned(amountCents)}"
            )
        }
        return results
    }

    private fun extractAmountCents(clause: String): Long? {
        // 先匹配口语“6块5 / 12元8”
        yuanJiaoRegex.find(clause)?.let { m ->
            val yuan = m.groupValues[1].toLongOrNull() ?: return@let
            val jiao = m.groupValues[2].toLongOrNull() ?: return@let
            return yuan * 100L + jiao * 10L
        }
        // 避免把日期/尾号当金额：先剥离 "尾号XXXX" 与 "X月X日"
        val cleaned = clause
            .replace(Regex("""尾号\s*\d{4}"""), "")
            .replace(Regex("""\d{1,2}月\d{1,2}[日号]"""), "")
            .replace(Regex("""\d{1,2}:\d{2}"""), "")

        val candidates = standardAmountRegex.findAll(cleaned)
            .mapNotNull { m -> MoneyFormatter.parseYuanToCents(m.groupValues[1]) }
            .filter { it > 0L }
            .toList()
        return candidates.lastOrNull()
    }

    private fun detectSourcePackage(text: String): String = when {
        text.contains("微信") -> "com.tencent.mm"
        text.contains("支付宝") || text.contains("花呗") -> "com.eg.android.AlipayGphone"
        text.contains("云闪付") -> "com.unionpay"
        text.contains("银行") || text.contains("招行") || text.contains("建行") || text.contains("信用卡") -> "sms"
        else -> ""
    }

    private fun extractCleanMerchant(clause: String): String {
        val stripped = clause
            .replace(yuanJiaoRegex, "")
            .replace(Regex("""(?:¥|￥)?\s*\d+(?:\.\d{1,2})?\s*(?:元|块|RMB)?"""), "")
            .replace(Regex("""(?:今天|昨天|中午|早上|晚上|刚刚|我|用|在|向|微信付款|支付宝付款|微信|支付宝|花了|付了|支付了|消费了|顺便)"""), "")
            .replace(Regex("""[，,。：:、\s]+"""), " ")
            .trim()
        return stripped.take(20).ifBlank { "语音/自然语言记账" }
    }
}
