package com.traceledger.app.domain.parser

import com.traceledger.app.domain.rules.LocalCategoryHints
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType

/**
 * 纯函数无障碍完成态结果页解析引擎（严格白名单：仅限微信与支付宝，可全量 JVM 单元测试）。
 *
 * 设计原则：
 * 1. 先排雷：遇到聊天窗口、历史账单列表、通讯录/朋友圈等页面特征词，直接丢弃，绝不误抓；
 * 2. 只认完成态结果页锚点（支付成功、已存入零钱/余额、收款成功、转账成功、待对方收款）；
 * 3. 提取金额（支持独立小数与跨节点金额）、商户/对方名与付款方式后产出 ParsedDraft。
 */
object AccessibilityPageParser {

    val ALLOWED_PACKAGES = setOf(
        "com.tencent.mm",
        "com.eg.android.AlipayGphone"
    )

    private val chatOrListBlacklist = listOf(
        "按住说话", "发送", "全部账单", "月度统计", "账单筛选",
        "余额明细", "收支分析", "总支出", "选择聊天", "朋友圈", "通讯录", "搜索聊天记录"
    )

    private val standaloneAmountRegex = Regex("""^[+-]?\s*[¥￥]?\s*(\d+(?:,\d{3})*\.\d{1,2})\s*元?$""")
    private val inlineCurrencyRegex = Regex("""[¥￥]\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)""")
    private val yuanAmountRegex = Regex("""(\d+(?:,\d{3})*\.\d{1,2})\s*元""")

    private val noiseNodeTexts = setOf(
        "支付成功", "付款成功", "交易成功", "转账成功", "收款成功",
        "已存入零钱", "已存入余额", "已放入余额", "可直接消费", "已收款", "待对方收款",
        "完成", "账单详情", "交易方式", "付款方式", "支付方式", "元", "微信支付", "支付宝",
        "回首页", "支付有礼", "附近神券", "更多", "联系商家", "客服", "查看账单", "全部账单"
    )

    private val adBoundaryKeywords = listOf(
        "支付有礼", "附近神券", "森林能量", "支付宝积分", "芭芭农场", "为你推荐", "为您推荐"
    )

    fun parse(
        packageName: String,
        rawTexts: List<String>,
        timestamp: Long = System.currentTimeMillis()
    ): ParsedDraft? {
        if (packageName !in ALLOWED_PACKAGES) return null

        val cleaned = rawTexts
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 64 }
        if (cleaned.size < 2) return null

        // 严格防误触：若页面属于聊天输入框或历史账单列表，立刻放弃
        val joined = cleaned.joinToString("\n")
        if (chatOrListBlacklist.any { joined.contains(it) }) {
            return null
        }

        // 截断底部推荐广告区，避免把广告价格当成支付额
        val adBoundaryIdx = cleaned.indexOfFirst { line ->
            adBoundaryKeywords.any { kw -> line.contains(kw) }
        }
        val lines = if (adBoundaryIdx >= 3) cleaned.subList(0, adBoundaryIdx) else cleaned
        val fullText = lines.joinToString("\n")

        val matchedAnchor = when (packageName) {
            "com.tencent.mm" -> detectWeChatResultPage(fullText)
            "com.eg.android.AlipayGphone" -> detectAlipayResultPage(fullText)
            else -> null
        } ?: return null

        val (ruleId, type, defaultMerchant) = matchedAnchor
        val amountMatch = extractAmount(lines, fullText) ?: return null
        val (amountCents, amountIdx) = amountMatch
        if (amountCents !in 1L..50_000_000L) return null

        val merchant = extractCounterparty(lines, amountIdx, fullText, defaultMerchant)
        val paymentMethod = extractPaymentMethod(lines)
        val cardLast4 = Regex("""(?:尾号|\(|（)(\d{4})(?:\)|）)?""")
            .find(paymentMethod ?: fullText)
            ?.groupValues
            ?.get(1)

        val category = if (type != TransactionType.INCOME &&
            ("transfer" in ruleId || "redpacket" in ruleId)
        ) "日用" else LocalCategoryHints.suggest(merchant, type)
        val amountStr = MoneyFormatter.formatUnsigned(amountCents)
        val rawEvidence = lines.take(18).joinToString("\n").take(600)

        return ParsedDraft(
            amountCents = amountCents,
            type = type,
            merchant = merchant,
            suggestedCategoryName = category,
            cardLast4 = cardLast4,
            paymentMethodHint = paymentMethod,
            note = if (ruleId.contains("redpacket")) "红包自动识别" else "",
            sourceChannel = CaptureChannel.ACCESSIBILITY,
            sourcePackage = packageName,
            ruleId = ruleId,
            occurredAt = timestamp,
            sanitizedSnippet = "页面识别 [$ruleId] · 商户「$merchant」· 金额 $amountStr",
            rawEvidence = rawEvidence
        )
    }

    private fun detectWeChatResultPage(fullText: String): Triple<String, TransactionType, String>? = when {
        (fullText.contains("已存入零钱") || fullText.contains("可直接消费")) && fullText.contains("红包") ->
            Triple("a11y_wechat_redpacket_in", TransactionType.INCOME, "微信红包")
        fullText.contains("已收款") || fullText.contains("已存入零钱") ->
            Triple("a11y_wechat_transfer_in", TransactionType.INCOME, "微信收款")
        fullText.contains("待对方收款") || fullText.contains("已转账给") ->
            Triple("a11y_wechat_transfer_out", TransactionType.EXPENSE, "微信转账")
        fullText.contains("支付成功") || fullText.contains("付款成功") ->
            Triple("a11y_wechat_pay_done", TransactionType.EXPENSE, if (fullText.contains("红包")) "微信发红包" else "微信消费")
        else -> null
    }

    private fun detectAlipayResultPage(fullText: String): Triple<String, TransactionType, String>? = when {
        (fullText.contains("已存入余额") || fullText.contains("已放入余额")) && fullText.contains("红包") ->
            Triple("a11y_alipay_redpacket_in", TransactionType.INCOME, "支付宝红包")
        fullText.contains("收款成功") || (fullText.contains("已存入余额") && fullText.contains("收款")) ->
            Triple("a11y_alipay_transfer_in", TransactionType.INCOME, "支付宝收款")
        fullText.contains("转账成功") || fullText.contains("已转出") ->
            Triple("a11y_alipay_transfer_out", TransactionType.EXPENSE, "支付宝转账")
        fullText.contains("支付成功") || fullText.contains("付款成功") ->
            Triple("a11y_alipay_pay_done", TransactionType.EXPENSE, if (fullText.contains("红包")) "支付宝发红包" else "支付宝消费")
        else -> null
    }

    private fun extractAmount(lines: List<String>, fullText: String): Pair<Long, Int>? {
        for (i in lines.indices) {
            val line = lines[i]
            val m = standaloneAmountRegex.find(line) ?: continue
            val cents = MoneyFormatter.parseYuanToCents(m.groupValues[1]) ?: continue
            if (cents in 1L..50_000_000L) return cents to i
        }
        inlineCurrencyRegex.findAll(fullText)
            .mapNotNull { MoneyFormatter.parseYuanToCents(it.groupValues[1]) }
            .filter { it in 1L..50_000_000L }
            .maxOrNull()
            ?.let { return it to -1 }

        yuanAmountRegex.findAll(fullText)
            .mapNotNull { MoneyFormatter.parseYuanToCents(it.groupValues[1]) }
            .filter { it in 1L..50_000_000L }
            .maxOrNull()
            ?.let { return it to -1 }

        return null
    }

    private fun extractCounterparty(
        lines: List<String>,
        amountIdx: Int,
        fullText: String,
        defaultMerchant: String
    ): String {
        Regex("""来自\s*([^\s\n]{1,20}?)\s*的红包""").find(fullText)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return "${it}的红包".take(28) }

        lines.firstOrNull { it.endsWith("的红包") && it.length in 4..24 }?.let { return it }

        val labelRegex = Regex("""^(?:收款方|付款给|收款人|商户名称|收款商户)\s*[:：]?\s*(.+)$""")
        for (i in lines.indices) {
            labelRegex.find(lines[i])?.groupValues?.get(1)?.trim()?.takeIf { it.length >= 2 }?.let {
                return it.take(28)
            }
        }

        val numOnlyRegex = Regex("""^[+-]?[¥￥]?\d+(?:,\d{3})*(?:\.\d{1,2})?元?$""")
        if (amountIdx >= 0) {
            val probeIndices = listOf(amountIdx - 1, amountIdx + 1, amountIdx + 2, amountIdx - 2)
                .filter { it in lines.indices }
            for (idx in probeIndices) {
                val cand = lines[idx].trim().removePrefix("✓").trim()
                if (cand.length in 2..28 &&
                    cand !in noiseNodeTexts &&
                    !numOnlyRegex.matches(cand) &&
                    !cand.contains("单号") &&
                    !cand.contains("时间") &&
                    !cand.contains("余额") &&
                    !cand.contains("零钱")
                ) {
                    return cand
                }
            }
        }
        return defaultMerchant
    }

    private fun extractPaymentMethod(lines: List<String>): String? {
        val labels = setOf("交易方式", "付款方式", "支付方式")
        for (i in lines.indices) {
            val line = lines[i]
            val matched = labels.firstOrNull { line == it || line.startsWith("$it:") || line.startsWith("$it：") || line.startsWith("$it ") }
                ?: continue
            val rest = line.removePrefix(matched).trimStart(':', '：', ' ').trim()
            if (rest.isNotEmpty()) return rest.take(36)
            if (i + 1 < lines.size) {
                val next = lines[i + 1].trim()
                if (next.isNotEmpty() && next !in noiseNodeTexts) return next.take(36)
            }
        }
        return null
    }
}
