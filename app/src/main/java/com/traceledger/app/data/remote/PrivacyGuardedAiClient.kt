package com.traceledger.app.data.remote

import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.common.RateLookup
import com.traceledger.app.data.local.AiConfigStore
import com.traceledger.app.data.local.CloudStore
import com.traceledger.app.domain.privacy.PrivacyMode
import com.traceledger.app.data.local.AiPrivacyConfig
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.privacy.FinanceAggregateContext
import com.traceledger.app.domain.privacy.ModelGuard
import com.traceledger.app.domain.privacy.PaymentEvidence
import com.traceledger.app.domain.privacy.PrivacyAuditRecord
import com.traceledger.app.domain.privacy.PrivacySanitizer
import com.traceledger.app.domain.privacy.SanitizedPacket
import com.traceledger.app.domain.repository.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class AiStepTrace(
    val title: String,
    val detail: String,
    val elapsedMs: Long
)

data class AiAnalysisOutcome(
    val answer: String,
    val usedRemoteLlm: Boolean,
    val providerLabel: String,
    val packet: SanitizedPacket,
    val steps: List<AiStepTrace>
)

/**
 * 代理模式（Proxy Pattern）：受本地 PrivacySanitizer 强制保护的 AI 财务客户端。
 *
 * 架构红线：
 * 1. 所有外发请求必须先经过本地 SQL 聚合（防数学幻觉）+ PrivacySanitizer 本地脱敏；
 * 2. 每次请求均强制写入 Room privacy_audit_logs 表，保证 100% 可追溯审计；
 * 3. 未配置 API Key 或断网时，平滑降级为确定性本地 SQL 洞察，绝不阻塞用户体验。
 */
class PrivacyGuardedAiClient internal constructor(
    private val currentConfig: () -> AiPrivacyConfig,
    private val repository: LedgerRepository,
    private val sanitizer: PrivacySanitizer = PrivacySanitizer(),
    private val cloudAdvisor: () -> ((String) -> String)? = { null },
    private val rates: RateLookup = RateLookup.EMPTY,
    private val openConnection: (URL) -> HttpURLConnection
) {
    constructor(configStore: AiConfigStore, repository: LedgerRepository, cloudStore: CloudStore, rates: RateLookup = RateLookup.EMPTY) :
        this({ configStore.config.value }, repository, cloudAdvisor = cloudStore::advisor, rates = rates,
            openConnection = { it.openConnection() as HttpURLConnection })

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun askFinanceQuestion(
        question: String,
        aggregateContext: FinanceAggregateContext
    ): AiAnalysisOutcome = withContext(Dispatchers.IO) {
        val gateway = runCatching { cloudAdvisor() }.getOrElse {
            { _: String -> error("无法读取私有问答设置") }
        }
        val cfg = currentConfig().let { if (gateway == null) it else it.copy(privacyMode = PrivacyMode.L1_AGGREGATE_ONLY) }
        val provider = if (gateway != null) "TraceLedger 私有问答" else cfg.modelName
        val steps = mutableListOf<AiStepTrace>()

        // Step 1: 本地 Room SQL 聚合统计（零数学幻觉基石）
        val t0 = System.currentTimeMillis()
        val topCatSummary = aggregateContext.categoryTotals
            .take(3)
            .joinToString("、") { (n, c) -> "$n ¥${MoneyFormatter.formatUnsigned(c)}" }
            .ifEmpty { "暂无支出分类" }
        val t1 = System.currentTimeMillis()
        steps += AiStepTrace(
            title = "① 本地账本汇总",
            detail = "已完成周期净支出、预算与 ${aggregateContext.categoryTotals.size} 个类目精确统计（$topCatSummary）",
            elapsedMs = (t1 - t0).coerceAtLeast(1L)
        )

        // Step 2: 本地 PrivacySanitizer 脱敏（含可选比例扰动）
        val aggregate = sanitizer.sanitizeAggregate(
            context = aggregateContext,
            enableRatioPerturbation = cfg.ratioPerturbationEnabled
        )
        val content = sanitizer.financeRequest(question, aggregate.sanitizedPayload, cfg.privacyMode)
        val packet = aggregate.copy(
            mode = cfg.privacyMode,
            sanitizedPayload = content,
            auditPairs = aggregate.auditPairs + ("问答范围" to
                if (cfg.privacyMode == com.traceledger.app.domain.privacy.PrivacyMode.L1_AGGREGATE_ONLY)
                    "仅发送预设意图与统计摘要" else "脱敏问句与统计摘要")
        )
        val t2 = System.currentTimeMillis()
        steps += AiStepTrace(
            title = "② 本地隐私过滤",
            detail = "剥离 ${packet.strippedFieldCount} 类 PII（卡号/姓名/单号/单笔明细）${if (cfg.ratioPerturbationEnabled) " + 启用金额比例扰动" else ""}",
            elapsedMs = (t2 - t1).coerceAtLeast(1L)
        )

        // Step 3: 若未配置 Key，降级为本地确定性洞察（仍记录审计）
        if (gateway == null && !cfg.isRemoteConfigured) {
            val localReply = buildDeterministicLocalAnswer(question, aggregateContext)
            val t3 = System.currentTimeMillis()
            steps += AiStepTrace(
                title = "③ 本地离线规则诊断（零网络外发）",
                detail = "未配置云端密钥，已使用本地账本计算结果",
                elapsedMs = (t3 - t2).coerceAtLeast(1L)
            )
            repository.recordPrivacyAudit(
                PrivacyAuditRecord(
                    createdAt = System.currentTimeMillis(),
                    mode = packet.mode,
                    ratioPerturbed = cfg.ratioPerturbationEnabled,
                    provider = "LOCAL_OFFLINE",
                    sanitizedPayload = packet.sanitizedPayload,
                    strippedFieldCount = packet.strippedFieldCount,
                    status = "LOCAL_ONLY"
                )
            )
            return@withContext AiAnalysisOutcome(
                answer = localReply,
                usedRemoteLlm = false,
                providerLabel = "本地离线引擎（零数据出网）",
                packet = packet,
                steps = steps
            )
        }

        // Step 3 (Remote): 调用 OpenAI 兼容接口（仅发送脱敏后的 packet.sanitizedPayload）
        val remoteStart = System.currentTimeMillis()
        val remoteResult = runCatching {
            gateway?.invoke(packet.sanitizedPayload) ?: callOpenAiCompatible(
                baseUrl = cfg.baseUrl,
                apiKey = cfg.apiKey,
                model = cfg.modelName,
                sanitizedPayload = packet.sanitizedPayload
            )
        }
        val remoteEnd = System.currentTimeMillis()

        val finalAnswer: String
        val auditStatus: String
        val usedRemote: Boolean

        if (remoteResult.isSuccess) {
            val rawReply = remoteResult.getOrThrow()
            finalAnswer = sanitizer.restorePerturbedText(rawReply, packet.ratioFactor)
            auditStatus = "REMOTE_OK"
            usedRemote = true
            steps += AiStepTrace(
                title = "③ 脱敏摘要云端推理 ($provider)",
                detail = if (cfg.ratioPerturbationEnabled) "已尝试还原带货币符号的金额" else "已按当前隐私设置发送脱敏内容",
                elapsedMs = (remoteEnd - remoteStart).coerceAtLeast(1L)
            )
        } else {
            val errMsg = "模型服务暂不可用"
            finalAnswer = "${buildDeterministicLocalAnswer(question, aggregateContext)}\n\n本次使用离线分析。"
            auditStatus = "FALLBACK_LOCAL"
            usedRemote = false
            steps += AiStepTrace(
                title = "③ 云端调用降级回本地",
                detail = "$errMsg，已使用本地结果",
                elapsedMs = (remoteEnd - remoteStart).coerceAtLeast(1L)
            )
        }

        repository.recordPrivacyAudit(
            PrivacyAuditRecord(
                createdAt = System.currentTimeMillis(),
                mode = packet.mode,
                ratioPerturbed = cfg.ratioPerturbationEnabled,
                provider = provider.ifBlank { "OpenAI-Compatible" },
                sanitizedPayload = packet.sanitizedPayload,
                strippedFieldCount = packet.strippedFieldCount,
                status = auditStatus
            )
        )

        AiAnalysisOutcome(
            answer = finalAnswer,
            usedRemoteLlm = usedRemote,
            providerLabel = if (usedRemote) "$provider（已脱敏代理）" else "本地降级分析",
            packet = packet,
            steps = steps
        )
    }

    /**
     * 三级混合解析 L3（可选脱敏云端 AI 疑难兜底）：
     * 仅在用户主动开启 aiCaptureFallbackEnabled 且已填 API Key 时触发；
     * 先经 PrivacySanitizer 剥离长单号/手机/身份证/姓名/链接，再强制返回结构化 JSON 与定点校验，
     * 无论结果如何均写入 privacy_audit_logs。
     */
    suspend fun parseUnmatchedCapture(
        event: RawCaptureEvent,
        requireAutoFallbackToggle: Boolean = true
    ): ParsedDraft? = withContext(Dispatchers.IO) {
        val cfg = currentConfig()
        if (!cfg.isRemoteConfigured || !sanitizer.allowCapture(cfg.privacyMode, cfg.aiCaptureFallbackEnabled, requireAutoFallbackToggle)) {
            return@withContext null
        }

        if (!PaymentEvidence.eligible(event)) return@withContext null
        val captured = sanitizer.sanitizeCaptureText(event.combinedText)
        val packet = captured.copy(sanitizedPayload = "待解析脱敏通知/短信：\n${captured.sanitizedPayload}")
        val systemPrompt = "你是记账通知与银行短信分类解析器。你只能基于提供的脱敏文本判断是否为真实已发生的资金变动交易（消费、扣款、收入、退款），并严格只输出一行合法 JSON（禁止 Markdown 或解释文字）：" +
            "{\"is_payment\":true,\"type\":\"EXPENSE\",\"amount\":\"19.99\",\"currency\":\"CNY\",\"merchant\":\"商户\",\"category\":\"日用\"}。" +
            "若是广告、推销、贷款、额度、权益提醒、积分或验证码，必须返回 {\"is_payment\":false}。" +
            "type 只能为 EXPENSE、INCOME、REFUND；category 只能为 餐饮、饮品、交通、学习、居家、日用、收入。"

        val remoteResult = runCatching {
            callOpenAiCompatibleCustom(
                baseUrl = cfg.baseUrl,
                apiKey = cfg.apiKey,
                model = cfg.modelName,
                systemPrompt = systemPrompt,
                userPrompt = packet.sanitizedPayload,
                temperature = 0.0,
                connectTimeoutMs = 6_000,
                readTimeoutMs = 6_000
            )
        }

        val rawReply = remoteResult.getOrNull()
        val parsedObj = rawReply?.let { extractFirstJsonObject(it) }
        fun field(key: String) = (parsedObj?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()
        val isPayment = (parsedObj?.get("is_payment") as? JsonPrimitive)?.booleanOrNull == true
        val txType = when (field("type")?.uppercase()) {
            "EXPENSE" -> TransactionType.EXPENSE
            "INCOME" -> TransactionType.INCOME
            "REFUND" -> TransactionType.REFUND
            else -> null
        }
        val rawAmount = field("amount").orEmpty()
        val rawCurrency = field("currency").orEmpty().trim().ifBlank { "CNY" }
        val isForeign = rawCurrency.uppercase() !in setOf("CNY", "RMB", "人民币", "元", "¥", "￥")
        val quote = if (isForeign) rates.quote(rawCurrency, event.timestamp) else null
        val amountCents = if (!PaymentEvidence.matches(event.combinedText, rawAmount, rawCurrency)) null
            else if (isForeign) quote?.convert(rawAmount)
            else MoneyFormatter.parseYuanToCents(rawAmount)
        val auditStatus = when {
            remoteResult.isFailure -> "L3_CAPTURE_ERROR"
            !isPayment -> "L3_CAPTURE_REJECTED_NOISE"
            txType == null || amountCents == null || amountCents !in 1L..50_000_000L -> "L3_CAPTURE_UNVERIFIED"
            else -> "L3_CAPTURE_MATCHED"
        }

        repository.recordPrivacyAudit(
            PrivacyAuditRecord(
                createdAt = System.currentTimeMillis(),
                mode = packet.mode,
                ratioPerturbed = false,
                provider = "${cfg.modelName.ifBlank { "OpenAI" }} (L3捕获)",
                sanitizedPayload = packet.sanitizedPayload,
                strippedFieldCount = packet.strippedFieldCount,
                status = auditStatus
            )
        )

        if (!isPayment || txType == null || amountCents == null || amountCents !in 1L..50_000_000L) {
            return@withContext null
        }
        val merchant = field("merchant")
            ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            ?.take(28)
            ?: "AI识别交易"
        val cardLast4 = Regex("""(?:尾号|储蓄卡|信用卡|借记卡)\s*[*（(]*\s*(\d{4})(?!\d)""")
            .find(event.combinedText)?.groupValues?.get(1)
        val category = field("category")
            ?.takeIf { it in setOf("餐饮", "饮品", "交通", "学习", "居家", "日用", "收入") }
            ?: if (txType == TransactionType.INCOME) "收入" else "日用"

        val note = quote?.note("$rawAmount $rawCurrency")?.plus(" · 辅助识别") ?: "AI 辅助识别"
        val rawEvidence = listOf(event.title.trim(), event.content.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .take(600)

        ParsedDraft(
            amountCents = amountCents,
            type = txType,
            merchant = merchant,
            suggestedCategoryName = category,
            cardLast4 = cardLast4,
            note = note,
            sourceChannel = event.channel,
            sourcePackage = event.sourcePackage,
            ruleId = "ai_l3_fallback_v1",
            occurredAt = event.timestamp,
            sanitizedSnippet = "AI L3 脱敏识别 · 商户「$merchant」· 金额 ${MoneyFormatter.formatUnsigned(amountCents)}",
            rawEvidence = rawEvidence
        )
    }

    private fun extractFirstJsonObject(raw: String): JsonObject? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject
        }.getOrNull()
    }

    private fun callOpenAiCompatible(
        baseUrl: String,
        apiKey: String,
        model: String,
        sanitizedPayload: String
    ): String = callOpenAiCompatibleCustom(
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        systemPrompt = "你是 TraceLedger 的个人财务顾问。所有数字已由本地数据库精确计算并脱敏，严禁自行编造未出现的交易或重新估算总额。请用克制、专业、简短的中文给出 2-3 条可执行建议。",
        userPrompt = sanitizedPayload,
        temperature = 0.3,
        connectTimeoutMs = 12_000,
        readTimeoutMs = 25_000
    )

    private fun callOpenAiCompatibleCustom(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): String {
        require(ModelGuard.accepts(baseUrl)) { "请配置 HTTPS 服务地址" }
        val endpoint = baseUrl.trim().trimEnd('/') + "/chat/completions"
        val url = URL(endpoint)
        require(url.protocol.equals("https", ignoreCase = true) && url.userInfo == null) { "请配置 HTTPS 服务地址" }
        val conn = openConnection(url).apply {
            instanceFollowRedirects = false
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }

        val bodyJson = buildJsonObject {
            put("model", JsonPrimitive(model.ifBlank { "deepseek-chat" }))
            put("temperature", JsonPrimitive(temperature))
            put("max_tokens", JsonPrimitive(1024))
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", JsonPrimitive("system"))
                    put("content", JsonPrimitive(systemPrompt))
                })
                add(buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", JsonPrimitive(userPrompt))
                })
            })
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyJson.toString()) }
            val code = conn.responseCode
            check(code in 200..299) { "HTTP $code" }
            val respText = conn.inputStream.use { ModelGuard.read(it) }
            val parsed = json.parseToJsonElement(respText).jsonObject
            parsed["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")
                ?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: error("模型未返回有效文本")
        } finally {
            conn.disconnect()
        }
    }

    private fun buildDeterministicLocalAnswer(
        question: String,
        ctx: FinanceAggregateContext
    ): String {
        val totalStr = MoneyFormatter.formatUnsigned(ctx.netExpenseCents)
        val incomeStr = MoneyFormatter.formatUnsigned(ctx.incomeCents)
        val safeStr = MoneyFormatter.formatUnsigned(ctx.dailySafeToSpendCents)
        val usedPct = (ctx.budgetUsedRatio * 100).toInt()
        val top = ctx.categoryTotals.firstOrNull()
        if (listOf("大额", "异常", "偏高", "聚类", "分布").any { it in question }) {
            val count = ctx.unusualCount
                ?: return "本期数据还不足以判断。至少需要 9 笔已确认的正支出，且金额有变化。"
            val n = ctx.bandCounts.sum()
            val groups = ctx.bandCounts.joinToString("、")
            return "${ctx.periodLabel}共 $n 笔支出，其中 $count 笔高于常规范围。" +
                "按单笔金额从低到高分为 ${ctx.bandCounts.size} 档，各档分别有 $groups 笔。" +
                "偏高的判定采用上四分位数加 1.5 倍四分位距，可在消费排行核对具体账单。"
        }
        val category = (ctx.categoryLimits.keys + ctx.categoryTotals.map { it.first } +
            listOf("餐饮", "饮品", "学习", "居家", "交通", "日用"))
            .filter { it.isNotBlank() && it in question }.maxByOrNull { it.length }
        if (category != null) {
            val spent = ctx.categoryTotals.filter { it.first == category }.sumOf { it.second }
            val limit = ctx.categoryLimits[category]
            val summary = "${ctx.periodLabel}「$category」支出 ¥${MoneyFormatter.formatUnsigned(spent)}。"
            return summary + when {
                limit == null || limit <= 0L -> "该分类未设置预算，暂时无法判断是否超支。"
                spent > limit -> "已超出分类预算 ¥${MoneyFormatter.formatUnsigned(spent - limit)}。"
                else -> "分类预算还剩 ¥${MoneyFormatter.formatUnsigned(limit - spent)}。"
            }
        }
        if ("收入" in question || "结余" in question) {
            val label = if (ctx.incomeCents >= ctx.netExpenseCents) "结余" else "缺口"
            val difference = kotlin.math.abs(ctx.incomeCents - ctx.netExpenseCents)
            return "${ctx.periodLabel}收入 ¥$incomeStr，净支出 ¥$totalStr，$label ¥${MoneyFormatter.formatUnsigned(difference)}。"
        }
        if (ctx.netExpenseCents <= 0L) return "${ctx.periodLabel}暂无净支出。"
        val focus = top?.let { "支出最多的分类为「${it.first}」，共 ¥${MoneyFormatter.formatUnsigned(it.second)}。" }.orEmpty()
        val advice = when {
            ctx.budgetUsedRatio <= 0f -> "本周期未设置总预算，可先参考分类支出设定上限。"
            usedPct >= 100 -> "预算已用完，可优先核对支出最多的分类，再安排下期额度。"
            else -> "预算已用 $usedPct%，本期剩余日均可用 ¥$safeStr。"
        }
        return "${ctx.periodLabel}净支出 ¥$totalStr，收入 ¥$incomeStr。$focus$advice"
    }
}
