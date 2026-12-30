package com.traceledger.app.domain.parser

import com.traceledger.app.domain.rules.LocalCategoryHints
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * L3 离线 OCR 支付截图与线下小票结构化解析器（纯 Kotlin，可脱离 ML Kit 独立单测）。
 *
 * 针对微信支付凭证、支付宝账单详情（消费 / 无符号退款 / 骑行卡与优惠 0.00 元抵扣）、
 * 美团/京东/抖音订单截图以及线下纸质小票进行了专项锚点解析优化。
 */
class ReceiptOcrParser {

    // 紧邻主金额下方的交易状态锚点词
    private val statusAnchors = listOf(
        "自动扣款成功",
        "退款成功",
        "已全额退款",
        "部分退款成功",
        "交易成功",
        "支付成功",
        "付款成功",
        "收款成功",
        "已存入零钱",
        "已存入余额",
        "已收钱",
        "对方已收钱",
        "已收款",
        "转账成功",
        "待对方收款",
        "已转账"
    )

    // 独立主金额行（允许 0.00 / -0.00 / 无符号 59.90 / 一位小数 / 带千分位与货币符号）
    private val standaloneAmountRegex = Regex("""^([+-])?\s*[¥￥]?\s*(\d+(?:,\d{3})*\.\d{1,2})$""")

    // 强关键词金额行（小票/订单页）
    private val prioritizedAmountRegex = Regex(
        """(?:实付(?:金额)?|实际支付|合计|总计|支付金额|付款金额|交易金额)\s*[:：]?\s*([+-])?\s*[¥￥]?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)"""
    )

    // 带货币符号金额
    private val signedCurrencyRegex = Regex("""([+-])?\s*[¥￥]\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)""")
    private val negativeLineAmountRegex = Regex("""^-\s*[¥￥]?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)$""")
    private val plainDecimalRegex = Regex("""(?<!\d)(\d+(?:,\d{3})*\.\d{2})(?!\d)""")

    // 真实交易时间解析（兼容 yyyy-MM-dd HH:mm:ss 与 yyyy/MM/dd HH:mm:ss）
    private val dateTimeRegex = Regex(
        """(?<!\d)(\d{4})\s*[-/年]\s*(\d{1,2})\s*[-/月]\s*(\d{1,2})(?:\s*日\s*|\s+)(\d{1,2})\s*[:：]\s*(\d{2})(?:\s*[:：]\s*(\d{2}))?(?!\d)"""
    )
    private val timeLabels = setOf("支付时间", "创建时间", "交易时间", "付款时间", "退款时间", "转账时间", "收钱时间")
    private val paymentMethodLabels = setOf("付款方式", "支付方式", "退款方式", "扣款方式", "交易方式")
    private val productDescLabels = setOf("商品说明", "商品", "交易详情", "转账备注", "收款方备注")
    private val categoryLabels = setOf("账单分类", "交易分类")

    // 支付账单核心强特征词（用于系统截屏自动监听防误触）
    private val paymentFeatureKeywords = listOf(
        "账单详情", "全部账单", "支付成功", "交易成功", "退款成功", "自动扣款成功",
        "当前状态", "支付方式", "付款方式", "交易方式", "支付时间", "收款方全称", "收款方备注",
        "微信支付", "微信支付凭证", "支付宝", "订单金额", "商品说明", "交易单号",
        "商户单号", "实付金额", "账单管理", "已存入零钱", "已存入余额", "对方已收钱", "已收钱", "的红包", "转账成功"
    )

    // 状态栏/导航栏/营销卡噪点行，避免误抓为商户名
    private val noiseTitles = setOf(
        "支付成功", "付款成功", "交易成功", "退款成功", "自动扣款成功",
        "账单详情", "微信支付", "支付宝", "全部账单", "联系商家", "关联记录",
        "查看原账单", "账单管理", "完成", "查看账单", "订单详情", "电子小票",
        "付款方式", "支付方式", "退款方式", "交易方式", "支付时间", "创建时间", "交易时间",
        "交易单号", "商户单号", "收单机构", "收款方全称", "商品说明", "交易详情",
        "支付奖励", "温馨提示", "更多", "账单分类", "标签", "计入收支", "备注",
        "管理免密支付", "退", "支", "收",
        "回首页", "支付有礼", "附近神券", "一键领", "立即抢", "去看看",
        "去签到", "换一批", "食神卡", "点击追剧", "报障", "客服",
        "本次骑行", "赚奖励金"
    )

    // 支付结果页底部营销广告分界词（匹配后截断其后所有营销内容，严防误抓下方推荐门店与红包金额）
    private val adSectionBoundaryKeywords = listOf(
        "支付有礼", "附近神券", "森林能量", "支付宝积分", "芭芭农场",
        "限时抢", "赚奖励金", "点击追剧", "为你推荐", "为您推荐"
    )

    private val leadingStatusIconRegex = Regex("""^[✓√✔○◎©®@●•\*vVoO0]\s*""")
    private val trailingLineAmountRegex = Regex("""\s+[+-]?\s*[¥￥]?\s*\d+(?:,\d{3})*\.\d{1,2}$""")

    // 抵扣项关键词（骑行卡、满减、红包、立减、优惠券、积分抵扣等）
    private val deductionKeywords = listOf(
        "骑行卡", "单车卡", "月卡", "次卡", "抵扣", "立减", "满减", "优惠", "红包", "代金券", "折扣"
    )

    /**
     * 判断一张截屏 OCR 文本是否属于支付/账单凭据（供系统截屏自动监听做前置门控，严防误记聊天截图）。
     */
    fun isLikelyPaymentScreenshot(lines: List<String>): Boolean {
        if (lines.size < 3) return false
        val fullText = lines.joinToString("\n")
        var hitCount = 0
        for (kw in paymentFeatureKeywords) {
            if (fullText.contains(kw)) hitCount++
        }
        val hasStatusAnchor = statusAnchors.any { fullText.contains(it) }
        val hasAmount = lines.any { standaloneAmountRegex.matches(it.trim()) } ||
            signedCurrencyRegex.containsMatchIn(fullText) ||
            prioritizedAmountRegex.containsMatchIn(fullText)
        return hasAmount && (hitCount >= 2 || (hasStatusAnchor && hitCount >= 1))
    }

    /** 从首轮 OCR 文本解析账单，保留原文证据。 */
    fun parseOcrLines(
        lines: List<String>,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ParsedDraft? = parseForReview(lines, nowMillis, zoneId)?.draft

    /** 行号对应输入列表，避免过滤噪声或出现同名行后裁错区域。 */
    internal data class Reading(val draft: ParsedDraft, val merchantLineIndex: Int?)

    /** 首轮提取商户位置，复核时只允许同一区域的读数影响商户相关字段。 */
    internal fun parseForReview(
        lines: List<String>,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        merchantChecks: List<String> = emptyList()
    ): Reading? {
        val indices = lines.indices.filter { lines[it].isNotBlank() && !isStatusBarNoise(lines[it]) }
        val cleanedLines = indices.map { lines[it].trim() }
        if (cleanedLines.isEmpty()) return null

        // 若存在底部营销广告卡（如「支付有礼 / 附近神券 / 森林能量」），仅在主体信息之外截断，严防误抓广告商户与金额
        val adBoundaryIdx = cleanedLines.indexOfFirst { line ->
            adSectionBoundaryKeywords.any { kw -> line.contains(kw) }
        }
        val effectiveLines = if (adBoundaryIdx >= 3) {
            cleanedLines.subList(0, adBoundaryIdx)
        } else {
            cleanedLines
        }

        val fullText = effectiveLines.joinToString("\n")
        val statusIdx = findStatusAnchorIndex(effectiveLines)

        // 1. 判定交易方向（退款 > 收入 > 支出）
        val type = when {
            fullText.contains("退款成功") || fullText.contains("已退回") ||
                fullText.contains("已全额退款") || fullText.contains("退还") -> TransactionType.REFUND
            fullText.contains("收款成功") || fullText.contains("转入成功") ||
                fullText.contains("已存入零钱") || fullText.contains("已存入余额") ||
                fullText.contains("已收款") || fullText.contains("已收钱") && !fullText.contains("对方已收钱") -> TransactionType.INCOME
            else -> TransactionType.EXPENSE
        }

        // 2. 提取主实付金额（兼容账单详情页与支付成功结果页双布局，允许 0.00 / -0.00）
        val primaryAmount = extractPrimaryAmount(effectiveLines, fullText, statusIdx) ?: return null
        val amountCents = primaryAmount.amountCents
        val amountLineIdx = primaryAmount.lineIndex

        // 3. 提取次级财务明细（订单原价、骑行卡/红包抵扣、商品说明、支付方式、账单分类）
        val orderAmountCents = extractLabeledAmount(effectiveLines, setOf("订单金额", "商品金额", "原价"))
        val deductionDesc = extractDeductionDetail(effectiveLines)
        val productDesc = extractLabeledValue(effectiveLines, productDescLabels)
        // 图标偶尔被识别成竖线。只清理付款方式标签，不改写商户名和原始证据。
        val paymentMethod = extractLabeledValue(
            effectiveLines.map { it.trimStart('|', '｜', '丨', ' ') }, paymentMethodLabels
        )?.cleanTrailingChevron()
        val platformCategory = extractLabeledValue(effectiveLines, categoryLabels)?.cleanTrailingChevron()

        // 0 元实付合法性校验：仅当页面具备明确支付状态锚点或抵扣/订单原价上下文时才认可 0.00，防普通页面误判
        if (amountCents < 0L) return null
        if (amountCents == 0L && statusIdx < 0 && orderAmountCents == null && deductionDesc == null) {
            return null
        }

        // 4. 提取真实交易时间（若截图中包含「支付时间/创建时间」，还原真实消费时间）
        val occurredAt = extractOccurredAt(effectiveLines, fullText, zoneId) ?: nowMillis

        // 5. 提取商户名（自动适配 Layout A 账单详情页与 Layout B 支付成功结果页）
        val initial = extractBestMerchant(effectiveLines, amountLineIdx, statusIdx)
        val match = reviewMerchant(initial, merchantChecks)
        val merchant = match.name

        // 6. 识别来源通道与银行卡尾号
        val sourcePkg = when {
            fullText.contains("微信") || fullText.contains("零钱") -> "com.tencent.mm"
            fullText.contains("支付宝") || fullText.contains("余额宝") || fullText.contains("花呗") ||
                fullText.contains("全部账单") || fullText.contains("账单管理") -> "com.eg.android.AlipayGphone"
            fullText.contains("云闪付") -> "com.unionpay"
            else -> "ocr.local"
        }
        val cardLast4 = Regex("""(?:尾号|\(|（)(\d{4})(?:\)|）)?""").find(paymentMethod ?: fullText)?.groupValues?.get(1)

        // 7. 组合备注（对 0.00 骑行卡/优惠抵扣单给出清晰可读的抵扣说明）
        val noteParts = mutableListOf<String>()
        if (amountCents == 0L) {
            orderAmountCents?.takeIf { it > 0L }?.let {
                noteParts.add("原价 ¥${MoneyFormatter.formatUnsigned(it)}")
            }
            deductionDesc?.let { noteParts.add(it) }
            if (noteParts.isEmpty()) noteParts.add("卡券/免密全额抵扣")
        } else {
            deductionDesc?.let { noteParts.add(it) }
        }
        productDesc?.takeIf {
            it.isNotBlank() && it != merchant && !it.startsWith("支付成功") && it.length <= 48
        }?.let { desc ->
            if (noteParts.none { desc in it || it in desc }) {
                noteParts.add(desc)
            }
        }
        val note = noteParts.joinToString(" · ").take(120)

        // 8. 综合平台官方分类与商户/商品语义推断 TraceLedger 分类
        val category = LocalCategoryHints.suggest(
            merchant = merchant,
            detail = productDesc.orEmpty(),
            platformCategory = platformCategory.orEmpty(),
            type = type
        )

        val amountStr = MoneyFormatter.formatUnsigned(amountCents)
        val zeroHint = if (amountCents == 0L && orderAmountCents != null) {
            "（原价 ${MoneyFormatter.formatUnsigned(orderAmountCents)} 全额抵扣）"
        } else ""

        val draft = ParsedDraft(
            amountCents = amountCents,
            type = type,
            merchant = merchant,
            suggestedCategoryName = category,
            cardLast4 = cardLast4,
            paymentMethodHint = paymentMethod,
            note = note,
            sourceChannel = CaptureChannel.OCR,
            sourcePackage = sourcePkg,
            ruleId = if (amountCents == 0L) "mlkit_offline_ocr_zero_deduct_v2" else "mlkit_offline_ocr_v2",
            occurredAt = occurredAt,
            sanitizedSnippet = "本地离线 OCR · 商户「$merchant」· 金额 $amountStr$zeroHint",
            rawEvidence = effectiveLines.joinToString("\n").take(600),
            merchantAlternatives = match.alternatives
        )
        return Reading(draft, indices.getOrNull(match.index))
    }

    private data class AmountMatch(val amountCents: Long, val lineIndex: Int)

    private fun normalizeStatusLine(line: String): String =
        line.trim().replace(leadingStatusIconRegex, "").trim()

    private fun findStatusAnchorIndex(lines: List<String>): Int {
        for (i in lines.indices) {
            val l = normalizeStatusLine(lines[i])
            if (statusAnchors.any { l == it || l.startsWith(it) }) {
                // 跳过嵌套子卡片底部重复的“支付成功”（如支付宝完美校园子卡片），优先取顶部主状态行
                if (i <= 12) return i
            }
        }
        return lines.indexOfFirst { raw ->
            val l = normalizeStatusLine(raw)
            statusAnchors.any { l == it || l.startsWith(it) }
        }
    }

    private fun extractPrimaryAmount(
        lines: List<String>,
        fullText: String,
        statusIdx: Int
    ): AmountMatch? {
        // 策略 1A（账单详情页 Layout A）：紧邻主状态锚点行上方 1~3 行内的独立金额行（如 -300.00 / 59.90 / -0.00）
        if (statusIdx > 0) {
            for (idx in (statusIdx - 1) downTo (statusIdx - 3).coerceAtLeast(0)) {
                val mr = standaloneAmountRegex.find(lines[idx]) ?: continue
                val cents = MoneyFormatter.parseYuanToCents(mr.groupValues[2]) ?: continue
                if (cents in 0L..50_000_000L) {
                    return AmountMatch(cents, idx)
                }
            }
        }

        // 策略 1B（支付成功结果页 Layout B）：紧邻主状态锚点行下方 1~3 行内的独立金额行（如 ✓ 支付成功 → ¥59.90）
        if (statusIdx >= 0) {
            for (idx in (statusIdx + 1) until (statusIdx + 4).coerceAtMost(lines.size)) {
                val mr = standaloneAmountRegex.find(lines[idx]) ?: continue
                val cents = MoneyFormatter.parseYuanToCents(mr.groupValues[2]) ?: continue
                if (cents in 0L..50_000_000L) {
                    return AmountMatch(cents, idx)
                }
            }
        }

        // 策略 2：页面前 10 行内的独立金额行（无状态锚点或状态文本识别残缺时兜底，允许 -0.00）
        for (idx in 0 until lines.size.coerceAtMost(10)) {
            val mr = standaloneAmountRegex.find(lines[idx]) ?: continue
            val cents = MoneyFormatter.parseYuanToCents(mr.groupValues[2]) ?: continue
            if (cents in 0L..50_000_000L) {
                return AmountMatch(cents, idx)
            }
        }

        // 策略 3：强关键词行（实付 / 合计 / 付款金额，兼容线下纸质小票）
        prioritizedAmountRegex.find(fullText)?.let { mr ->
            val cents = MoneyFormatter.parseYuanToCents(mr.groupValues[2])
            if (cents != null && cents in 0L..50_000_000L) {
                return AmountMatch(cents, -1)
            }
        }

        // 策略 4：独立负号金额行
        for (idx in lines.indices) {
            val mr = negativeLineAmountRegex.find(lines[idx]) ?: continue
            val cents = MoneyFormatter.parseYuanToCents(mr.groupValues[1])
            if (cents != null && cents in 0L..50_000_000L) {
                return AmountMatch(cents, idx)
            }
        }

        // 策略 5：带人民币符号金额
        val currencyAmounts = signedCurrencyRegex.findAll(fullText)
            .mapNotNull { MoneyFormatter.parseYuanToCents(it.groupValues[2]) }
            .filter { it in 1L..50_000_000L }
            .toList()
        if (currencyAmounts.isNotEmpty()) return AmountMatch(currencyAmounts.max(), -1)

        // 策略 6：兜底两位小数金额
        val decimals = plainDecimalRegex.findAll(fullText)
            .mapNotNull { MoneyFormatter.parseYuanToCents(it.groupValues[1]) }
            .filter { it in 1L..50_000_000L }
            .toList()
        return decimals.maxOrNull()?.let { AmountMatch(it, -1) }
    }

    private fun extractLabeledAmount(lines: List<String>, labels: Set<String>): Long? {
        for (i in lines.indices) {
            val line = lines[i]
            val matchedLabel = labels.firstOrNull { line == it || line.startsWith("$it ") || line.startsWith("$it:") || line.startsWith("$it：") }
                ?: continue
            val inlineVal = line.removePrefix(matchedLabel).trimStart(':', '：', ' ')
            if (inlineVal.isNotEmpty()) {
                plainDecimalRegex.find(inlineVal)?.let { mr ->
                    MoneyFormatter.parseYuanToCents(mr.groupValues[1])?.let { return it }
                }
            }
            if (i + 1 < lines.size) {
                plainDecimalRegex.find(lines[i + 1])?.let { mr ->
                    MoneyFormatter.parseYuanToCents(mr.groupValues[1])?.let { return it }
                }
            }
        }
        return null
    }

    private fun extractDeductionDetail(lines: List<String>): String? {
        for (i in lines.indices) {
            val line = lines[i]
            val isDeductionLine = deductionKeywords.any { line.contains(it) }
            if (!isDeductionLine || line.contains("商品说明") || line.contains("抵扣骑行费用")) continue

            // 同行包含金额（如 "哈啰骑行卡 -1.80"）
            val inlineAmt = Regex("""-\s*[¥￥]?\s*(\d+(?:\.\d{1,2})?)""").find(line)
            if (inlineAmt != null) {
                val label = line.substringBefore(inlineAmt.value).trim().ifEmpty { "优惠抵扣" }
                return "${label} -¥${inlineAmt.groupValues[1]}"
            }
            // 下一行是负号金额（如上一行 "哈啰骑行卡"，下一行 "-1.80"）
            if (i + 1 < lines.size) {
                val nextAmt = Regex("""^-\s*[¥￥]?\s*(\d+(?:\.\d{1,2})?)$""").find(lines[i + 1])
                if (nextAmt != null) {
                    return "${line.cleanTrailingChevron()} -¥${nextAmt.groupValues[1]}"
                }
            }
        }
        return null
    }

    private fun extractLabeledValue(lines: List<String>, labels: Set<String>): String? {
        for (i in lines.indices) {
            val line = lines[i]
            val matchedLabel = labels.firstOrNull {
                line == it || line.startsWith("$it:") || line.startsWith("$it：") || line.startsWith("$it ")
            } ?: continue
            val rest = line.removePrefix(matchedLabel).trimStart(':', '：', ' ').trim()
            if (rest.isNotEmpty()) return rest
            // 值在下一行；对于「交易详情」可能跳过子卡片头直接寻找有效项
            if (matchedLabel == "交易详情") {
                for (j in (i + 1) until (i + 5).coerceAtMost(lines.size)) {
                    val candidate = lines[j].cleanTrailingChevron()
                    if (candidate.length >= 2 && candidate !in noiseTitles && !candidate.startsWith("共")) {
                        // 优先取具体商品行（如「校园卡充值」），若紧跟完美校园再下一行有更具体说明
                        if (j + 2 < lines.size && lines[j + 1] == "支付成功") {
                            val sub = lines[j + 2].cleanTrailingChevron()
                            if (sub.length >= 2 && sub !in noiseTitles) return "$candidate · $sub"
                        }
                        return candidate
                    }
                }
            } else if (i + 1 < lines.size) {
                val next = lines[i + 1].trim()
                if (next.isNotEmpty() && next !in noiseTitles) {
                    // 商品说明偶尔折成两行（如截图2：退款-仅到店核销麦当劳...\n麦当劳EVA）
                    val second = if (matchedLabel == "商品说明" && i + 2 < lines.size &&
                        lines[i + 2].length <= 24 &&
                        lines[i + 2] !in noiseTitles &&
                        !dateTimeRegex.containsMatchIn(lines[i + 2]) &&
                        !lines[i + 2].endsWith("方式")
                    ) {
                        lines[i + 2].trim()
                    } else ""
                    return if (second.isNotEmpty()) "$next $second" else next
                }
            }
        }
        return null
    }

    private fun extractOccurredAt(lines: List<String>, fullText: String, zoneId: ZoneId): Long? {
        // 优先从「支付时间 / 创建时间 / 交易时间」标签后提取
        val labeled = extractLabeledValue(lines, timeLabels)
        val time = labeled?.let(dateTimeRegex::find) ?: dateTimeRegex.find(fullText) ?: return null
        val (year, month, day, hour, minute, second) = time.destructured
        return try {
            LocalDateTime.of(
                year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt(),
                second.toIntOrNull() ?: 0
            ).atZone(zoneId).toInstant().toEpochMilli()
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    private val merchantLabel = Regex(
        """^(收款方全称|收款方名称|商户全称|商户名称|商家名称|商户名|店铺名称|门店名称|收款方|商户|商家|门店|店铺)(?:[：:\s]+(.*))?$"""
    )
    private val joinedNameLabel = Regex(
        """^(?:收款方全称|收款方名称|商户全称|商户名称|商家名称|店铺名称|门店名称|收款方(?!备注|全称|名称|信息|账号|账户))(.+)$"""
    )
    private val methodLabel = Regex("""^(?:付款|支付|退款|扣款|交易)方式[：:\s]*(.*)$""")
    private val paymentValue = Regex(
        """^(?:(?:微信|支付宝)?(?:零钱通?|余额宝?|花呗)|校园卡|一卡通|银行卡|现金|""" +
            """(?:.*银行)?(?:信用卡|储蓄卡|借记卡)|.*银行(?=[（(]|尾号))(?:[（(].*|尾号.*|支付)?$"""
    )
    private val spaces = Regex("""\s+""")
    private val dateOrNumber = Regex("""^[-+¥￥\d.,:/\s年月日时分秒]+$""")

    private data class MerchantMatch(
        val name: String,
        val index: Int,
        val alternatives: List<String> = emptyList(),
        val corroborated: Boolean = false
    )

    /** 各布局共用同一套排除规则，防止兜底扫描将付款方式的下一行当成商户。 */
    private fun extractBestMerchant(lines: List<String>, amountLineIdx: Int, statusIdx: Int): MerchantMatch {
        val excluded = mutableSetOf<Int>()
        for ((index, line) in lines.withIndex()) {
            val method = methodLabel.matchEntire(line.replace(spaces, "").trimStart('|', '｜', '丨')) ?: continue
            excluded.add(index)
            val next = lines.getOrNull(index + 1) ?: continue
            if (method.groupValues[1].isEmpty() && !merchantLabel.matches(next) && !joinedNameLabel.matches(next)) {
                excluded.add(index + 1)
            }
        }

        fun candidate(index: Int): MerchantMatch? {
            if (index in excluded) return null
            val line = lines.getOrNull(index) ?: return null
            if (merchantLabel.matches(line) || joinedNameLabel.matches(line)) return null
            return merchantName(line)?.let { MerchantMatch(it, index) }
        }

        val resultPage = statusIdx in 0 until amountLineIdx
        val nearby = if (resultPage) {
            (statusIdx + 1 until minOf(lines.size, amountLineIdx + 6))
                .firstNotNullOfOrNull(::candidate)
        } else {
            (amountLineIdx - 1 downTo maxOf(0, amountLineIdx - 2))
                .firstNotNullOfOrNull(::candidate)
        }

        // 门店或商户名优先于位置推测。收款法人可能与面向用户的品牌不同。
        val labeled = mutableListOf<MerchantMatch>()
        var payee: MerchantMatch? = null
        for ((index, line) in lines.withIndex()) {
            if (index in excluded) continue
            val match = merchantLabel.matchEntire(line)
            val inline = match?.groupValues?.get(2)?.trim()
                ?: joinedNameLabel.matchEntire(line)?.groupValues?.get(1) ?: continue
            val value = if (inline.isEmpty()) {
                candidate(index + 1)
            } else {
                merchantName(inline)?.let { MerchantMatch(it, index) }
            } ?: continue
            if (line.startsWith("收款方全称") && value.name.endsWith("公司")) {
                payee = value
            } else {
                labeled.add(value)
            }
        }

        val start = if (resultPage) statusIdx + 1 else 0
        // 标题和商品重复出现时保留门店，另列结算主体和商家小程序供用户核对。
        val product = extractLabeledValue(lines, setOf("商品", "商品说明"))
        val title = nearby?.takeIf { product?.replace(spaces, "") == it.name.replace(spaces, "") }
        val primary = title ?: labeled.firstOrNull() ?: nearby ?: payee
            ?: (start until lines.size).firstNotNullOfOrNull(::candidate)
            ?: return MerchantMatch("截图识别账单", -1)
        val alternatives = labeled.map { it.name }.toMutableList()
        if (nearby != null && isNameVariant(primary.name, nearby.name)) alternatives.add(nearby.name)
        if (title != null) {
            extractLabeledValue(lines, setOf("商家小程序"))?.let { merchantName(it) }?.let(alternatives::add)
        }
        val corroborated = title != null || (labeled + listOfNotNull(nearby)).any {
            it.index != primary.index && it.name == primary.name
        }
        return primary.copy(
            alternatives = alternatives.distinct().filter { it != primary.name },
            corroborated = corroborated
        )
    }

    /** 位置推测只在与标签近似时参与核对，避免将标题或商品描述列为第二家商户。 */
    private fun isNameVariant(first: String, second: String): Boolean {
        if (first.length != second.length) return false
        return first.indices.count { first[it] != second[it] } == 1
    }

    /** 仅接纳同一行的近似读法，过滤相邻金额、支付工具、残缺标签和无关文本。 */
    internal fun checkedName(original: String, line: String): String? {
        val value = merchantLabel.matchEntire(line)?.groupValues?.get(2)
            ?: joinedNameLabel.matchEntire(line)?.groupValues?.get(1) ?: line
        val name = merchantName(value)?.replace(spaces, "") ?: return null
        val first = original.replace(spaces, "")
        if (name == first) return original
        return name.takeIf { isNameVariant(first, it) }
    }

    /** 同一处两种裁剪均支持新读法才变更主结果，冲突时始终保留首轮读法供预览。 */
    private fun reviewMerchant(initial: MerchantMatch, checks: List<String>): MerchantMatch {
        if (initial.index < 0 || checks.isEmpty()) return initial
        val names = checks.take(2).mapNotNull { checkedName(initial.name, it) }
        // 两处不同原文相互印证时，同一处的多次读数不能推翻两处证据。
        val promote = !initial.corroborated && names.size == 2 && names[0] == names[1]
        val primary = if (promote) names[0] else initial.name
        val all = listOf(initial.name) + initial.alternatives + names
        return initial.copy(name = primary, alternatives = all.distinct().filter { it != primary })
    }

    /** 只剥离明确的图标和同行金额。O、v、0 等字符可能是店名的一部分。 */
    private fun merchantName(line: String): String? {
        val name = line.replace(trailingLineAmountRegex, "").cleanTrailingChevron()
            .trimStart('✓', '√', '✔', '○', '◎', '●', '•').trim()
        if (name.length !in 2..28 || name in noiseTitles || normalizeStatusLine(name) in statusAnchors) return null
        val compact = name.replace(spaces, "")
        if (methodLabel.matches(compact) || paymentValue.matches(compact) || merchantLabel.matches(name)) return null
        if (dateOrNumber.matches(name) || dateTimeRegex.containsMatchIn(name)) return null
        if (prioritizedAmountRegex.containsMatchIn(name) || standaloneAmountRegex.matches(name)) return null
        if (name.contains("单号") || name.contains("当前状态") || name.contains("账单详情")) return null
        if (name.startsWith("已解锁") || name.startsWith("使用记账本") || name.startsWith("收款方备注")) return null
        return name
    }

    private fun isStatusBarNoise(line: String): Boolean {
        val trimmed = line.trim()
        if (Regex("""^\d{1,2}:\d{2}$""").matches(trimmed)) return true // 顶部状态栏时间 18:37
        if (Regex("""^\d+(?:\.\d+)?\s*(?:KB/S|MB/S|B/S)$""", RegexOption.IGNORE_CASE).matches(trimmed)) return true
        if (Regex("""^(?:5GA?|4G|HD|VoLTE|VPN|\d{1,3}%?)$""", RegexOption.IGNORE_CASE).matches(trimmed)) return true
        if (trimmed == "<" || trimmed == ">" || trimmed == "·" || trimmed == "•") return true
        return false
    }

    private fun String.cleanTrailingChevron(): String =
        trim()
            .removePrefix("<")
            .removeSuffix(">")
            .removeSuffix("›")
            .trim()
}
