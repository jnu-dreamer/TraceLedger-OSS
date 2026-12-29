package com.traceledger.app.domain.parser

import com.traceledger.app.domain.rules.LocalCategoryHints
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.common.RateLookup
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import kotlin.math.abs

/**
 * 单条可配置支付解析策略（策略模式 + 责任链模式）。
 */
data class PaymentRule(
    val ruleId: String,
    val acceptedPackages: Set<String>, // 空集合表示通配任意包名（用于通用兜底规则）
    val type: TransactionType,
    val regex: Regex,
    val amountGroup: Int,
    val merchantGroup: Int? = null,
    val cardLast4Group: Int? = null,
    val defaultMerchant: String = "日常消费",
    val priority: Int = 100,
    val allowZeroAmount: Boolean = false
)

/**
 * 多渠道规则解析引擎（覆盖微信支付、支付宝、云闪付、银行动账短信/App、京东/美团等）。
 *
 * 设计亮点：
 * 1. 先过 AntiNoiseFilter 剔除验证码、营销与信贷/权益广告推送；
 * 2. 第 1 层按优先级匹配渠道专属精准规则，第 2 层无语序槽位语义兜底支持纯外币折算与 POS 括号商户提取；
 * 3. 金额一律通过 MoneyFormatter 定点转分；
 * 4. 保留本地原短信/原文证据用于本机核对（严禁未脱敏外发）。
 */
class RuleBasedPaymentParser(
    private val rules: List<PaymentRule> = defaultRules(),
    private val rates: RateLookup = RateLookup.EMPTY
) {

    private val sortedRules: List<PaymentRule> = rules.sortedByDescending { it.priority }

    fun parse(event: RawCaptureEvent): ParseResult {
        // 先去掉领券门槛和满减金额，避免删除红包文案后留下“消费100元”。
        val body = if (event.channel == CaptureChannel.NOTIFICATION && event.sourcePackage in ALIPAY_PKGS) {
            REWARD_CLAUSE.replace(SPEND_OFFER.replace(event.content, " "), " ")
        } else event.content
        val payment = if (body == event.content) event else event.copy(content = body)
        if (body != event.content) {
            val remaining = PROMOTION_PRICE.replace(payment.combinedText, " ")
            if (!EXPLICIT_MONEY_REGEX.containsMatchIn(NOISE_AMOUNT_CONTEXT_REGEX.replace(remaining, " "))) {
                return ParseResult.FilteredNoise("仅有推广金额")
            }
        }
        AntiNoiseFilter.filterReason(payment)?.let { reason ->
            return ParseResult.FilteredNoise(reason)
        }

        // 微信普通好友/群聊消息严格隔离：只有来自微信支付或含明确支付/零钱标识的通知才允许进入解析（第1/2层共用）
        if (event.sourcePackage in WECHAT_PKGS && !isOfficialWeChatPayNotice(event)) {
            return ParseResult.Unmatched
        }

        val transactionText = if (event.channel == CaptureChannel.NOTIFICATION &&
            INCOMPLETE_PAYMENT.containsMatchIn(payment.combinedText)
        ) {
            // “支付失败，已退回80元”仅解析独立的已完成分句，不能借用失败订单的金额。
            CLAUSE_SEPARATOR.splitToSequence(payment.combinedText).firstOrNull {
                !INCOMPLETE_PAYMENT.containsMatchIn(it) && COMPLETED_ACTION.containsMatchIn(it) &&
                    EXPLICIT_MONEY_REGEX.containsMatchIn(it)
            } ?: return ParseResult.FilteredNoise("未完成的交易")
        } else payment.combinedText
        val rawSingleLine = transactionText.replace('\n', ' ').trim()
        val text = rawSingleLine.replace(Regex("\\s+"), " ")
        val rawEvidence = buildRawEvidence(event)

        // 通用快捷规则允许省略“元”。外币必须先识别币种，不能把数字前缀当人民币。
        val foreign = containsForeignAmount(text)
        for (rule in sortedRules) {
            if (foreign) break
            if (rule.acceptedPackages.isNotEmpty() && event.sourcePackage !in rule.acceptedPackages) {
                continue
            }
            val match = rule.regex.find(text) ?: continue
            val rawAmount = actualPayment(text, rule.type)?.yuanNumber()
                ?: match.groups[rule.amountGroup]?.value ?: continue
            val amountCents = MoneyFormatter.parseYuanToCents(rawAmount) ?: continue
            if (amountCents < 0L || (amountCents == 0L && !rule.allowZeroAmount)) continue

            val rawMerchant = rule.merchantGroup
                ?.let { idx -> match.groups[idx]?.value?.trim() }
                ?.takeIf { it.isNotEmpty() }
                ?: extractBracketMerchant(rawSingleLine)
                ?: rule.defaultMerchant
            val cleanedMerchant = cleanMerchantName(rawMerchant)

            val cardLast4 = rule.cardLast4Group?.let { idx -> match.groups[idx]?.value?.trim() }
            val suggestedCat = LocalCategoryHints.suggest(cleanedMerchant, rule.type)
            val bankHint = SMS_SIGNATURE_REGEX.find(text)?.groupValues?.get(1)?.trim()

            val snippet = buildSanitizedSnippet(
                channel = event.channel,
                ruleId = rule.ruleId,
                merchant = cleanedMerchant,
                amountCents = amountCents,
                cardLast4 = cardLast4
            )

            return ParseResult.Matched(
                ParsedDraft(
                    amountCents = amountCents,
                    type = rule.type,
                    merchant = cleanedMerchant,
                    suggestedCategoryName = suggestedCat,
                    cardLast4 = cardLast4,
                    paymentMethodHint = bankHint,
                    note = if (amountCents == 0L) "免密/卡券 0 元实付" else "",
                    sourceChannel = event.channel,
                    sourcePackage = event.sourcePackage,
                    ruleId = rule.ruleId,
                    occurredAt = event.timestamp,
                    sanitizedSnippet = snippet,
                    rawEvidence = rawEvidence
                )
            )
        }

        // 第 2 层：无语序槽位语义兜底引擎（覆盖未适配银行、改版通知文案、括号商户与纯外币消费）
        trySemanticSlotFallback(payment, text, rawSingleLine, rawEvidence)?.let { return ParseResult.Matched(it) }

        if (foreign) {
            return ParseResult.FilteredNoise("外币交易未能核对，请在设置中更新参考汇率或按人民币实扣补记")
        }
        return ParseResult.Unmatched
    }

    /** 支出优先采用明确标注的实付金额，退款和收款仍按各自动作取值。 */
    private fun actualPayment(text: String, type: TransactionType): MatchResult? {
        if (type != TransactionType.EXPENSE) return null
        val label = ACTUAL_PAYMENT_LABEL.find(text) ?: return null
        return EXPLICIT_MONEY_REGEX.matchAt(text, label.range.last + 1)
    }

    private fun MatchResult.yuanNumber(): String = groupValues[1].ifEmpty { groupValues[2] }

    private fun isOfficialWeChatPayNotice(event: RawCaptureEvent): Boolean =
        event.title == "微信支付" ||
            event.title.contains("支付") ||
            event.title.contains("收款") ||
            event.content.contains("微信支付") ||
            event.content.contains("零钱")

    private fun buildRawEvidence(event: RawCaptureEvent): String {
        val title = event.title.trim()
        val content = event.content.trim()
        return if (event.channel == CaptureChannel.SMS || event.sourcePackage in SMS_AND_BANK_PKGS) {
            when {
                title.isNotEmpty() && title != "我" && content.isNotEmpty() -> "发件人：$title\n$content"
                content.isNotEmpty() -> content
                else -> title
            }
        } else {
            listOf(title, content).filter { it.isNotEmpty() }.joinToString("\n")
        }.take(600)
    }

    /**
     * 第 2 层无语序槽位语义兜底：
     * 1. 仅面向金融白名单 App 及系统短信通道，严格排除微信好友普通聊天与营销推广短语；
     * 2. 银行短信强制校验动账结构门槛（卡尾号/余额特征/强已发生动账动词）；
     * 3. 独立抽取方向动词、主金额（人民币优先，纯外币按参考汇率定点折算）、卡尾号与括号商户。
     */
    private fun trySemanticSlotFallback(
        event: RawCaptureEvent,
        text: String,
        rawSingleLine: String,
        rawEvidence: String
    ): ParsedDraft? {
        val isWhitelisted = event.sourcePackage in FINANCIAL_FALLBACK_PKGS ||
            event.channel == CaptureChannel.SMS
        if (!isWhitelisted) return null

        // 严格防误记：微信仅允许官方支付/零钱通知进入语义兜底，绝不误抓好友聊天文本
        if (event.sourcePackage in WECHAT_PKGS && !isOfficialWeChatPayNotice(event)) {
            return null
        }

        // 排除非动账状态提醒（如骑行中/行程结束通知）
        if (NON_TRANSACTION_MARKERS.any { text.contains(it) }) return null

        val isSmsChannel = event.channel == CaptureChannel.SMS || event.sourcePackage in SMS_AND_BANK_PKGS
        if (isSmsChannel) {
            val hasCardMarker = CARD_LAST4_FLEX_REGEX.containsMatchIn(text) ||
                SMS_CARD_KEYWORD_REGEX.containsMatchIn(text)
            val hasBalanceMarker = SMS_BALANCE_CONTEXT_REGEX.containsMatchIn(text)
            val hasStrongConfirmed = SMS_CONFIRMED_ACTION_REGEX.containsMatchIn(text)
            if (!hasCardMarker && !hasBalanceMarker && !hasStrongConfirmed) {
                return null
            }
        }

        // 槽位 A：方向动词检测（优先级：退款 > 收入 > 支出，排除宣传语前缀与虚拟金到账）
        val refundMatch = REFUND_VERB_REGEX.find(text)
        val incomeMatch = if (refundMatch == null) {
            INCOME_VERB_REGEX.findAll(text).firstOrNull { mr ->
                !isPromotionalVerbContext(text, mr.range.first, mr.value)
            }
        } else null
        val expenseMatch = if (refundMatch == null && incomeMatch == null) {
            EXPENSE_VERB_REGEX.findAll(text).firstOrNull { mr ->
                !isPromotionalVerbContext(text, mr.range.first, mr.value)
            }
        } else null

        val (type, verbIndex) = when {
            refundMatch != null -> TransactionType.REFUND to refundMatch.range.first
            incomeMatch != null -> TransactionType.INCOME to incomeMatch.range.first
            expenseMatch != null -> TransactionType.EXPENSE to expenseMatch.range.first
            else -> return null
        }

        // 槽位 B：主金额提取（屏蔽余额/额度/满减数字；双币优先取人民币，纯外币使用参考汇率折算）
        val maskedForAmount = NOISE_AMOUNT_CONTEXT_REGEX.replace(text) { mr ->
            " ".repeat(mr.value.length)
        }
        val allowZero = ZERO_ALLOW_HINTS.any { text.contains(it) }
        val actual = actualPayment(maskedForAmount, type)
        val foreignAmounts = FOREIGN_AMOUNT_REGEX.findAll(maskedForAmount).toList()
        fun isYuan(match: MatchResult): Boolean = foreignAmounts.none {
            it.range.first <= match.range.last && match.range.first <= it.range.last
        }
        val amounts = if (actual != null && isYuan(actual)) sequenceOf(actual)
            else EXPLICIT_MONEY_REGEX.findAll(maskedForAmount).filter(::isYuan)
        val rmbCandidates = amounts.mapNotNull { mr ->
            val rawNum = mr.yuanNumber().removePrefix("-")
            val cents = MoneyFormatter.parseYuanToCents(rawNum)?.let { abs(it) } ?: return@mapNotNull null
            if (cents !in 0L..50_000_000L) return@mapNotNull null
            if (cents == 0L && !allowZero) return@mapNotNull null
            cents to minOf(abs(mr.range.first - verbIndex), abs(mr.range.last - verbIndex))
        }.toList()

        val foreign = foreignAmounts.minByOrNull {
            minOf(abs(it.range.first - verbIndex), abs(it.range.last - verbIndex))
        }
        val amountCents: Long
        val foreignNote: String
        if (rmbCandidates.isNotEmpty()) {
            // 双币短信按银行列出的人民币金额记账，保留原币信息，不要求网络或报价缓存。
            amountCents = rmbCandidates.minBy { it.second }.first
            foreignNote = foreign?.let { "外币原额 ${it.value} · 按通知人民币金额" }.orEmpty()
        } else if (foreign != null) {
            val raw = foreign.groupValues[1].ifBlank { foreign.groupValues[4] }
            val currency = foreign.groupValues[2].ifBlank { foreign.groupValues[3] }
            val quote = rates.quote(currency, event.timestamp) ?: return null
            amountCents = quote.convert(raw)?.takeIf { it in 1L..50_000_000L } ?: return null
            foreignNote = quote.note(foreign.value)
        } else {
            return null
        }

        // 槽位 C：银行卡尾号、商户名与银行签名提示
        val cardLast4 = CARD_LAST4_FLEX_REGEX.find(text)?.groupValues?.get(1)
        val rawMerchant = extractFallbackMerchant(event, text, rawSingleLine, type)
        val cleanedMerchant = cleanMerchantName(rawMerchant)
        val suggestedCat = LocalCategoryHints.suggest(cleanedMerchant, type)
        val bankHint = SMS_SIGNATURE_REGEX.find(text)?.groupValues?.get(1)?.trim()

        val snippet = buildSanitizedSnippet(
            channel = event.channel,
            ruleId = "semantic_slot_fallback_v1",
            merchant = cleanedMerchant,
            amountCents = amountCents,
            cardLast4 = cardLast4
        )
        val note = when {
            amountCents == 0L -> "免密/卡券 0 元实付"
            foreignNote.isNotEmpty() -> foreignNote
            else -> ""
        }

        return ParsedDraft(
            amountCents = amountCents,
            type = type,
            merchant = cleanedMerchant,
            suggestedCategoryName = suggestedCat,
            cardLast4 = cardLast4,
            paymentMethodHint = bankHint,
            note = note,
            sourceChannel = event.channel,
            sourcePackage = event.sourcePackage,
            ruleId = "semantic_slot_fallback_v1",
            occurredAt = event.timestamp,
            sanitizedSnippet = snippet,
            rawEvidence = rawEvidence
        )
    }

    private fun isPromotionalVerbContext(text: String, verbStartIdx: Int, verbValue: String): Boolean {
        val prefixWindow = text.substring((verbStartIdx - 12).coerceAtLeast(0), verbStartIdx)
        if (PROMO_VERB_PREFIX_REGEX.containsMatchIn(prefixWindow)) {
            return true
        }
        if (verbValue == "到账" && FAKE_ARRIVAL_PREFIX_REGEX.containsMatchIn(prefixWindow)) {
            return true
        }
        return false
    }

    private fun extractBracketMerchant(text: String): String? {
        val rawInner = BRACKET_MERCHANT_REGEX.find(text)?.groupValues?.get(1)?.trim() ?: return null
        val withoutVerb = rawInner.replace(
            Regex("""^(?:网上消费|快捷支付|刷卡消费|银联消费|消费|支出|POS|银联)\s*[:：\-]?\s*"""),
            ""
        ).trim()
        if (withoutVerb.length < 2) return null
        // 典型 POS 商户如 "GOOGLE*CHATGPT           MOUNTAIN VI"：优先按连续 2+ 空格切掉尾部城市代码
        val primarySegment = if (Regex("""\s{2,}""").containsMatchIn(withoutVerb)) {
            withoutVerb.split(Regex("""\s{2,}""")).firstOrNull()?.trim().orEmpty()
        } else {
            withoutVerb
        }
        val chosen = if (primarySegment.length >= 2) primarySegment else withoutVerb.replace(Regex("""\s+"""), " ")
        if (NON_MERCHANT_KEYWORDS.any { chosen.contains(it) }) return null
        return chosen.take(28)
    }

    private fun extractFallbackMerchant(
        event: RawCaptureEvent,
        text: String,
        rawSingleLine: String,
        type: TransactionType
    ): String {
        extractBracketMerchant(rawSingleLine)?.let { return it }

        MERCHANT_PREP_REGEX.find(text)?.groupValues?.get(1)?.trim()
            ?.takeIf { candidate ->
                candidate.length in 2..20 &&
                    !Regex("""\d+(?:\.\d{1,2})?(?:元|美元|日元|港币|欧元|人民币)""").containsMatchIn(candidate) &&
                    NON_MERCHANT_KEYWORDS.none { candidate.contains(it) }
            }
            ?.let { return it }

        SMS_SIGNATURE_REGEX.find(text)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.length in 2..14 }
            ?.let { return it }

        return when {
            event.sourcePackage in WECHAT_PKGS -> when (type) {
                TransactionType.REFUND -> "微信退款"
                TransactionType.INCOME -> "微信收款"
                else -> "微信消费"
            }
            event.sourcePackage in ALIPAY_PKGS -> when (type) {
                TransactionType.REFUND -> "支付宝退款"
                TransactionType.INCOME -> "支付宝收款"
                else -> "支付宝消费"
            }
            event.sourcePackage in UNIONPAY_PKGS -> "云闪付消费"
            event.channel == CaptureChannel.SMS || event.sourcePackage in SMS_AND_BANK_PKGS -> when (type) {
                TransactionType.REFUND -> "银行卡退款"
                TransactionType.INCOME -> "银行卡入账"
                else -> "银行卡消费"
            }
            else -> "自动捕获支出"
        }
    }

    private fun cleanMerchantName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed in com.traceledger.app.domain.rules.MerchantRuleMatcher.placeholders) return trimmed
        return trimmed
            .removePrefix("向")
            .removePrefix("在")
            .removeSuffix("付款")
            .removeSuffix("消费")
            .removeSuffix("支付")
            .take(28)
            .ifBlank { "日常消费" }
    }

    private fun buildSanitizedSnippet(
        channel: CaptureChannel,
        ruleId: String,
        merchant: String,
        amountCents: Long,
        cardLast4: String?
    ): String {
        val channelLabel = when (channel) {
            CaptureChannel.NOTIFICATION -> "通知监听"
            CaptureChannel.SMS -> "银行短信"
            CaptureChannel.ACCESSIBILITY -> "页面识别"
            CaptureChannel.OCR -> "离线OCR"
            CaptureChannel.CSV_IMPORT -> "账单导入"
            CaptureChannel.MANUAL -> "手动录入"
        }
        val amountStr = MoneyFormatter.formatUnsigned(amountCents)
        val cardPart = cardLast4?.let { " · 尾号 $it" } ?: ""
        return "$channelLabel [$ruleId] · 商户「$merchant」· 金额 $amountStr$cardPart"
    }

    companion object {
        val WECHAT_PKGS = setOf("com.tencent.mm")
        val ALIPAY_PKGS = setOf("com.eg.android.AlipayGphone")
        val UNIONPAY_PKGS = setOf("com.unionpay")
        val SMS_AND_BANK_PKGS = setOf(
            "sms",
            "com.android.mms",
            "com.oplus.mms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "cmb.pb",
            "com.icbc",
            "com.chinamworld.main",
            "com.android.bankabc",
            "com.chinamworld.bocmbci"
        )

        val FINANCIAL_FALLBACK_PKGS = WECHAT_PKGS + ALIPAY_PKGS + UNIONPAY_PKGS + SMS_AND_BANK_PKGS + setOf(
            "com.yitong.mbank.psbc",
            "com.bankcomm.Bankcomm",
            "cn.com.spdb.mobilebank.per",
            "com.cebbank.mobile.cemb",
            "com.cmbc.newmbank",
            "com.cib.cibmb",
            "com.ecitic.bank.mobile",
            "com.pingan.paces.ccms",
            "com.cgbchina.xpt",
            "com.hxb.mobile.client",
            "com.sankuai.meituan",
            "com.jingdong.app.mall",
            "com.jd.jrapp",
            "com.xunmeng.pinduoduo"
        )

        private val NON_TRANSACTION_MARKERS = listOf(
            "行程结束", "骑行中", "订单总金额", "预计费用", "起步价"
        )
        private val ZERO_ALLOW_HINTS = listOf("免密", "自动扣款", "代扣")

        private val NON_MERCHANT_KEYWORDS = listOf(
            "人民币", "余额", "我行", "本行", "办理", "申请", "额度", "储备金", "备用金", "分期", "借款"
        )

        private val SMS_CARD_KEYWORD_REGEX = Regex("""(?:尾号|借记卡|储蓄卡|信用卡|银行卡|账户|账号)\s*\*?\d*""")
        private val SMS_BALANCE_CONTEXT_REGEX = Regex("""(?:当前余额|可用余额|账户余额|余额)\s*(?:为|是|:|：)?\s*(?:人民币|RMB|CNY|¥|￥)?\s*\d+""")
        private val SMS_CONFIRMED_ACTION_REGEX = Regex("""(?:刷卡消费|快捷支付|网上支付|POS支出|代发工资|已扣款|交易成功|支出人民币)""")
        private val PROMO_VERB_PREFIX_REGEX = Regex("""(?:可|可以|能|最高可?|用于|即可|享|申请|办理)\s*(?:进行|用于|日常)?$""")
        private val FAKE_ARRIVAL_PREFIX_REGEX = Regex("""(?:权益|红包|福利|券|额度|积分|体验金|抵扣金|礼金)\s*(?:已|现已)?$""")

        private val REFUND_VERB_REGEX = Regex(
            """退款成功|已退款|商家已退款|退款到账|已退回|退款|退回|退货|冲正|撤销消费"""
        )
        private val INCOME_VERB_REGEX = Regex(
            """二维码收款|收款到账|已收款|收到转账|向你付款|代发工资|代发|工资|津贴|入账|收入|转入|到账"""
        )
        private val EXPENSE_VERB_REGEX = Regex(
            """免密扣款|自动扣款|自动续费|代扣|快捷支付|网上支付|刷卡消费|POS支出|消费成功|支付成功|付款成功|扣款成功|扣费成功|已扣费|已扣款|已扣除|已支付|已付款|扣费|扣款|已冻结|冻结|预授权|支出|消费|实付|付款|支付|转出|还款成功"""
        )
        private val INCOMPLETE_PAYMENT = Regex(
            """(?:待|未(?:成功|完成|实际|发生)?|请(?:尽快|及时)?)\s*(?:支付|付款|扣款|扣费|代扣)|""" +
                """(?:支出|交易|订单|支付|付款|扣款|扣费|退款|收款)\s*(?:[¥￥]?\d[\d,.]*元?\s*)?""" +
                """(?:失败|未成功|未完成|处理中|已?取消|已?关闭)"""
        )
        private val CLAUSE_SEPARATOR = Regex("""[，。；;！!\n]|,(?!\d{3})""")
        private val COMPLETED_ACTION = Regex(
            """(?:支付|付款|扣款|扣费|退款|收款)成功|已(?:支付|付款|扣款|扣费|退款|(?:原路)?退回|收款)|退款到账|收款到账"""
        )
        private val ACTUAL_PAYMENT_LABEL = Regex("""(?:实付|实际支付|实际付款)(?:金额)?\s*(?:为|是|:|：)?\s*""")
        private val SPEND_OFFER = Regex(
            """(?<!已)(?<!实际)(?:消费|支付|付款)\s*满?\s*[¥￥]?\d+(?:\.\d{1,2})?\s*元\s*""" +
                """(?:(?=即?可领)|立?减\s*[¥￥]?\d+(?:\.\d{1,2})?\s*元)"""
        )
        private val REWARD_CLAUSE = Regex(
            """(?:^|[，,。；;！!\s]|(?<=元))\s*(?:立即|点击|即可|可|再|去|快来|前往)?领(?:取)?(?:最高)?\s*(?:¥|￥)?\d+(?:\.\d{1,2})?\s*元[^，,。；;！!\n]{0,15}?(?:红包|优惠券|代金券|抵扣券)"""
        )
        private val NOISE_AMOUNT_CONTEXT_REGEX = Regex(
            """(?:当前余额|可用余额|账户余额|余额|可用额度|剩余额度|信用额度|最高|满\d+减|积分|奖励金)\s*(?:为|是|:|：)?\s*(?:人民币|RMB|CNY|¥|￥)?\s*\d+(?:,\d{3})*(?:\.\d{1,2})?\s*(?:人民币|RMB|CNY|元)?"""
        )
        private val EXPLICIT_MONEY_REGEX = Regex(
            """(?:(?:人民币|RMB|CNY|¥|￥)\s*(-?\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?|(-?\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*(?:人民币|RMB|CNY|元))"""
        )
        private val PROMOTION_PRICE = Regex("""(?:原价|满)\s*[:：]?\s*${EXPLICIT_MONEY_REGEX.pattern}""")
        private const val FX_UNIT = "(?:新加坡元|新台币|日元|美元|美金|港币|港元|欧元|英镑|韩元|澳元|加元|新币|USD|JPY|HKD|EUR|GBP|KRW|TWD|AUD|CAD|SGD)"
        private const val FX_VALUE = """[0-9]+(?:,[0-9]{3})*(?:\.[0-9]{1,2})?"""
        private val FOREIGN_AMOUNT_REGEX = Regex(
            """(?<![0-9.])($FX_VALUE)\s*($FX_UNIT)(?![a-z])|(?<![a-z])($FX_UNIT)\s*($FX_VALUE)(?![0-9]|\.[0-9])""",
            RegexOption.IGNORE_CASE
        )

        /** 只匹配有明确单位和数值的外币，供通知捕获提前准备离线行情。 */
        fun containsForeignAmount(text: String): Boolean = FOREIGN_AMOUNT_REGEX.containsMatchIn(text)

        private val CARD_LAST4_FLEX_REGEX = Regex(
            """(?:尾号|后四位|后4位|账号\*+|卡号\*+|借记卡|储蓄卡|信用卡|银行卡)\s*\*?(\d{4})"""
        )
        private val BRACKET_MERCHANT_REGEX = Regex(
            """(?:POS支出|网上支付|快捷支付|刷卡消费|消费|支出|付款|支付)\s*[（(]([^（）()\n]{2,48})[）)]"""
        )
        private val MERCHANT_PREP_REGEX = Regex("""(?:商户|对方|向|在)\s*[:：]?\s*([^\s，,。：:【】]{2,20})""")
        private val SMS_SIGNATURE_REGEX = Regex("""【([^】]{2,14})】""")

        fun defaultRules(): List<PaymentRule> = listOf(
            // 1. 微信支付：退款优先于支出（防止把退款匹配成支出）
            PaymentRule(
                ruleId = "wechat_refund_v1",
                acceptedPackages = WECHAT_PKGS,
                type = TransactionType.REFUND,
                regex = Regex("""(?:退款|退回|商家已退款|零钱已退回).*?(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "微信退款",
                priority = 225
            ),
            // 2. 微信支付：商户付款凭证（例如：微信支付 已向霸王茶姬高新店付款18.50元）
            PaymentRule(
                ruleId = "wechat_merchant_pay_v1",
                acceptedPackages = WECHAT_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:向|在)\s*([^\s，,。：:]{2,24}?)\s*(?:付款|支付|消费)\s*(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 2,
                merchantGroup = 1,
                defaultMerchant = "微信消费",
                priority = 210,
                allowZeroAmount = true
            ),
            // 3. 微信支付：通用付款/扣费/收款（覆盖真机「[38条]微信支付: 已扣费¥2.00」）
            PaymentRule(
                ruleId = "wechat_generic_expense_v1",
                acceptedPackages = WECHAT_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:支付成功|付款成功|扣款成功|扣费成功|已扣费|已扣款|已支付|已付款|免密扣款|自动扣款|扣费|扣款|支出|消费)\s*[:：]?\s*(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "微信消费",
                priority = 195,
                allowZeroAmount = true
            ),
            PaymentRule(
                ruleId = "wechat_income_v1",
                acceptedPackages = WECHAT_PKGS,
                type = TransactionType.INCOME,
                regex = Regex("""(?:二维码收款到账|微信支付收款|收款到账|收款|到账|收到转账)\s*[:：]?\s*(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "微信收款",
                priority = 192
            ),

            // 4. 支付宝：退款（带商户 & 通用）
            PaymentRule(
                ruleId = "alipay_merchant_refund_v2",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.REFUND,
                regex = Regex("""你在\s*([^\s，,。：:]{1,24}?)\s*有一笔\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元(?:的)?[^\n，,。]{0,16}?(?:退款|退回)"""),
                amountGroup = 2,
                merchantGroup = 1,
                defaultMerchant = "支付宝退款",
                priority = 225
            ),
            PaymentRule(
                ruleId = "alipay_one_refund_v2",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.REFUND,
                regex = Regex("""有一笔\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元(?:的)?[^\n，,。]{0,12}?(?:退款|退回)"""),
                amountGroup = 1,
                defaultMerchant = "支付宝退款",
                priority = 222
            ),
            PaymentRule(
                ruleId = "alipay_refund_v1",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.REFUND,
                regex = Regex("""(?:退款成功|已退回|退款|退回).*?(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "支付宝退款",
                priority = 220
            ),
            // 5. 支付宝：「你在X有一笔Y元的免密/自动扣款支付/消费」（支持 0.00 元）
            PaymentRule(
                ruleId = "alipay_you_in_merchant_v2",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""你在\s*([^\s，,。：:]{1,24}?)\s*有一笔\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元(?:的)?[^\n，,。]{0,18}?(?:支付|付款|消费|扣款|扣费|交易)"""),
                amountGroup = 2,
                merchantGroup = 1,
                defaultMerchant = "支付宝消费",
                priority = 218,
                allowZeroAmount = true
            ),
            // 6. 支付宝：带商户名付款（例如：你已向校内一食堂付款16.00元 / 在美团消费25.50元）
            PaymentRule(
                ruleId = "alipay_merchant_pay_v1",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:向|在)\s*([^\s，,。：:]{2,24}?)\s*(?:付款|支付|消费|成功付款)\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 2,
                merchantGroup = 1,
                defaultMerchant = "支付宝消费",
                priority = 210,
                allowZeroAmount = true
            ),
            PaymentRule(
                ruleId = "alipay_one_tx_generic_v2",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""有一笔\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元(?:的)?[^\n，,。]{0,18}?(?:支付|付款|消费|扣款|扣费|支出)"""),
                amountGroup = 1,
                defaultMerchant = "支付宝消费",
                priority = 206,
                allowZeroAmount = true
            ),
            PaymentRule(
                ruleId = "alipay_income_one_v2",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.INCOME,
                regex = Regex("""有一笔\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元(?:的)?[^\n，,。]{0,12}?(?:收款|转入|到账)"""),
                amountGroup = 1,
                defaultMerchant = "支付宝收款",
                priority = 194
            ),
            PaymentRule(
                ruleId = "alipay_income_v1",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.INCOME,
                regex = Regex("""(?:向你付款|收款到账|收款|转入|到账)\s*[:：]?\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "支付宝收款",
                priority = 192
            ),
            PaymentRule(
                ruleId = "alipay_generic_expense_v1",
                acceptedPackages = ALIPAY_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:成功付款|支付成功|付款成功|已扣费|已扣款|已支付|已付款|扣费|扣款|付款|消费了|支出|消费)\s*[:：]?\s*(?:人民币|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "支付宝消费",
                priority = 190
            ),

            // 6. 云闪付
            PaymentRule(
                ruleId = "unionpay_expense_v1",
                acceptedPackages = UNIONPAY_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:尾号(\d{4}).*?)?(?:消费|付款|支付|支出)\s*(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 2,
                cardLast4Group = 1,
                defaultMerchant = "云闪付消费",
                priority = 200
            ),

            // 7. 银行动账短信 / 银行 App 通知（尾号 + 退款 / 收入 / 支出）
            PaymentRule(
                ruleId = "bank_sms_refund_v1",
                acceptedPackages = SMS_AND_BANK_PKGS,
                type = TransactionType.REFUND,
                regex = Regex("""尾号\s*(\d{4}).*?(?:退款|退货|冲正).*?(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元"""),
                amountGroup = 2,
                cardLast4Group = 1,
                defaultMerchant = "银行卡退款",
                priority = 215
            ),
            PaymentRule(
                ruleId = "bank_sms_income_v1",
                acceptedPackages = SMS_AND_BANK_PKGS,
                type = TransactionType.INCOME,
                regex = Regex("""尾号\s*(\d{4}).*?(?:收入|入账|转入|代发|工资|津贴).*?(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元"""),
                amountGroup = 2,
                cardLast4Group = 1,
                defaultMerchant = "银行卡入账",
                priority = 205
            ),
            PaymentRule(
                ruleId = "bank_sms_expense_v1",
                acceptedPackages = SMS_AND_BANK_PKGS,
                type = TransactionType.EXPENSE,
                regex = Regex("""尾号\s*(\d{4}).*?(?:消费|支出|扣款|快捷支付|网上支付|转出|付款).*?(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元"""),
                amountGroup = 2,
                cardLast4Group = 1,
                defaultMerchant = "银行卡消费",
                priority = 200
            ),

            // 8. 通用兜底规则（支持美团、京东、抖音、其他银行 App 通知）
            PaymentRule(
                ruleId = "generic_expense_symbol_fallback_v2",
                acceptedPackages = emptySet(),
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:支付成功|付款成功|消费成功|实付|已扣费|扣费|已付款|已支付|扣款)\s*[:：]?\s*(?:人民币|RMB|¥|￥)\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元?"""),
                amountGroup = 1,
                defaultMerchant = "自动捕获支出",
                priority = 52
            ),
            PaymentRule(
                ruleId = "generic_expense_fallback_v1",
                acceptedPackages = emptySet(),
                type = TransactionType.EXPENSE,
                regex = Regex("""(?:支付成功|付款成功|消费成功|实付|已扣费|扣费|已付款|已支付|扣款)\s*[:：]?\s*(?:人民币|RMB|¥|￥)?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)\s*元"""),
                amountGroup = 1,
                defaultMerchant = "自动捕获支出",
                priority = 50
            )
        )
    }
}
