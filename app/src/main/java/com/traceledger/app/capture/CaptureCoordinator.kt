package com.traceledger.app.capture

import android.content.Context
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.rules.LocalCategoryHints
import com.traceledger.app.domain.usecase.OcrAccountMatcher
import com.traceledger.app.capture.overlay.CaptureOverlayService
import com.traceledger.app.domain.dedup.CrossChannelDeduplicator
import com.traceledger.app.domain.dedup.MergeDecision
import com.traceledger.app.domain.repository.CaptureChange
import com.traceledger.app.domain.privacy.PaymentEvidence
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParseResult
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.parser.RuleBasedPaymentParser
import com.traceledger.app.domain.repository.LedgerRepository
import com.traceledger.app.domain.rules.ZeroFareRideRule
import com.traceledger.app.domain.usecase.AccountResolver
import com.traceledger.app.domain.usecase.RefundOffsetEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

internal const val OCR_REVIEW_NEEDED = "截图未入账，需核对"

/**
 * 捕获管线实时诊断条目（用于权限与规则测试沙盒展示）。
 */
data class CaptureAuditEntry(
    val timestamp: Long,
    val sourcePackage: String,
    val outcome: String,
    val detail: String,
    val isMerged: Boolean = false,
    val ignoredZeroFareRide: Boolean = false
)

/**
 * 自动记账核心外观协调器（Facade Pattern）：
 * 串联：防误记过滤 → 规则解析 → ±90s 跨通道去重合并 → Room 原子入库 → L0 悬浮窗确认。
 */
class CaptureCoordinator(
    private val appContext: Context,
    private val repository: LedgerRepository,
    private val parser: RuleBasedPaymentParser = RuleBasedPaymentParser(),
    private val deduplicator: CrossChannelDeduplicator = CrossChannelDeduplicator(),
    private val isRefundAutoOffsetEnabled: () -> Boolean = { false },
    private val prepareRates: suspend () -> Unit = {},
    private val shouldIgnoreZeroFareRides: () -> Boolean = { false },
    private val aiFallbackParser: (suspend (RawCaptureEvent) -> ParsedDraft?)? = null
) {

    private val _recentAudits = MutableStateFlow<List<CaptureAuditEntry>>(emptyList())
    val recentAudits: StateFlow<List<CaptureAuditEntry>> = _recentAudits.asStateFlow()
    private val recentAiKeys = ConcurrentHashMap<String, Long>()

    private val watchedPackages = setOf(
        "com.tencent.mm",
        "com.eg.android.AlipayGphone",
        "com.unionpay",
        "cmb.pb",
        "com.icbc",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.chinamworld.bocmbci",
        "com.oplus.mms",
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging"
    )

    @Volatile
    var autoCaptureEnabled: Boolean = true

    @Volatile
    var overlayConfirmEnabled: Boolean = true

    suspend fun processEvent(
        event: RawCaptureEvent,
        showOverlay: Boolean = overlayConfirmEnabled,
        fallbackMerchant: String? = null
    ): CaptureAuditEntry {
        if (!autoCaptureEnabled) {
            return recordAudit(event, "已暂停", "自动监听总开关已关闭")
        }

        if (RuleBasedPaymentParser.containsForeignAmount(event.combinedText)) prepareRates()
        return when (val result = parser.parse(event)) {
            is ParseResult.FilteredNoise -> {
                recordAudit(event, "已拦截噪声", result.reason)
            }
            ParseResult.Unmatched -> {
                if (event.sourcePackage in watchedPackages || event.channel == com.traceledger.app.domain.model.CaptureChannel.SMS) {
                    // 第 3 层（可选 L3 脱敏云端 AI 疑难兜底）：仅在开启开关、含数字且短期未重复时触发
                    val aiDraft = tryAiFallbackIfEligible(event)
                    if (aiDraft != null) {
                        return handleMatchedDraft(aiDraft, showOverlay)
                    }
                    val shortPkg = event.sourcePackage.substringAfterLast('.')
                    val preview = listOf(event.title, event.content)
                        .filter { it.isNotBlank() }
                        .joinToString("｜")
                        .take(48)
                    recordAudit(event, "未命中支付规则", "[$shortPkg] $preview")
                } else {
                    CaptureAuditEntry(
                        timestamp = event.timestamp,
                        sourcePackage = event.sourcePackage,
                        outcome = "未命中支付规则",
                        detail = event.sourcePackage
                    )
                }
            }
            is ParseResult.Matched -> {
                val enrichedDraft = if (result.draft.merchant == "微信消费" && !fallbackMerchant.isNullOrBlank()) {
                    result.draft.copy(merchant = fallbackMerchant)
                } else {
                    result.draft
                }
                handleMatchedDraft(enrichedDraft, showOverlay)
            }
        }
    }

    fun recordExternalAudit(
        sourcePackage: String,
        outcome: String,
        detail: String,
        isMerged: Boolean = false
    ) {
        recordAudit(
            RawCaptureEvent(
                channel = com.traceledger.app.domain.model.CaptureChannel.OCR,
                sourcePackage = sourcePackage,
                title = "",
                content = "",
                timestamp = System.currentTimeMillis()
            ),
            outcome = outcome,
            detail = detail,
            isMerged = isMerged
        )
    }

    /**
     * 直接处理已完成结构化解析的草稿（用于 L3 离线 OCR / 系统截屏自动识别，复用去重与 L0 悬浮窗确认）。
     */
    suspend fun processParsedDraft(
        draft: ParsedDraft,
        showOverlay: Boolean = overlayConfirmEnabled
    ): CaptureAuditEntry {
        if (!autoCaptureEnabled && draft.sourceChannel != com.traceledger.app.domain.model.CaptureChannel.OCR) {
            return recordAudit(
                RawCaptureEvent(draft.sourceChannel, draft.sourcePackage, "", "", draft.occurredAt),
                "已暂停",
                "自动监听总开关已关闭"
            )
        }
        return handleMatchedDraft(draft, showOverlay)
    }

    private suspend fun tryAiFallbackIfEligible(event: RawCaptureEvent): ParsedDraft? {
        val handler = aiFallbackParser ?: return null
        val text = event.combinedText
        if (!PaymentEvidence.eligible(event)) return null
        val key = "${event.sourcePackage}|${text.trim().take(120)}"
        val now = System.currentTimeMillis()
        val lastAt = recentAiKeys[key]
        if (lastAt != null && now - lastAt < 60_000L) return null
        recentAiKeys[key] = now
        if (recentAiKeys.size > 80) {
            recentAiKeys.entries.removeIf { now - it.value > 120_000L }
        }
        return runCatching { handler(event) }.getOrNull()
    }

    /**
     * 手动选图或分享的草稿在确认前不写库。原始 OCR 文本留下作为来源，
     * 用户改正的商户用于展示、去重和重新分类，建卡与入账共用一个事务。
     */
    suspend fun confirmOcr(
        draft: ParsedDraft,
        merchant: String,
        accountId: Long?,
        createAccount: Boolean
    ): CaptureAuditEntry {
        require(draft.sourceChannel == CaptureChannel.OCR)
        require((accountId != null) xor createAccount)
        val corrected = merchant.trim()
        require(corrected.isNotBlank())
        val checked = if (corrected == draft.merchant) draft else draft.copy(
            merchant = corrected,
            suggestedCategoryName = LocalCategoryHints.suggest(corrected, draft.type, draft.note),
            sanitizedSnippet = draft.sanitizedSnippet.replaceFirst("「${draft.merchant}」", "「$corrected」")
        )
        return handleMatchedDraft(checked, showOverlay = false, review = OcrChoice(accountId, createAccount))
    }

    private data class OcrChoice(val accountId: Long?, val createAccount: Boolean)

    private data class CaptureResult(
        val outcome: String,
        val detail: String,
        val change: CaptureChange? = null,
        val merged: Boolean = false,
        val accountName: String = "默认账户"
    )

    private suspend fun handleMatchedDraft(
        draft: ParsedDraft,
        showOverlay: Boolean,
        review: OcrChoice? = null
    ): CaptureAuditEntry {
        val event = RawCaptureEvent(draft.sourceChannel, draft.sourcePackage, "", "", draft.occurredAt)
        // 通知、截图和解析兜底共用此入口。忽略时不去重、写库、追加溯源或弹出确认窗。
        if (ZeroFareRideRule(shouldIgnoreZeroFareRides()).ignores(draft)) {
            return recordAudit(event, "已忽略零元骑行", "已按本机记账偏好跳过", ignoredZeroFareRide = true)
        }
        // 查询候选和写入同一事务。网络请求在事务前完成，悬浮窗仅在提交成功后出现。
        val result = repository.atomically { persistDraft(draft, showOverlay, review) }
        val change = result.change
        if (showOverlay && change != null) {
            CaptureOverlayService.showConfirmation(
                context = appContext,
                transactionId = change.after.id,
                merchant = change.after.merchant,
                accountName = result.accountName,
                amountCents = draft.amountCents,
                type = draft.type,
                isMerged = result.merged,
                change = change
            )
        }
        return recordAudit(event, result.outcome, result.detail, result.merged)
    }

    private suspend fun persistDraft(
        draft: ParsedDraft,
        showOverlay: Boolean,
        review: OcrChoice?
    ): CaptureResult {
        repository.ensureSeedData()
        val accounts = repository.getAccountsSnapshot().toMutableList()
        val categories = repository.getCategoriesSnapshot()
        val candidates = repository.findSameAmountInWindow(
            draft.amountCents, draft.occurredAt - 90_000L, draft.occurredAt + 90_000L
        )
        val trace = CaptureTrace(
            transactionId = 0L,
            channel = draft.sourceChannel,
            packageName = draft.sourcePackage,
            sanitizedSnippet = draft.sanitizedSnippet,
            capturedAt = draft.occurredAt,
            ruleId = draft.ruleId,
            rawEvidence = draft.rawEvidence
        )
        val eligible = candidates.filter { tx ->
            val sameChannel = repository.captureTraces(tx.id).filter { it.channel == trace.channel }
            if (tx.type == draft.type && sameChannel.any {
                    it.packageName == trace.packageName && it.capturedAt == trace.capturedAt &&
                        it.rawEvidence.isNotBlank() && it.rawEvidence == trace.rawEvidence
                }) {
                return CaptureResult("重复事件已忽略", "已有账单 #${tx.id}")
            }
            sameChannel.isEmpty()
        }

        // 在同一数据库快照中复核，防止确认期间账户已被归档或产生新的同名候选。
        val isOcr = draft.sourceChannel == CaptureChannel.OCR
        val selected = when {
            !isOcr -> null
            review == null -> {
                if (draft.merchantAlternatives.isNotEmpty() || draft.merchant.isBlank() ||
                    draft.merchant == "截图识别账单"
                ) {
                    return CaptureResult(OCR_REVIEW_NEEDED, "商户识别不确定，请选图核对")
                }
                OcrAccountMatcher.match(draft, accounts)
                    ?: return CaptureResult(OCR_REVIEW_NEEDED, "付款账户不确定，请选图核对")
            }
            review.createAccount -> {
                val proposed = requireNotNull(OcrAccountMatcher.newAccount(draft, accounts))
                proposed.copy(id = repository.upsertAccount(proposed)).also { accounts.add(it) }
            }
            else -> requireNotNull(accounts.singleOrNull { it.id == review.accountId && !it.isArchived })
        }
        // 已明确付款账户的截图只与该账户的候选合并，不能把另一张卡的同额订单移走。
        val sameAccount = if (selected == null) eligible else eligible.filter { it.accountId == selected.id }
        val decision = deduplicator.evaluate(draft, sameAccount, accounts)
        if (decision is MergeDecision.MergeIntoExisting) {
            val change = repository.mergeIntoExistingTransaction(
                decision.existingTransactionId, if (review != null) draft.merchant else decision.mergedMerchant,
                selected?.id ?: decision.mergedAccountId,
                decision.confidence, trace
            ) ?: error("待合并账单不存在")
            return CaptureResult(
                "跨通道已合并 (${(decision.confidence * 100).toInt()}%)",
                "合并至 #${decision.existingTransactionId}「${decision.mergedMerchant}」",
                change, merged = true,
                accountName = selected?.name ?: accounts.firstOrNull { it.id == decision.mergedAccountId }?.name ?: "默认账户"
            )
        }
        val account = selected ?: AccountResolver.resolveOrCreateAccount(draft, accounts, repository)
        if (draft.type == TransactionType.REFUND && isRefundAutoOffsetEnabled() && account != null) {
            val original = RefundOffsetEngine.findBestOriginalExpense(
                draft.amountCents, draft.merchant, draft.occurredAt,
                repository.getAllTransactionsSnapshot().filter { it.accountId == account.id && it.affectsBalance }
            )
            if (original != null && repository.applyRefundOffsetOnExisting(original.id, draft.amountCents) != null) {
                return CaptureResult("已抵消原账单 #${original.id}", "退款已直接冲抵「${original.merchant}」", merged = true)
            }
        }
        val learnedCategoryId = repository.matchLearnedCategoryId(draft.merchant, draft.type)
        val category = categories.firstOrNull { it.id == learnedCategoryId } ?: resolveCategory(draft, categories)
        val transaction = Transaction(
            amountCents = draft.amountCents,
            type = draft.type,
            categoryId = category?.id ?: 4L,
            accountId = account?.id ?: 1L,
            merchant = draft.merchant,
            note = draft.note,
            occurredAt = draft.occurredAt,
            sourceChannel = draft.sourceChannel,
            dedupFingerprint = draft.dedupFingerprint
        )
        val id = repository.recordTransaction(transaction, trace)
        val change = if (showOverlay) {
            CaptureChange(null, transaction.copy(id = id), repository.captureTraces(id).single())
        } else null
        val outcome = if (review == null) "自动入账 #$id" else "已确认入账 #$id"
        return CaptureResult(outcome, draft.sanitizedSnippet, change, accountName = account?.name ?: "默认账户")
    }

    private fun resolveCategory(draft: ParsedDraft, categories: List<Category>): Category? =
        categories.firstOrNull { it.name == draft.suggestedCategoryName && it.type == draft.type }
            ?: categories.firstOrNull { it.type == draft.type }
            ?: categories.firstOrNull()

    private fun recordAudit(
        event: RawCaptureEvent,
        outcome: String,
        detail: String,
        isMerged: Boolean = false,
        ignoredZeroFareRide: Boolean = false
    ): CaptureAuditEntry {
        val entry = CaptureAuditEntry(
            timestamp = event.timestamp,
            sourcePackage = event.sourcePackage,
            outcome = outcome,
            detail = detail,
            isMerged = isMerged,
            ignoredZeroFareRide = ignoredZeroFareRide
        )
        _recentAudits.update { old -> (listOf(entry) + old).take(20) }
        return entry
    }
}
