package com.traceledger.app.domain.rules

import com.traceledger.app.domain.model.MerchantRule

/**
 * 商户名称归一化与自动归类规则匹配器（纯 Kotlin，可 100% 单元测试）。
 *
 * 将带括号或连字符分店后缀的商户名称归一化为主商户名，
 * 优先精确匹配，其次按关键词长度降序、命中次数降序命中最佳分类规则。
 */
object MerchantRuleMatcher {
    /** 支付通知、截图和账单导入的缺省显示名不代表某一家商户。 */
    internal val placeholders = setOf(
        "微信消费", "微信退款", "微信收款",
        "支付宝消费", "支付宝退款", "支付宝收款",
        "云闪付消费",
        "银行卡消费", "银行卡退款", "银行卡入账",
        "自动捕获支出", "日常消费", "截图识别账单", "导入账单", "语音/自然语言记账"
    )

    private val ParenSuffixRegex = Regex("""[\(（][^\)）]{1,18}[\)）]$""")
    private val DashBranchRegex = Regex("""[-—_]([^-—_]*(?:店|校区|分店|号店|驿站|广场))$""")

    /**
     * 提取归一化后的商户关键词（小写、去括号分店名与常见门店后缀）。
     */
    fun normalizeKeyword(merchant: String): String {
        var cleaned = merchant.trim().lowercase()
        repeat(2) {
            cleaned = cleaned.replace(ParenSuffixRegex, "").trim()
            cleaned = cleaned.replace(DashBranchRegex, "").trim()
        }
        return cleaned.takeUnless { it in placeholders }.orEmpty()
    }

    /**
     * 在已有规则集中匹配最契合的商户归类规则。
     */
    fun matchRule(merchant: String, rules: List<MerchantRule>): MerchantRule? {
        if (rules.isEmpty()) return null
        val normalized = normalizeKeyword(merchant)
        // 与记住商户时的长度要求一致，避免单字旧规则通过精确匹配生效。
        if (normalized.length < 2) return null

        // 1. 优先精确相等命中（按命中次数降序兜底）
        rules.filter { it.merchantKeyword == normalized }
            .maxByOrNull { it.hitCount }
            ?.let { return it }

        // 2. 其次关键词包含匹配（最长关键词优先，再按命中次数降序）
        return rules
            .filter { rule ->
                rule.merchantKeyword.length >= 2 && rule.merchantKeyword !in placeholders && normalized.contains(rule.merchantKeyword)
            }
            .sortedWith(
                compareByDescending<MerchantRule> { it.merchantKeyword.length }
                    .thenByDescending { it.hitCount }
            )
            .firstOrNull()
    }
}
