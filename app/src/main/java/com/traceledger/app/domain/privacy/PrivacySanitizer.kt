package com.traceledger.app.domain.privacy

import com.traceledger.app.core.common.MoneyFormatter
import java.security.SecureRandom
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/**
 * 本地隐私脱敏档位（严禁绕过本网关直连外部大模型）。
 */
enum class PrivacyMode(val title: String, val desc: String) {
    L1_AGGREGATE_ONLY(
        title = "L1 纯聚合摘要（推荐）",
        desc = "仅上传分类占比、同环比与预算进度，绝不发送任何单笔流水、商户与账户名"
    ),
    L2_PII_MASK(
        title = "L2 PII 正则脱敏",
        desc = "允许对复杂票据/单句执行本地脱敏后外发，强制剥离卡号、手机、身份证、单号与人名"
    )
}

@Serializable
data class CategoryStatPayload(
    val category: String,
    val amountYuan: String,
    val ratioPercent: String
)

data class FinanceAggregateContext(
    val periodLabel: String,
    val netExpenseCents: Long,
    val incomeCents: Long,
    val budgetUsedRatio: Float,
    val dailySafeToSpendCents: Long,
    val categoryTotals: List<Pair<String, Long>>,
    val unusualCount: Int? = null,
    val bandCounts: List<Int> = emptyList(),
    // 仅供本地预算问答使用，自定义分类名称不进入外发摘要。
    val categoryLimits: Map<String, Long> = emptyMap()
)

data class SanitizedPacket(
    val mode: PrivacyMode,
    val sanitizedPayload: String,
    val auditPairs: List<Pair<String, String>>,
    val strippedFieldCount: Int,
    val ratioFactor: Double = 1.0
)

data class PrivacyAuditRecord(
    val id: Long = 0L,
    val createdAt: Long,
    val mode: PrivacyMode,
    val ratioPerturbed: Boolean,
    val provider: String,
    val sanitizedPayload: String,
    val strippedFieldCount: Int,
    val status: String
)

/**
 * TraceLedger 核心安全防线：本地隐私脱敏网关（Proxy + Strategy）。
 *
 * 1. L1 聚合模式：基于本地 SQL 精确聚合结果构造统计摘要；可选启用比例系数扰动（k ∈ [0.37, 2.83]），
 *    令云端连用户的真实消费绝对额也无法获知，返回后再在本地按 1/k 还原展示。
 * 2. L2 正则脱敏模式：基于多组正则精确剥离 6 类 PII，并返回被剥离字段计数用于透明审计。
 */
class PrivacySanitizer {
    // 只对汇总值作比例扰动，不能代替单笔脱敏或加密。
    private val random = SecureRandom()
    private fun newFactor(): Double {
        var hundredths: Int
        do { hundredths = 37 + random.nextInt(247) } while (hundredths in 92..108)
        return hundredths / 100.0
    }

    // 使用否定前后瞻而非 \b，避免中文字符紧邻数字时（如“身份证3202...”）词边界失效
    private val idCardRegex = Regex("""(?<!\d)\d{17}[\dXx](?![\dA-Za-z])""")
    private val phoneRegex = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    private val emailRegex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val longOrderOrCardRegex = Regex("""(?<!\d)\d{12,}(?!\d)""")
    private val urlRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val cardTailRegex = Regex("""((?:尾号|尾数|信用卡|借记卡|储蓄卡|银行卡|账号|卡号)\s*[*（(]*\s*)\d{4}(?!\d)""")
    private val addressRegex = Regex("""(?:地址[：:]?\s*|[\u4e00-\u9fa5]{2,12}(?:路|街|巷))[^，,。；;\n]{1,48}""")
    private val personTransferRegex = Regex("""(向|给|收到)([\u4e00-\u9fa5]{2,4})(转账|付款|收款|红包)""")

    fun sanitizeAggregate(
        context: FinanceAggregateContext,
        enableRatioPerturbation: Boolean,
        customFactor: Double? = null
    ): SanitizedPacket {
        val factor = if (enableRatioPerturbation) {
            (customFactor ?: newFactor()).coerceIn(0.37, 2.83)
        } else {
            1.0
        }

        val totalCatCents = context.categoryTotals.sumOf { it.second }.coerceAtLeast(1L)
        val perturbedExpense = scaleCents(context.netExpenseCents, factor)
        val perturbedIncome = scaleCents(context.incomeCents, factor)
        val perturbedDaily = scaleCents(context.dailySafeToSpendCents, factor)

        val topCats = context.categoryTotals.take(6).map { (name, cents) ->
            val pct = String.format(java.util.Locale.ROOT, "%.1f%%", cents.toDouble() * 100.0 / totalCatCents.toDouble())
            CategoryStatPayload(
                category = name.takeIf { it in setOf("餐饮", "饮品", "交通", "日用", "学习", "居家") } ?: "其他",
                amountYuan = MoneyFormatter.formatUnsigned(scaleCents(cents, factor)),
                ratioPercent = pct
            )
        }

        val usedPct = (context.budgetUsedRatio * 100).toInt()
        val stripped = listOf("单笔流水明细", "银行卡号/尾号", "转账人名", "订单流水号", "门店与备注")

        val payloadText = buildJsonObject {
            put("mode", "L1_AGGREGATE_ONLY")
            put("period", context.periodLabel)
            put("ratio_perturbed", enableRatioPerturbation)
            put("net_expense", MoneyFormatter.formatUnsigned(perturbedExpense))
            put("income", MoneyFormatter.formatUnsigned(perturbedIncome))
            put("budget_used_percent", usedPct)
            put("daily_safe_to_spend", MoneyFormatter.formatUnsigned(perturbedDaily))
            context.unusualCount?.let {
                put("unusual_payment_count", it)
                put("price_group_counts_ascending", buildJsonArray { context.bandCounts.forEach { n -> add(n) } })
            }
            put("categories", buildJsonArray {
                topCats.forEach { item ->
                    add(buildJsonObject {
                        put("name", item.category)
                        put("amount", item.amountYuan)
                        put("ratio", item.ratioPercent)
                    })
                }
            })
        }.toString()

        val auditPairs = listOf(
            "脱敏模式" to if (enableRatioPerturbation) "L1 聚合 + 金额比例扰动" else "L1 纯聚合摘要",
            "分析周期" to "${context.periodLabel} · 预算使用 $usedPct%",
            "外发类目数" to "${topCats.size} 个分类占比（不含单笔明细）",
            "已拦截 PII" to stripped.joinToString("、")
        )

        return SanitizedPacket(
            mode = PrivacyMode.L1_AGGREGATE_ONLY,
            sanitizedPayload = payloadText,
            auditPairs = auditPairs,
            strippedFieldCount = stripped.size,
            ratioFactor = factor
        )
    }

    /**
     * L2 单句/票据文本 PII 正则剥离（时间复杂度 O(L)）。
     */
    fun sanitizeFreeText(rawText: String): SanitizedPacket {
        var strippedCount = 0
        var sanitized = rawText

        sanitized = idCardRegex.replace(sanitized) {
            strippedCount++
            "[ID_CARD]"
        }
        sanitized = phoneRegex.replace(sanitized) {
            strippedCount++
            "[PHONE]"
        }
        sanitized = emailRegex.replace(sanitized) {
            strippedCount++
            "[EMAIL]"
        }
        sanitized = longOrderOrCardRegex.replace(sanitized) {
            strippedCount++
            "[ORDER_OR_CARD_ID]"
        }
        sanitized = urlRegex.replace(sanitized) { strippedCount++; "[URL]" }
        sanitized = addressRegex.replace(sanitized) { strippedCount++; "[ADDR]" }
        var cardIdx = 0
        sanitized = cardTailRegex.replace(sanitized) { mr ->
            strippedCount++
            cardIdx++
            "${mr.groupValues[1]}[CARD_$cardIdx]"
        }
        var personIdx = 0
        sanitized = personTransferRegex.replace(sanitized) { mr ->
            strippedCount++
            personIdx++
            "${mr.groupValues[1]}[PERSON_$personIdx]${mr.groupValues[3]}"
        }

        return SanitizedPacket(
            mode = PrivacyMode.L2_PII_MASK,
            sanitizedPayload = sanitized,
            auditPairs = listOf(
                "脱敏模式" to "L2_PII_MASK（正则实体替换）",
                "已剥离敏感项" to "$strippedCount 处 PII 已替换为占位符",
                "实发脱敏文本" to sanitized.take(120)
            ),
            strippedFieldCount = strippedCount,
            ratioFactor = 1.0
        )
    }

    /** 卡尾号只供本地解析，绝不要求远端返回卡片编号。 */
    fun sanitizeCaptureText(rawText: String): SanitizedPacket = sanitizeFreeText(rawText)

    fun allowCapture(mode: PrivacyMode, enabled: Boolean, automatic: Boolean): Boolean =
        mode == PrivacyMode.L2_PII_MASK && (!automatic || enabled)

    /** L1 只传本地选择的意图，不拼接用户原话。L2 显式开启后才允许脱敏问句。 */
    fun financeRequest(question: String, summary: String, mode: PrivacyMode): String {
        val intent = if (mode == PrivacyMode.L2_PII_MASK) sanitizeFreeText(question).sanitizedPayload else when {
            "预算" in question || "节省" in question -> "分析预算使用与节省空间"
            "异常" in question || "大额" in question -> "结合偏高笔数分析支出分布，不推测具体交易"
            "收入" in question || "结余" in question -> "分析收支结余"
            else -> "分析本周期消费结构与变化"
        }
        return "分析目标：$intent\n本地脱敏聚合数据：\n$summary"
    }

    /** 仅还原货币标记后的数值。 */
    fun restorePerturbedText(aiResponse: String, ratioFactor: Double): String {
        if (ratioFactor == 1.0 || ratioFactor <= 0.0) return aiResponse
        val moneyRegex = Regex("""([¥￥])(\d+(?:,\d{3})*(?:\.\d{1,2})?)""")
        return moneyRegex.replace(aiResponse) { mr ->
            val cents = MoneyFormatter.parseYuanToCents(mr.groupValues[2]) ?: return@replace mr.value
            val restoredCents = cents.toBigDecimal().divide(ratioFactor.toBigDecimal(), 0, java.math.RoundingMode.HALF_UP).longValueExact()
            "${mr.groupValues[1]}${MoneyFormatter.formatUnsigned(restoredCents)}"
        }
    }

    private fun scaleCents(cents: Long, factor: Double): Long =
        if (factor == 1.0) cents else cents.toBigDecimal().multiply(factor.toBigDecimal()).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact()
}
