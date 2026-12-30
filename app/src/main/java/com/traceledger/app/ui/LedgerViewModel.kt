package com.traceledger.app.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.traceledger.app.capture.CaptureAuditEntry
import com.traceledger.app.capture.CaptureCoordinator
import com.traceledger.app.capture.ocr.MlKitLocalOcrProcessor
import com.traceledger.app.capture.screenshot.ScreenshotAutoObserver
import com.traceledger.app.capture.sms.SmsInboxHistoryScanner
import com.traceledger.app.capture.sms.SmsScanRange
import com.traceledger.app.core.designsystem.TraceThemePreset
import com.traceledger.app.data.local.AiConfigStore
import com.traceledger.app.data.local.CloudStore
import com.traceledger.app.data.local.AiPrivacyConfig
import com.traceledger.app.data.local.ThemePresetStore
import com.traceledger.app.data.remote.PrivacyGuardedAiClient
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.toDomainModel
import com.traceledger.app.domain.dedup.CrossChannelDeduplicator
import com.traceledger.app.domain.dedup.ImportMatchDecision
import com.traceledger.app.domain.usecase.SpendingPattern
import com.traceledger.app.domain.usecase.MonthlyOutlook
import com.traceledger.app.domain.usecase.SpendingClusters
import kotlinx.coroutines.flow.flowOn
import com.traceledger.app.domain.importer.BillCsvImporter
import com.traceledger.app.domain.importer.XlsxTableReader
import com.traceledger.app.data.local.LocalRollback
import com.traceledger.app.domain.importer.BillImportPreview
import com.traceledger.app.domain.importer.BillPlatform
import com.traceledger.app.domain.importer.ImportedBillRow
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.Budget
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Category
import com.traceledger.app.domain.model.CategoryBreakdown
import com.traceledger.app.domain.model.CategoryBudgetProgress
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.model.MonthlySummary
import com.traceledger.app.domain.model.RecurringBill
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionItem
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.NaturalLanguageLedgerParser
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.privacy.PrivacyAuditRecord
import com.traceledger.app.domain.repository.LedgerRepository
import com.traceledger.app.domain.rules.ZeroFareRideRule
import com.traceledger.app.domain.usecase.AccountResolver
import com.traceledger.app.domain.usecase.LedgerCalculator
import com.traceledger.app.domain.usecase.OcrAccountMatcher
import com.traceledger.app.domain.usecase.RecurringBillScheduler
import com.traceledger.app.domain.usecase.RefundOffsetEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

enum class BillPeriodMode(val label: String) {
    WEEK("周账单"),
    MONTH("月账单"),
    YEAR("年账单")
}

data class TrendBarPoint(
    val label: String,
    val expenseCents: Long,
    val incomeCents: Long = 0L
)

data class HeatmapDayCell(
    val dayOfMonth: Int,
    val expenseCents: Long,
    val intensityLevel: Int, // 0 = 零消费自律日, 1..4 = 支出强度梯度
    val txCount: Int = 0,
    val topMerchant: String = ""
)

data class DailyGroup(
    val date: LocalDate,
    val expenseCents: Long,
    val incomeCents: Long,
    val items: List<TransactionItem>
)

/**
 * 年账单月度聚合分组（防止年账单按日平铺无限下拉，支持折叠总览 + 单月展开 + 一键进入该月）。
 */
data class MonthlyGroup(
    val yearMonth: YearMonth,
    val expenseCents: Long,
    val incomeCents: Long,
    val refundCents: Long,
    val transactionCount: Int,
    val dailyGroups: List<DailyGroup>
) {
    val netExpenseCents: Long
        get() = (expenseCents - refundCents).coerceAtLeast(0L)
}

enum class SearchAmountFilter(val label: String) {
    ALL("金额不限"),
    ZERO_DEDUCT("0元抵扣"),
    OVER_50("≥ ¥50"),
    OVER_200("≥ ¥200")
}

enum class SearchSortOrder(val label: String) {
    NEWEST("最新优先"),
    OLDEST("最早优先"),
    AMOUNT_DESC("金额降序"),
    AMOUNT_ASC("金额升序")
}

data class SearchFilterCriteria(
    val query: String = "",
    val type: TransactionType? = null,
    val categoryId: Long? = null,
    val tag: String? = null,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val amountFilter: SearchAmountFilter = SearchAmountFilter.ALL,
    val sortOrder: SearchSortOrder = SearchSortOrder.NEWEST,
    val minimum: String = "",
    val maximum: String = "",
    val confirmed: Boolean? = null
)

data class UndoBannerState(
    val id: Long,
    val message: String,
    val canUndo: Boolean = true
)

data class OcrUiState(
    val ocrProcessing: Boolean = false,
    val ocrStatusBanner: String? = null,
    val review: OcrReview? = null
)

data class BillImportUiState(
    val isBusy: Boolean = false,
    val preview: BillImportPreview? = null,
    val statusMessage: String? = null,
    val ignoredZeroFareRideCount: Int = 0
) {
    /** 从原始批次派生可见行，忽略数不再计入重复、待核对、新增或合并。 */
    internal fun withRidePreference(enabled: Boolean): BillImportUiState {
        val source = preview ?: return this
        if (!enabled) return this
        val rule = ZeroFareRideRule(enabled)
        val rows = source.rows.filterNot { rule.ignores(it.draft) }
        if (rows.size == source.rows.size) return this
        return copy(preview = source.copy(rows = rows), ignoredZeroFareRideCount = source.rows.size - rows.size)
    }

    /** 只接受当前批次实际勾选的可见行，避免过期选择或新增的待核对行被隐式导入。 */
    internal fun selectedRows(previewId: Long, selectedRowKeys: Set<String>): List<ImportedBillRow> {
        if (isBusy || preview == null || preview.previewId != previewId) return emptyList()
        return preview.rows.filter { !it.isDuplicate && it.selectionKey() in selectedRowKeys }
    }
}

data class LedgerUiState(
    val periodMode: BillPeriodMode = BillPeriodMode.MONTH,
    val periodLabel: String = "",
    val isCurrentPeriod: Boolean = true,
    val anchorDate: LocalDate = LocalDate.now(),
    val themePreset: TraceThemePreset = TraceThemePreset.CALMER_INDIGO,
    val darkTheme: Boolean = true,
    val privacyMaskEnabled: Boolean = false,
    val screenshotAutoEnabled: Boolean = true,
    val summary: MonthlySummary = MonthlySummary(0, 0, 0, 0, 0, 300_000L, 0f, 0),
    val prevPeriodExpenseCents: Long = 0L,
    val periodTransactionCount: Int = 0,
    val spendingPattern: SpendingPattern? = null,
    val outlook: MonthlyOutlook? = null,
    val unusualExpenses: List<TransactionItem> = emptyList(),
    val dailyGroups: List<DailyGroup> = emptyList(),
    val monthlyGroups: List<MonthlyGroup> = emptyList(),
    val breakdown: List<CategoryBreakdown> = emptyList(),
    val incomeBreakdown: List<CategoryBreakdown> = emptyList(),
    val trendPoints: List<TrendBarPoint> = emptyList(),
    val weekdayTotals: List<Long> = List(7) { 0L },
    val heatmapFirstDayOffset: Int = 0,
    val heatmapCells: List<HeatmapDayCell> = emptyList(),
    val zeroSpendDaysCount: Int = 0,
    val topExpenses: List<TransactionItem> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val categories: List<Category> = emptyList(),
    val totalAssetsCents: Long = 0L,
    val totalLiabilitiesCents: Long = 0L,
    val netWorthCents: Long = 0L,
    val recentCaptureAudits: List<CaptureAuditEntry> = emptyList(),
    val aiConfig: AiPrivacyConfig = AiPrivacyConfig(),
    val privacyAuditLogs: List<PrivacyAuditRecord> = emptyList(),
    val ocrUi: OcrUiState = OcrUiState(),
    val billImportUi: BillImportUiState = BillImportUiState(),
    val undoBanner: UndoBannerState? = null,
    val categoryBudgets: List<Budget> = emptyList(),
    val categoryBudgetProgress: List<CategoryBudgetProgress> = emptyList(),
    val merchantRules: List<MerchantRule> = emptyList(),
    val recurringBills: List<RecurringBill> = emptyList(),
    val dueRecurringBills: List<RecurringBill> = emptyList(),
    val monthlyFixedExpenseCents: Long = 0L,
    val biometricLockEnabled: Boolean = false,
    val refundAutoOffsetEnabled: Boolean = false,
    val ignoreZeroFareRides: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerViewModel(
    private val repository: LedgerRepository,
    private val captureCoordinator: CaptureCoordinator,
    private val aiConfigStore: AiConfigStore,
    private val cloudStore: CloudStore,
    private val aiClient: PrivacyGuardedAiClient,
    private val ocrProcessor: MlKitLocalOcrProcessor,
    private val screenshotAutoObserver: ScreenshotAutoObserver,
    private val themePresetStore: ThemePresetStore,
    private val nlpParser: NaturalLanguageLedgerParser = NaturalLanguageLedgerParser(),
    private val billCsvImporter: BillCsvImporter = BillCsvImporter(),
    private val smsHistoryScanner: SmsInboxHistoryScanner = SmsInboxHistoryScanner(),
    private val crossChannelDeduplicator: CrossChannelDeduplicator = CrossChannelDeduplicator()
) : ViewModel() {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val periodMode = MutableStateFlow(BillPeriodMode.MONTH)
    private val anchorDate = MutableStateFlow(LocalDate.now(zone))
    private val privacyMask = MutableStateFlow(false)
    private val ocrUiState = MutableStateFlow(OcrUiState())
    private val billImportUiState = MutableStateFlow(BillImportUiState())
    private val undoBannerState = MutableStateFlow<UndoBannerState?>(null)
    private var pendingUndoOperation: (suspend () -> Unit)? = null
    private var undoAutoDismissJob: Job? = null
    private var undoSeq: Long = 0L
    internal val maintenance = LedgerMaintenance(repository, viewModelScope) { message, undo ->
        themePresetStore.markDemoSeedConsumed()
        clearBillImportPreview()
        ocrUiState.value = OcrUiState()
        showUndoBanner(message, undo, 10_000L)
    }

    internal val cloud = CloudController(cloudStore, repository, viewModelScope, maintenance)

    init {
        viewModelScope.launch {
            repository.ensureSeedData(allowDemoTransactions = false)
            themePresetStore.markDemoSeedConsumed()
            if (themePresetStore.shouldCleanLegacyDemoCards()) {
                repository.cleanupLegacyDemoBankAccounts()
                themePresetStore.markLegacyDemoCardsCleaned()
            }
        }
    }

    private val periodQuery = combine(periodMode, anchorDate) { mode, date ->
        computePeriodRange(mode, date, zone)
    }

    private val periodTransactions = periodQuery.flatMapLatest { range ->
        val prevRange = computePreviousRange(range, zone)
        combine(
            repository.observeTransactionsBetween(range.startMillis, range.endMillis),
            repository.observeTransactionsBetween(prevRange.startMillis, prevRange.endMillis)
        ) { currentTxs, prevTxs -> Triple(range, currentTxs, prevTxs) }
    }

    private val coreExtraFlow = combine(
        repository.observeCategoryBudgets(),
        repository.observeMerchantRules(),
        repository.observeRecurringBills(),
        themePresetStore.biometricLockEnabled,
        themePresetStore.refundAutoOffsetEnabled
    ) { categoryBudgets, merchantRules, recurringBills, biometricLock, refundAutoOffset ->
        CoreExtra(categoryBudgets, merchantRules, recurringBills, biometricLock, refundAutoOffset)
    }

    private val coreDataFlow = combine(
        combine(
            periodTransactions,
            repository.observeAccounts(),
            repository.observeCategories(),
            repository.observeAllTraceCounts(),
            repository.observeMonthlyBudgetLimitCents()
        ) { (range, txs, prevTxs), accounts, categories, traceCounts, budgetLimit ->
            CoreSnapshot(range, txs, prevTxs, accounts, categories, traceCounts, budgetLimit)
        },
        coreExtraFlow,
        themePresetStore.ignoreZeroFareRides
    ) { snap, extra, ignoreZeroFareRides ->
        // 两期数据在分组、笔数、均值和分析前统一筛选。仓储、备份与同步始终保留完整流水。
        val rule = ZeroFareRideRule(ignoreZeroFareRides)
        snap.copy(
            transactions = rule.visible(snap.transactions, repository::captureTraces),
            prevTransactions = rule.visible(snap.prevTransactions, repository::captureTraces),
            ignoreZeroFareRides = ignoreZeroFareRides,
            categoryBudgets = extra.categoryBudgets,
            merchantRules = extra.merchantRules,
            recurringBills = extra.recurringBills,
            biometricLockEnabled = extra.biometricLock,
            refundAutoOffsetEnabled = extra.refundAutoOffset
        )
    }

    private val aiAndPrefsFlow = combine(
        themePresetStore.preset,
        privacyMask,
        captureCoordinator.recentAudits,
        aiConfigStore.config,
        combine(
            repository.observePrivacyAuditLogs(),
            ocrUiState,
            combine(billImportUiState, themePresetStore.ignoreZeroFareRides) { raw, enabled ->
                raw.withRidePreference(enabled)
            },
            screenshotAutoObserver.enabled,
            undoBannerState
        ) { logs, ui, importUi, screenshotEnabled, undo ->
            ExtraStates(logs, ui, importUi, screenshotEnabled, undo)
        }
    ) { preset, mask, captureAudits, cfg, extra ->
        AiAndPrefs(
            themePreset = preset,
            privacyMask = mask,
            captureAudits = captureAudits,
            aiConfig = cfg,
            privacyLogs = extra.privacyLogs,
            ocrUi = extra.ocrUi,
            billImportUi = extra.billImportUi,
            screenshotAutoEnabled = extra.screenshotAutoEnabled,
            undoBanner = extra.undoBanner
        )
    }

    // 时间范围与两组流水一起发射，避免切月时用新月份解释上一期的流水。
    private val analysisFlow = coreDataFlow.map { snap ->
        val range = snap.range
        val catMap = snap.categories.associateBy { it.id }
        val accMap = snap.accounts.associateBy { it.id }

        val items = snap.transactions.map { tx ->
            val cat = catMap[tx.categoryId]
            val acc = accMap[tx.accountId]
            TransactionItem(
                transaction = tx,
                categoryName = cat?.name ?: "其他",
                categoryIconKey = cat?.iconKey ?: "shopping",
                accountName = acc?.name ?: "默认账户",
                traceCount = snap.traceCounts[tx.id] ?: 0
            )
        }

        val groups = items
            .groupBy { Instant.ofEpochMilli(it.transaction.occurredAt).atZone(zone).toLocalDate() }
            .entries
            .sortedByDescending { it.key }
            .map { (date, dayItems) ->
                val dayExpense = dayItems
                    .filter { it.transaction.type == TransactionType.EXPENSE }
                    .sumOf { it.transaction.amountCents }
                val dayIncome = dayItems
                    .filter { it.transaction.type == TransactionType.INCOME }
                    .sumOf { it.transaction.amountCents }
                DailyGroup(date, dayExpense, dayIncome, dayItems)
            }

        val monthlyGroups = if (range.mode == BillPeriodMode.YEAR) {
            groups
                .groupBy { YearMonth.from(it.date) }
                .entries
                .sortedByDescending { it.key }
                .map { (ym, monthDays) ->
                    val monthItems = monthDays.flatMap { it.items }
                    val exp = monthItems.filter { it.transaction.type == TransactionType.EXPENSE }.sumOf { it.transaction.amountCents }
                    val inc = monthItems.filter { it.transaction.type == TransactionType.INCOME }.sumOf { it.transaction.amountCents }
                    val ref = monthItems.filter { it.transaction.type == TransactionType.REFUND }.sumOf { it.transaction.amountCents }
                    MonthlyGroup(
                        yearMonth = ym,
                        expenseCents = exp,
                        incomeCents = inc,
                        refundCents = ref,
                        transactionCount = monthItems.size,
                        dailyGroups = monthDays
                    )
                }
        } else {
            emptyList()
        }

        val periodBudgetCents = when (range.mode) {
            BillPeriodMode.WEEK -> snap.budgetLimit / 4L
            BillPeriodMode.MONTH -> snap.budgetLimit
            BillPeriodMode.YEAR -> snap.budgetLimit * 12L
        }

        val (firstDayOffset, heatmapCells, zeroDays) = buildMonthlyHeatmap(range.anchorDate, snap.transactions, zone)

        val today = LocalDate.now(zone)
        val isCurrent = !today.isBefore(range.startDate) && !today.isAfter(range.endDate)

        val prevExpenseCents = LedgerCalculator.calculateMonthlySummary(
            transactions = snap.prevTransactions,
            monthlyBudgetCents = periodBudgetCents,
            remainingDaysInMonth = 1
        ).netExpenseCents

        val totalAssets = snap.accounts.filter { it.balanceCents > 0L }.sumOf { it.balanceCents }
        val totalLiabilities = snap.accounts.filter { it.balanceCents < 0L }.sumOf { -it.balanceCents }

        val breakdown = LedgerCalculator.calculateExpenseBreakdown(snap.transactions, snap.categories)
        val spentByCategory = breakdown.associate { it.categoryId to it.totalCents }

        val categoryBudgetProgress = snap.categoryBudgets
            .mapNotNull { b ->
                val catId = b.categoryId ?: return@mapNotNull null
                val cat = catMap[catId] ?: return@mapNotNull null
                val scaledLimit = when (range.mode) {
                    BillPeriodMode.WEEK -> b.limitCents / 4L
                    BillPeriodMode.MONTH -> b.limitCents
                    BillPeriodMode.YEAR -> b.limitCents * 12L
                }.coerceAtLeast(1L)
                val spent = spentByCategory[catId] ?: 0L
                CategoryBudgetProgress(
                    categoryId = catId,
                    categoryName = cat.name,
                    iconKey = cat.iconKey,
                    spentCents = spent,
                    limitCents = scaledLimit,
                    ratio = spent.toFloat() / scaledLimit.toFloat()
                )
            }
            .sortedByDescending { it.ratio }

        val pattern = SpendingClusters.analyze(snap.transactions)
        val unusual = pattern?.unusualIds.orEmpty().take(3)
        val dueRecurring = snap.recurringBills.filter { RecurringBillScheduler.isDueNow(it, today) }
        val monthlyFixed = RecurringBillScheduler.monthlyFixedExpenseCents(snap.recurringBills)

        LedgerUiState(
            periodMode = range.mode,
            periodLabel = range.label,
            isCurrentPeriod = isCurrent,
            anchorDate = range.anchorDate,
            summary = LedgerCalculator.calculateMonthlySummary(
                transactions = snap.transactions,
                monthlyBudgetCents = periodBudgetCents,
                remainingDaysInMonth = range.remainingDays
            ),
            prevPeriodExpenseCents = prevExpenseCents,
            spendingPattern = pattern,
            unusualExpenses = unusual.mapNotNull { id -> items.firstOrNull { it.transaction.id == id } },
            outlook = if (isCurrent && range.mode == BillPeriodMode.MONTH) {
                MonthlyOutlook.analyze(snap.transactions, periodBudgetCents, today, zone)
            } else null,
            periodTransactionCount = snap.transactions.count {
                it.type != TransactionType.TRANSFER && it.status == com.traceledger.app.domain.model.RecordStatus.CONFIRMED
            },
            dailyGroups = groups,
            monthlyGroups = monthlyGroups,
            breakdown = breakdown,
            incomeBreakdown = calculateIncomeBreakdown(snap.transactions, snap.categories),
            trendPoints = buildTrendPoints(range, snap.transactions, zone),
            weekdayTotals = buildWeekdayTotals(snap.transactions, zone),
            heatmapFirstDayOffset = firstDayOffset,
            heatmapCells = heatmapCells,
            zeroSpendDaysCount = zeroDays,
            topExpenses = items
                .filter { it.transaction.type == TransactionType.EXPENSE &&
                    it.transaction.status == com.traceledger.app.domain.model.RecordStatus.CONFIRMED }
                .sortedByDescending { it.transaction.amountCents }
                .take(5),
            accounts = snap.accounts,
            categories = snap.categories,
            totalAssetsCents = totalAssets,
            totalLiabilitiesCents = totalLiabilities,
            netWorthCents = LedgerCalculator.calculateNetWorthCents(snap.accounts),
            categoryBudgets = snap.categoryBudgets,
            categoryBudgetProgress = categoryBudgetProgress,
            merchantRules = snap.merchantRules,
            recurringBills = snap.recurringBills,
            dueRecurringBills = dueRecurring,
            monthlyFixedExpenseCents = monthlyFixed,
            biometricLockEnabled = snap.biometricLockEnabled,
            refundAutoOffsetEnabled = snap.refundAutoOffsetEnabled,
            ignoreZeroFareRides = snap.ignoreZeroFareRides
        )
    }.flowOn(Dispatchers.Default)

    // 识别进度、外观切换和撤销提示只更新界面，不重新计算分组与趋势。
    val uiState: StateFlow<LedgerUiState> = combine(analysisFlow, aiAndPrefsFlow) { report, prefs ->
        report.copy(
            themePreset = prefs.themePreset,
            darkTheme = prefs.themePreset.isDark,
            privacyMaskEnabled = prefs.privacyMask,
            screenshotAutoEnabled = prefs.screenshotAutoEnabled,
            recentCaptureAudits = prefs.captureAudits,
            aiConfig = prefs.aiConfig,
            privacyAuditLogs = prefs.privacyLogs,
            ocrUi = prefs.ocrUi,
            billImportUi = prefs.billImportUi,
            undoBanner = prefs.undoBanner
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LedgerUiState(
            biometricLockEnabled = themePresetStore.biometricLockEnabled.value,
            ignoreZeroFareRides = themePresetStore.ignoreZeroFareRides.value
        )
    )

    fun setPeriodMode(mode: BillPeriodMode) {
        periodMode.value = mode
    }

    fun shiftPeriod(delta: Long) {
        val current = anchorDate.value
        anchorDate.value = when (periodMode.value) {
            BillPeriodMode.WEEK -> current.plusWeeks(delta)
            BillPeriodMode.MONTH -> current.plusMonths(delta)
            BillPeriodMode.YEAR -> current.plusYears(delta)
        }
    }

    fun jumpToCurrentPeriod() {
        anchorDate.value = LocalDate.now(zone)
    }

    fun jumpToMonth(yearMonth: YearMonth) {
        periodMode.value = BillPeriodMode.MONTH
        anchorDate.value = yearMonth.atDay(1)
    }

    fun setScreenshotAutoEnabled(enabled: Boolean) {
        screenshotAutoObserver.setEnabled(enabled)
    }

    fun onMediaPermissionGranted() {
        screenshotAutoObserver.startIfPermitted()
    }

    fun shouldShowStartupPermissions(): Boolean = themePresetStore.shouldShowStartupPermissions()

    fun markStartupPermissionsPrompted() {
        themePresetStore.markStartupPermissionsPrompted()
    }

    fun setThemePreset(preset: TraceThemePreset) {
        themePresetStore.select(preset)
    }

    fun setDarkTheme(dark: Boolean) {
        themePresetStore.select(if (dark) TraceThemePreset.GRAPHITE_QUERY else TraceThemePreset.NATIVE_GLASS)
    }

    fun togglePrivacyMask() {
        privacyMask.value = !privacyMask.value
    }

    fun updateAiConfig(newConfig: AiPrivacyConfig) {
        runCatching {
            aiConfigStore.update(newConfig.copy(aiCaptureFallbackEnabled = newConfig.aiCaptureFallbackEnabled &&
                newConfig.privacyMode == com.traceledger.app.domain.privacy.PrivacyMode.L2_PII_MASK))
        }.onFailure { showUndoBanner("密钥未保存，请检查设备密钥库", null) }
    }

    fun updateMonthlyBudgetLimit(limitCents: Long) {
        if (limitCents <= 0L) return
        val prevMonthlyBudget = when (uiState.value.periodMode) {
            BillPeriodMode.WEEK -> uiState.value.summary.budgetLimitCents * 4L
            BillPeriodMode.MONTH -> uiState.value.summary.budgetLimitCents
            BillPeriodMode.YEAR -> uiState.value.summary.budgetLimitCents / 12L
        }.coerceAtLeast(100L)

        viewModelScope.launch {
            repository.updateMonthlyBudget(limitCents)
            showUndoBanner(
                message = "月度预算已更新为 ¥${com.traceledger.app.core.common.MoneyFormatter.formatUnsigned(limitCents)}",
                undoAction = { repository.updateMonthlyBudget(prevMonthlyBudget) }
            )
        }
    }

    suspend fun searchTransactions(criteria: SearchFilterCriteria): List<TransactionItem> {
        return withContext(Dispatchers.IO) {
            val range = LedgerRange(criteria.minimum, criteria.maximum)
            if (range.error != null) return@withContext emptyList()
            val all = visibleTransactionsSnapshot()
            val catMap = repository.getCategoriesSnapshot().associateBy { it.id }
            val accMap = repository.getAccountsSnapshot().associateBy { it.id }
            val q = criteria.query.trim().lowercase()
            val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

            val filtered = all.filter { tx ->
                if (!range.accepts(tx.amountCents)) return@filter false
                if (criteria.confirmed != null &&
                    criteria.confirmed != (tx.status == com.traceledger.app.domain.model.RecordStatus.CONFIRMED)) return@filter false
                val txDate = Instant.ofEpochMilli(tx.occurredAt).atZone(zone).toLocalDate()
                val matchStart = criteria.startDate == null || !txDate.isBefore(criteria.startDate)
                val matchEnd = criteria.endDate == null || !txDate.isAfter(criteria.endDate)
                val matchType = criteria.type == null || tx.type == criteria.type
                val matchCategory = criteria.categoryId == null || tx.categoryId == criteria.categoryId
                val txTags = tx.tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val matchTag = criteria.tag.isNullOrBlank() || txTags.any { it.equals(criteria.tag, ignoreCase = true) }
                val matchAmount = when (criteria.amountFilter) {
                    SearchAmountFilter.ALL -> true
                    SearchAmountFilter.ZERO_DEDUCT -> tx.amountCents == 0L
                    SearchAmountFilter.OVER_50 -> tx.amountCents >= 5_000L
                    SearchAmountFilter.OVER_200 -> tx.amountCents >= 20_000L
                }
                val catName = catMap[tx.categoryId]?.name.orEmpty().lowercase()
                val accName = accMap[tx.accountId]?.name.orEmpty().lowercase()
                val dateText = txDate.format(dateFormatter)
                val matchQuery = q.isEmpty() ||
                    tx.merchant.lowercase().contains(q) ||
                    tx.note.lowercase().contains(q) ||
                    tx.tagsCsv.lowercase().contains(q) ||
                    catName.contains(q) ||
                    accName.contains(q) ||
                    dateText.contains(q)
                matchStart && matchEnd && matchType && matchCategory && matchTag && matchAmount && matchQuery
            }

            val sorted = filtered.sortedWith(criteria.sortOrder.comparator())

            sorted.map { tx ->
                val cat = catMap[tx.categoryId]
                val acc = accMap[tx.accountId]
                TransactionItem(
                    transaction = tx,
                    categoryName = cat?.name ?: "其他",
                    categoryIconKey = cat?.iconKey ?: "shopping",
                    accountName = acc?.name ?: "默认账户",
                    traceCount = 1
                )
            }
        }
    }

    fun observeTransaction(id: Long): Flow<Transaction?> = repository.observeTransactionById(id)
    fun observeTraces(id: Long): Flow<List<CaptureTrace>> = repository.observeTracesByTransaction(id)
    fun observeAccountTransactions(accountId: Long): Flow<List<Transaction>> =
        combine(repository.observeTransactionsByAccount(accountId), themePresetStore.ignoreZeroFareRides) { rows, enabled ->
            ZeroFareRideRule(enabled).visible(rows, repository::captureTraces)
        }

    private suspend fun visibleTransactionsSnapshot(): List<Transaction> {
        val rows = repository.getAllTransactionsSnapshot()
        return ZeroFareRideRule(themePresetStore.ignoreZeroFareRides.value).visible(rows, repository::captureTraces)
    }

    suspend fun getRecentExpenseCandidates(): List<Transaction> = withContext(Dispatchers.IO) {
        visibleTransactionsSnapshot()
            .filter { it.type == TransactionType.EXPENSE }
            .sortedByDescending { it.occurredAt }
            .take(30)
    }

    fun addManualTransaction(
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        accountId: Long,
        targetAccountId: Long?,
        merchant: String,
        note: String,
        occurredAt: Long = System.currentTimeMillis(),
        tagsCsv: String = ""
    ) {
        if (amountCents <= 0L) return
        viewModelScope.launch {
            val cleanMerchant = merchant.trim().ifEmpty {
                uiState.value.categories.firstOrNull { it.id == categoryId }?.name ?: "日常记账"
            }
            if (type == TransactionType.REFUND && themePresetStore.refundAutoOffsetEnabled.value) {
                val matchedOrig = RefundOffsetEngine.findBestOriginalExpense(
                    refundAmountCents = amountCents,
                    refundMerchant = cleanMerchant,
                    refundOccurredAt = occurredAt,
                    candidates = repository.getAllTransactionsSnapshot().filter { it.accountId == accountId && it.affectsBalance }
                )
                if (matchedOrig != null) {
                    val snap = repository.applyRefundOffsetOnExisting(matchedOrig.id, amountCents)
                    if (snap != null) {
                        anchorDate.value = Instant.ofEpochMilli(matchedOrig.occurredAt).atZone(zone).toLocalDate()
                        showUndoBanner(
                            message = "已用退款抵消「${matchedOrig.merchant}」",
                            undoAction = { repository.restoreRefundOffsetSnapshot(snap) }
                        )
                        return@launch
                    }
                }
            }
            val insertedId = repository.recordTransaction(
                transaction = Transaction(
                    amountCents = amountCents,
                    type = type,
                    categoryId = categoryId,
                    accountId = accountId,
                    targetAccountId = targetAccountId,
                    merchant = cleanMerchant,
                    note = note.trim(),
                    tagsCsv = tagsCsv.trim(),
                    occurredAt = occurredAt,
                    sourceChannel = CaptureChannel.MANUAL
                ),
                initialTrace = CaptureTrace(
                    transactionId = 0L,
                    channel = CaptureChannel.MANUAL,
                    packageName = "com.traceledger.app",
                    sanitizedSnippet = "手动记账录入",
                    capturedAt = occurredAt,
                    ruleId = "manual_entry"
                )
            )
            anchorDate.value = Instant.ofEpochMilli(occurredAt).atZone(zone).toLocalDate()
            showUndoBanner(
                message = "已记入「$cleanMerchant」¥${com.traceledger.app.core.common.MoneyFormatter.formatUnsigned(amountCents)}",
                undoAction = { repository.deleteTransaction(insertedId) }
            )
        }
    }

    /**
     * 自然语言一句记多笔（解析并批量原子写入 Room，支持一键撤销）。
     */
    fun recordNaturalLanguageInput(sentence: String): Int {
        val drafts = nlpParser.parseMultiple(sentence)
        if (drafts.isEmpty()) return 0
        viewModelScope.launch {
            val insertedIds = persistParsedDrafts(drafts)
            if (insertedIds.isNotEmpty()) {
                showUndoBanner(
                    message = "已智能拆分并记入 ${insertedIds.size} 笔账单",
                    undoAction = {
                        insertedIds.forEach { id -> repository.deleteTransaction(id) }
                    }
                )
            }
        }
        return drafts.size
    }

    /** 手动选图与系统分享共用离线识别入口，识别成功只发出待核对草稿。 */
    fun processScreenshotOcr(context: Context, imageUri: Uri) {
        val current = ocrUiState.value
        if (current.ocrProcessing || current.review != null) return
        val appContext = context.applicationContext
        ocrUiState.value = OcrUiState(ocrProcessing = true, ocrStatusBanner = "正在离线识别支付截图…")
        viewModelScope.launch {
            val next = try {
                val draft = withContext(Dispatchers.IO) {
                    ocrProcessor.recognizeFromUri(appContext, imageUri, requirePaymentFeature = false).parsedDraft
                }
                if (draft == null) {
                    OcrUiState(ocrStatusBanner = "未识别出支付金额，请换一张截图")
                } else {
                    val accounts = repository.getAccountsSnapshot()
                    val match = OcrAccountMatcher.match(draft, accounts)
                    OcrUiState(review = OcrReview(draft, match?.id, imageUri))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                OcrUiState(ocrStatusBanner = "截图识别失败，请重新选图")
            }
            if (ocrUiState.value.ocrProcessing) ocrUiState.value = next
        }
    }

    /** 取消只丢弃本次核对，不建账户，不写入流水。 */
    internal fun cancelOcrReview(review: OcrReview) {
        if (ocrUiState.value.review === review && !review.form.value.saving) {
            ocrUiState.value = OcrUiState()
        }
    }

    /** 仅提交当前会话，账户创建、分类、去重和入账统一交由捕获管线。 */
    internal fun confirmOcrReview(review: OcrReview) {
        if (ocrUiState.value.review !== review) return
        val form = review.beginSave() ?: return
        viewModelScope.launch {
            val audit = try {
                captureCoordinator.confirmOcr(
                    draft = review.draft,
                    merchant = form.merchant,
                    accountId = form.accountId,
                    createAccount = form.createAccount
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                review.saveFailed()
                return@launch
            }
            if (ocrUiState.value.review !== review) return@launch
            if (!audit.ignoredZeroFareRide) {
                anchorDate.value = Instant.ofEpochMilli(review.draft.occurredAt).atZone(zone).toLocalDate()
            }
            val banner = if (audit.ignoredZeroFareRide) "已按偏好忽略这笔骑行" else audit.outcome
            ocrUiState.value = OcrUiState(ocrStatusBanner = banner)
        }
    }

    /**
     * L4 官方账单（微信 XLSX/CSV、支付宝 CSV）读取、自动格式/编码识别与防重预览。
     */
    fun previewCsvUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            billImportUiState.value = BillImportUiState(isBusy = true, statusMessage = "正在读取并识别账单格式...")
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use(XlsxTableReader::readFile)
                        ?: throw IllegalStateException("无法读取所选文件")
                    val displayName = resolveDisplayName(context, uri)
                    repository.ensureSeedData()
                    val existingFps = repository.getExistingFingerprintsSnapshot()
                    val existingTxs = repository.getAllTransactionsSnapshot()
                    val accounts = repository.getAccountsSnapshot()
                    billCsvImporter.parseBytes(
                        bytes = bytes,
                        fileName = displayName,
                        existingFingerprints = existingFps,
                        existingTransactions = existingTxs,
                        accounts = accounts,
                        zoneId = zone
                    )
                }
            }
            if (result.isSuccess) {
                val preview = result.getOrThrow()
                val msg = if (preview.platform == BillPlatform.UNKNOWN) {
                    preview.diagnosticHint ?: "未识别出微信支付或支付宝账单表头，请确认导入的是官方导出的 .xlsx 或 .csv 文件。"
                } else {
                    "已识别为${preview.platform.displayName}，共扫描 ${preview.totalDataRows} 笔。"
                }
                billImportUiState.value = BillImportUiState(
                    isBusy = false,
                    preview = preview,
                    statusMessage = msg
                )
            } else {
                billImportUiState.value = BillImportUiState(
                    isBusy = false,
                    preview = null,
                    statusMessage = "读取账单失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    /**
     * 扫描手机收件箱历史短信，离线识别并自动与现有账单做防重与跨渠道合并匹配。
     */
    fun scanSmsHistory(context: Context, range: SmsScanRange) {
        viewModelScope.launch {
            billImportUiState.value = BillImportUiState(
                isBusy = true,
                statusMessage = "正在离线扫描${range.label}短信..."
            )
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.ensureSeedData()
                    val existingFps = repository.getExistingFingerprintsSnapshot()
                    val existingTxs = repository.getAllTransactionsSnapshot()
                    val accounts = repository.getAccountsSnapshot()
                    smsHistoryScanner.scanInbox(
                        context = context,
                        range = range,
                        existingFingerprints = existingFps,
                        existingTransactions = existingTxs,
                        accounts = accounts
                    )
                }
            }
            if (result.isSuccess) {
                val preview = result.getOrThrow()
                val msg = preview.diagnosticHint ?: "短信扫描完成，共识别 ${preview.totalDataRows} 笔动账。"
                billImportUiState.value = BillImportUiState(
                    isBusy = false,
                    preview = preview,
                    statusMessage = msg
                )
            } else {
                billImportUiState.value = BillImportUiState(
                    isBusy = false,
                    preview = null,
                    statusMessage = "扫描历史短信失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    /**
     * 确认将预览通过的官方 CSV/XLSX 或历史短信账单在单次 SQLite 事务中原子写入并执行跨渠道合并补全。
     */
    fun confirmImportBill(
        context: Context,
        previewId: Long,
        selectedRowKeys: Set<String>,
        preserveCurrentBalances: Boolean = true
    ) {
        val current = billImportUiState.value.withRidePreference(themePresetStore.ignoreZeroFareRides.value)
        val preview = current.preview ?: return
        val selected = current.selectedRows(previewId, selectedRowKeys)
        if (selected.isEmpty()) return
        val (readyToInsert, readyToMerge) = selected.partition { it.mergeTargetId == null }

        val adjustBalances = !preserveCurrentBalances
        viewModelScope.launch {
            billImportUiState.value = billImportUiState.value.copy(
                isBusy = true,
                statusMessage = "正在处理 ${readyToInsert.size} 笔新增、${readyToMerge.size} 笔合并..."
            )
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    repository.atomically {
                        repository.ensureSeedData()
                        val currentIds = repository.getExistingFingerprintsSnapshot()
                        check(selected.none { it.draft.dedupFingerprint.isNotBlank() &&
                            it.draft.dedupFingerprint in currentIds }) { "账本已更新，请重新预览" }
                        val before = repository.exportBackupPayload()
                        val byId = before.transactions.associateBy { it.id }
                        check(readyToMerge.all { row ->
                            val target = byId[row.mergeTargetId]?.toDomainModel()
                            target != null && target == row.mergeTarget
                        }) { "待合并账单已修改，请重新预览" }
                        LedgerBackupSerializer.validate(before)
                        LocalRollback(context).save(LedgerBackupSerializer.encodeJson(before))
                        val accounts = repository.getAccountsSnapshot().toMutableList()
                        val categories = repository.getCategoriesSnapshot()
                        // 官方流水保留退款单号，防止冲抵后重导再次扣减。
                        var mergedApplied = 0

                        for (row in readyToMerge) {
                            val targetId = row.mergeTargetId ?: continue
                            val draft = row.draft
                            val trace = CaptureTrace(
                                transactionId = targetId,
                                channel = draft.sourceChannel,
                                packageName = draft.sourcePackage,
                                sanitizedSnippet = draft.sanitizedSnippet,
                                capturedAt = draft.occurredAt,
                                ruleId = draft.ruleId,
                                rawEvidence = draft.rawEvidence
                            )
                            val resolvedAccId = row.mergedAccountId
                                ?: AccountResolver.resolveOrCreateAccount(draft, accounts, repository)?.id
                                ?: 1L
                            repository.enrichMergedTransaction(
                                existingTransactionId = targetId,
                                mergedMerchant = row.mergedMerchant ?: draft.merchant,
                                mergedAccountId = resolvedAccId,
                                mergedNote = row.mergedNote ?: draft.note,
                                mergedFingerprint = row.mergedFingerprint ?: draft.dedupFingerprint,
                                mergedConfidence = row.mergeConfidence,
                                appendedTrace = trace,
                                adjustBalances = adjustBalances
                            )
                            mergedApplied++
                        }

                        val batch = mutableListOf<Pair<Transaction, CaptureTrace>>()
                        for (row in readyToInsert) {
                            val draft = row.draft
                            val acc = AccountResolver.resolveOrCreateAccount(draft, accounts, repository)
                            val learnedCatId = repository.matchLearnedCategoryId(draft.merchant, draft.type)
                            val cat = learnedCatId?.let { id -> categories.firstOrNull { it.id == id } }
                                ?: resolveCategoryForDraft(draft, categories)
                            val tx = Transaction(
                                amountCents = draft.amountCents,
                                type = draft.type,
                                categoryId = cat?.id ?: 4L,
                                accountId = acc?.id ?: 1L,
                                merchant = draft.merchant,
                                note = draft.note,
                                occurredAt = draft.occurredAt,
                                sourceChannel = draft.sourceChannel,
                                dedupFingerprint = draft.dedupFingerprint,
                                mergeConfidence = 1.0f,
                                affectsBalance = adjustBalances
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
                            batch += (tx to trace)
                        }
                        val batchInserted = repository.importTransactionsBatch(batch, adjustBalances = adjustBalances)
                        batchInserted to mergedApplied
                    }
                }
            }
            val (importedCount, mergedCount) = result.getOrElse {
                billImportUiState.value = BillImportUiState(statusMessage = "本次导入已回滚，请重新选择文件预览")
                return@launch
            }

            // 跳转账单锚定日期到导入/合并记录最新一笔，返回首页立即可看
            selected.maxOfOrNull { it.draft.occurredAt }?.let { newestMs ->
                anchorDate.value = Instant.ofEpochMilli(newestMs).atZone(zone).toLocalDate()
            }

            val balanceHint = if (preserveCurrentBalances) "当前账户余额未改动" else "已同步重算账户余额"
            val rideHint = if (current.ignoredZeroFareRideCount > 0) "、忽略 ${current.ignoredZeroFareRideCount} 笔零元骑行" else ""
            billImportUiState.value = BillImportUiState(
                isBusy = false,
                preview = null,
                statusMessage = "完成${preview.platform.displayName}：新增 $importedCount 笔、合并补全 $mergedCount 笔、跳过 ${preview.duplicateCount()} 笔重复$rideHint（$balanceHint）"
            )
        }
    }

    /**
     * 对历史短信扫描阶段未能靠本地规则命中的疑难短信，按需批量送入 L3 脱敏云端 AI 兜底解析。
     */
    fun runAiAssistOnUnmatchedSms() {
        val currentPreview = billImportUiState.value.preview ?: return
        if (aiConfigStore.config.value.privacyMode != com.traceledger.app.domain.privacy.PrivacyMode.L2_PII_MASK) {
            billImportUiState.value = billImportUiState.value.copy(statusMessage = "请先在「我的 → 识别与隐私」中长按允许单笔脱敏识别")
            return
        }
        val candidates = currentPreview.unmatchedCandidateEvents
        if (candidates.isEmpty()) return
        if (!aiConfigStore.config.value.isRemoteConfigured) {
            billImportUiState.value = billImportUiState.value.copy(
                statusMessage = "请先在「我的 → 识别与隐私 → 服务商设置」中填写并保存接口信息"
            )
            return
        }

        viewModelScope.launch {
            billImportUiState.value = billImportUiState.value.copy(
                isBusy = true,
                statusMessage = "正在脱敏并解析 ${candidates.size} 条疑难短信..."
            )
            val newRows = withContext(Dispatchers.IO) {
                val existingFps = repository.getExistingFingerprintsSnapshot().toMutableSet()
                currentPreview.rows.mapNotNull { it.draft.dedupFingerprint.takeIf(String::isNotBlank) }
                    .forEach { existingFps.add(it) }
                val existingTxs = repository.getAllTransactionsSnapshot()
                val accounts = repository.getAccountsSnapshot()
                val usedTargets = currentPreview.rows.mapNotNull { it.mergeTargetId }.toMutableSet()

                val added = mutableListOf<ImportedBillRow>()
                for (ev in candidates) {
                    val parsed = aiClient.parseUnmatchedCapture(ev, requireAutoFallbackToggle = false) ?: continue
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(ev.combinedText.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
                    val fp = "sms_ai:${ev.timestamp}_$digest"
                    val draft = parsed.copy(dedupFingerprint = fp)
                    val baseRow = ImportedBillRow(draft = draft, rawOrderId = fp, needsReview = true)
                    val availableExisting = existingTxs.filter { it.id !in usedTargets }
                    val marked = when (
                        val decision = crossChannelDeduplicator.matchForImport(
                            draft = draft,
                            existingTransactions = availableExisting,
                            accounts = accounts,
                            existingFingerprints = existingFps
                        )
                    ) {
                        is ImportMatchDecision.ExactDuplicate ->
                            baseRow.copy(isDuplicate = true, duplicateReason = decision.reason)
                        is ImportMatchDecision.MergeIntoExisting -> {
                            usedTargets.add(decision.existingTransactionId)
                            existingFps.add(fp)
                            baseRow.copy(
                                isDuplicate = false,
                                mergeTargetId = decision.existingTransactionId,
                                mergeTarget = availableExisting.first { it.id == decision.existingTransactionId },
                                mergeTargetMerchant = decision.existingMerchant,
                                mergedMerchant = decision.mergedMerchant,
                                mergedAccountId = decision.mergedAccountId,
                                mergedNote = decision.mergedNote,
                                mergedFingerprint = decision.mergedFingerprint,
                                mergeConfidence = decision.confidence
                            )
                        }
                        ImportMatchDecision.Review -> {
                            existingFps.add(fp)
                            baseRow.copy(needsReview = true)
                        }
                        ImportMatchDecision.CreateNew -> {
                            existingFps.add(fp)
                            baseRow
                        }
                    }
                    added += marked
                }
                added
            }

            val updatedPreview = currentPreview.copy(
                rows = currentPreview.rows + newRows,
                totalDataRows = currentPreview.totalDataRows + newRows.size,
                unmatchedCandidateEvents = emptyList()
            )
            billImportUiState.value = BillImportUiState(
                isBusy = false,
                preview = updatedPreview,
                statusMessage = "AI 辅助识别完成，请核对后勾选"
            )
        }
    }

    fun clearBillImportPreview() {
        billImportUiState.value = BillImportUiState()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "bill.csv"
    }

    fun clearOcrBanner() {
        ocrUiState.value = ocrUiState.value.copy(ocrStatusBanner = null)
    }

    fun deleteTransaction(transactionId: Long) {
        viewModelScope.launch {
            val snapshot = repository.deleteTransaction(transactionId) ?: return@launch
            showUndoBanner(
                message = "已删除「${snapshot.transaction.merchant}」",
                undoAction = { repository.restoreTransactionSnapshot(snapshot) }
            )
        }
    }

    /** 修改分类时由用户选择是否学习商户。撤销时同步恢复规则，并保护后续编辑。 */
    fun updateTransactionCategory(
        transactionId: Long,
        oldCategoryId: Long,
        newCategoryId: Long,
        newCategoryName: String,
        rememberMerchant: Boolean
    ) {
        if (oldCategoryId == newCategoryId) return
        viewModelScope.launch {
            val change = repository.correctCategory(transactionId, newCategoryId, rememberMerchant)
            if (change == null) {
                showUndoBanner("账单或分类已变化，请重新选择", null)
                return@launch
            }
            showUndoBanner(
                message = if (change.learnedRule != null) "已设为「$newCategoryName」并记住该商户"
                    else "仅此笔改为「$newCategoryName」",
                undoAction = { check(repository.undoCategoryCorrection(change)) }
            )
        }
    }

    fun updateTransactionFull(updated: Transaction) {
        viewModelScope.launch {
            val previous = repository.updateTransactionFull(updated) ?: return@launch
            anchorDate.value = Instant.ofEpochMilli(updated.occurredAt).atZone(zone).toLocalDate()
            showUndoBanner(
                message = "已更新「${updated.merchant}」",
                undoAction = { repository.updateTransactionFull(previous) }
            )
        }
    }

    fun linkRefundToTransaction(refundTxId: Long, originalTxId: Long?) {
        viewModelScope.launch {
            repository.linkRefundToTransaction(refundTxId, originalTxId)
            showUndoBanner(
                message = if (originalTxId != null) "已关联原消费" else "已解除原单关联",
                undoAction = null,
                durationMs = 2_400L
            )
        }
    }

    fun offsetRefundAgainstOriginal(
        refundTxId: Long,
        refundAmountCents: Long,
        originalTxId: Long,
        onCompleted: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val snap = repository.applyRefundOffsetOnExisting(
                originalTxId = originalTxId,
                refundAmountCents = refundAmountCents,
                existingRefundTxId = refundTxId
            ) ?: run {
                showUndoBanner("无法抵消，请核对退款金额、关联和入账账户", undoAction = null)
                return@launch
            }
            onCompleted()
            showUndoBanner(
                message = "已抵消「${snap.originalTransaction.merchant}」不另留退款记录",
                undoAction = { repository.restoreRefundOffsetSnapshot(snap) }
            )
        }
    }

    /** 只更新设备偏好，历史账单随展示流刷新。 */
    fun setIgnoreZeroFareRides(enabled: Boolean) {
        themePresetStore.setIgnoreZeroFareRides(enabled)
    }

    fun setRefundAutoOffsetEnabled(enabled: Boolean) {
        themePresetStore.setRefundAutoOffsetEnabled(enabled)
        showUndoBanner(
            message = if (enabled) "已开启退款自动抵消原账单" else "已关闭退款自动抵消",
            undoAction = null,
            durationMs = 2_400L
        )
    }

    fun saveAccount(account: Account) {
        if (account.name.isBlank()) return
        viewModelScope.launch {
            val isNew = account.id <= 0L
            repository.upsertAccount(account.copy(name = account.name.trim()))
            showUndoBanner(
                message = if (isNew) "已添加账户「${account.name.trim()}」" else "已更新账户「${account.name.trim()}」",
                undoAction = null,
                durationMs = 2_400L
            )
        }
    }

    fun calibrateAccountBalance(accountId: Long, accountName: String, targetBalanceCents: Long) {
        viewModelScope.launch {
            val prevBalance = repository.calibrateAccountBalance(accountId, targetBalanceCents) ?: return@launch
            showUndoBanner(
                message = "「$accountName」余额已校准为 ¥${com.traceledger.app.core.common.MoneyFormatter.formatUnsigned(kotlin.math.abs(targetBalanceCents))}",
                undoAction = { repository.calibrateAccountBalance(accountId, prevBalance) }
            )
        }
    }

    fun archiveAccount(accountId: Long, accountName: String) {
        if (uiState.value.accounts.size <= 1) {
            showUndoBanner(message = "至少保留一个可用账户", undoAction = null, durationMs = 2_400L)
            return
        }
        viewModelScope.launch {
            repository.archiveAccount(accountId)
            showUndoBanner(message = "已归档账户「$accountName」", undoAction = null, durationMs = 2_400L)
        }
    }

    fun setCategoryBudget(categoryId: Long, categoryName: String, limitCents: Long) {
        if (limitCents <= 0L) return
        viewModelScope.launch {
            repository.setCategoryBudget(categoryId, limitCents)
            showUndoBanner(
                message = "已设定「$categoryName」月预算 ¥${com.traceledger.app.core.common.MoneyFormatter.formatUnsigned(limitCents)}",
                undoAction = { repository.clearCategoryBudget(categoryId) }
            )
        }
    }

    fun clearCategoryBudget(categoryId: Long, categoryName: String) {
        viewModelScope.launch {
            repository.clearCategoryBudget(categoryId)
            showUndoBanner(message = "已清除「$categoryName」分类预算", undoAction = null, durationMs = 2_400L)
        }
    }

    fun addCustomCategory(name: String, type: TransactionType, iconKey: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            repository.addCustomCategory(clean, type, iconKey)
            showUndoBanner(message = "已添加分类「$clean」", undoAction = null, durationMs = 2_400L)
        }
    }

    fun renameCategory(categoryId: Long, name: String, iconKey: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            repository.renameCategory(categoryId, clean, iconKey)
            showUndoBanner(message = "已更新分类「$clean」", undoAction = null, durationMs = 2_400L)
        }
    }

    fun deleteCustomCategory(category: Category) {
        if (category.isSystem) return
        val fallbackId = uiState.value.categories
            .firstOrNull { it.id != category.id && it.type == category.type }?.id
            ?: uiState.value.categories.firstOrNull { it.id != category.id }?.id
            ?: 4L
        viewModelScope.launch {
            repository.deleteCustomCategory(category.id, fallbackId)
            showUndoBanner(message = "已删除分类「${category.name}」", undoAction = null, durationMs = 2_400L)
        }
    }

    fun deleteMerchantRule(rule: MerchantRule) {
        viewModelScope.launch {
            repository.deleteMerchantRule(rule.id)
            showUndoBanner(message = "已删除「${rule.merchantKeyword}」自动规则", undoAction = null, durationMs = 2_400L)
        }
    }

    fun saveRecurringBill(bill: RecurringBill) {
        if (bill.name.isBlank() || bill.amountCents <= 0L) return
        viewModelScope.launch {
            repository.upsertRecurringBill(bill.copy(name = bill.name.trim(), dayOfMonth = bill.dayOfMonth.coerceIn(1, 31)))
            showUndoBanner(message = "已保存周期账单「${bill.name.trim()}」", undoAction = null, durationMs = 2_400L)
        }
    }

    fun setRecurringBillEnabled(billId: Long, enabled: Boolean) {
        viewModelScope.launch {
            repository.setRecurringBillEnabled(billId, enabled)
        }
    }

    fun deleteRecurringBill(bill: RecurringBill) {
        viewModelScope.launch {
            repository.deleteRecurringBill(bill.id)
            showUndoBanner(message = "已移除周期账单「${bill.name}」", undoAction = null, durationMs = 2_400L)
        }
    }

    fun postRecurringBillNow(billId: Long) {
        val bill = uiState.value.recurringBills.firstOrNull { it.id == billId } ?: return
        val ym = YearMonth.now(zone).toString()
        viewModelScope.launch {
            val prevYm = bill.lastPostedYm
            val txId = repository.postRecurringBillNow(billId, ym) ?: return@launch
            anchorDate.value = LocalDate.now(zone)
            showUndoBanner(
                message = "已入账「${bill.name}」¥${com.traceledger.app.core.common.MoneyFormatter.formatUnsigned(bill.amountCents)}",
                undoAction = {
                    repository.deleteTransaction(txId)
                    repository.upsertRecurringBill(bill.copy(lastPostedYm = prevYm))
                }
            )
        }
    }

    fun setBiometricLockEnabled(enabled: Boolean) {
        themePresetStore.setBiometricLockEnabled(enabled)
        showUndoBanner(
            message = if (enabled) "已开启指纹 / 锁屏验证" else "已关闭应用隐私锁",
            undoAction = null,
            durationMs = 2_400L
        )
    }

    fun exportCsvToUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            val res = runCatching {
                val (txs, accounts, cats) = withContext(Dispatchers.IO) {
                    Triple(
                        repository.getAllTransactionsSnapshot(),
                        repository.getAccountsSnapshot(),
                        repository.getCategoriesSnapshot()
                    )
                }
                val csv = LedgerBackupSerializer.exportTransactionsCsv(txs, accounts, cats, zone)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(csv.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("无法写入 CSV 文件")
                }
                txs.size
            }
            if (res.isSuccess) {
                showUndoBanner(
                    message = "已导出 ${res.getOrThrow()} 笔标准 CSV 账单",
                    undoAction = null,
                    durationMs = 3_200L
                )
            } else {
                showUndoBanner(
                    message = "导出 CSV 失败：${res.exceptionOrNull()?.message ?: "写入出错"}",
                    undoAction = null,
                    durationMs = 3_200L
                )
            }
        }
    }

    /**
     * 精准清除系统内置的演示测试样本（保留用户自己导入与手记的真实账单），支持一键撤销。
     */
    fun clearDemoTransactions() {
        viewModelScope.launch {
            themePresetStore.markDemoSeedConsumed()
            val snapshot = repository.clearDemoTransactions()
            if (snapshot.transactions.isEmpty()) {
                showUndoBanner(message = "当前没有可清除的演示测试数据", undoAction = null)
            } else {
                showUndoBanner(
                    message = "已清除 ${snapshot.transactions.size} 笔演示测试数据",
                    undoAction = { repository.restoreClearSnapshot(snapshot) }
                )
            }
        }
    }

    /**
     * 清空账本全部流水记录与证据链并回滚账户余额（不会在重启后复活演示样本），支持一键撤销。
     */
    fun clearAllTransactions() {
        viewModelScope.launch {
            themePresetStore.markDemoSeedConsumed()
            val snapshot = repository.clearAllTransactions()
            if (snapshot.transactions.isEmpty()) {
                showUndoBanner(message = "当前账本已是空的", undoAction = null)
            } else {
                showUndoBanner(
                    message = "已清空全部 ${snapshot.transactions.size} 笔账单记录",
                    undoAction = { repository.restoreClearSnapshot(snapshot) }
                )
            }
        }
    }

    /**
     * 手动添加标准演示体验数据（含双通道合并证据链），方便答辩演示与随时清除/撤销。
     */
    fun injectDemoTransactions() {
        viewModelScope.launch {
            val ids = repository.injectDemoTransactions()
            if (ids.isEmpty()) {
                showUndoBanner("已有演示样本，清除后可重新添加", undoAction = null)
                return@launch
            }
            anchorDate.value = LocalDate.now(zone)
            showUndoBanner(
                message = "已添加 ${ids.size} 笔样本，可在洞察页查看聚类",
                undoAction = {
                    repository.atomically { ids.forEach { id -> repository.deleteTransaction(id) } }
                }
            )
        }
    }

    fun triggerUndo() {
        val action = pendingUndoOperation ?: return
        pendingUndoOperation = null
        undoAutoDismissJob?.cancel()
        undoBannerState.value = null
        viewModelScope.launch {
            val message = runCatching { action() }.fold(
                onSuccess = { "已撤销刚才的操作" },
                onFailure = { "账本已变化，未覆盖后续修改" }
            )
            showUndoBanner(message = message, undoAction = null, durationMs = 2_400L)
        }
    }

    fun dismissUndoBanner() {
        undoAutoDismissJob?.cancel()
        pendingUndoOperation = null
        undoBannerState.value = null
    }

    private fun showUndoBanner(
        message: String,
        undoAction: (suspend () -> Unit)?,
        durationMs: Long = 6_000L
    ) {
        undoAutoDismissJob?.cancel()
        pendingUndoOperation = undoAction
        val currentId = ++undoSeq
        undoBannerState.value = UndoBannerState(
            id = currentId,
            message = message,
            canUndo = undoAction != null
        )
        undoAutoDismissJob = viewModelScope.launch {
            delay(durationMs)
            if (undoBannerState.value?.id == currentId) {
                pendingUndoOperation = null
                undoBannerState.value = null
            }
        }
    }

    fun simulateCaptureEvent(
        channel: CaptureChannel,
        sourcePackage: String,
        title: String,
        content: String,
        showOverlay: Boolean = true
    ) {
        viewModelScope.launch {
            captureCoordinator.processEvent(
                event = RawCaptureEvent(
                    channel = channel,
                    sourcePackage = sourcePackage,
                    title = title,
                    content = content,
                    timestamp = System.currentTimeMillis()
                ),
                showOverlay = showOverlay
            )
        }
    }

    private suspend fun persistParsedDrafts(drafts: List<ParsedDraft>): List<Long> {
        repository.ensureSeedData(allowDemoTransactions = false)
        val accounts = repository.getAccountsSnapshot().toMutableList()
        val categories = repository.getCategoriesSnapshot()
        val ids = mutableListOf<Long>()

        for (draft in drafts) {
            val acc = AccountResolver.resolveOrCreateAccount(draft, accounts, repository)
            val learnedCatId = repository.matchLearnedCategoryId(draft.merchant, draft.type)
            val cat = learnedCatId?.let { id -> categories.firstOrNull { it.id == id } }
                ?: resolveCategoryForDraft(draft, categories)

            val id = repository.recordTransaction(
                transaction = Transaction(
                    amountCents = draft.amountCents,
                    type = draft.type,
                    categoryId = cat?.id ?: 4L,
                    accountId = acc?.id ?: 1L,
                    merchant = draft.merchant,
                    note = draft.note,
                    occurredAt = draft.occurredAt,
                    sourceChannel = draft.sourceChannel,
                    dedupFingerprint = draft.dedupFingerprint
                ),
                initialTrace = CaptureTrace(
                    transactionId = 0L,
                    channel = draft.sourceChannel,
                    packageName = draft.sourcePackage,
                    sanitizedSnippet = draft.sanitizedSnippet,
                    capturedAt = draft.occurredAt,
                    ruleId = draft.ruleId,
                    rawEvidence = draft.rawEvidence
                )
            )
            ids += id
        }
        return ids
    }

    private fun resolveCategoryForDraft(draft: ParsedDraft, categories: List<Category>): Category? =
        categories.firstOrNull { it.name == draft.suggestedCategoryName && it.type == draft.type }
            ?: categories.firstOrNull { it.name == draft.suggestedCategoryName }
            ?: categories.firstOrNull { it.type == draft.type }
            ?: categories.firstOrNull()

    private data class PeriodRange(
        val mode: BillPeriodMode,
        val anchorDate: LocalDate,
        val startDate: LocalDate,
        val endDate: LocalDate,
        val startMillis: Long,
        val endMillis: Long,
        val label: String,
        val remainingDays: Int
    )

    private data class CoreExtra(
        val categoryBudgets: List<Budget>,
        val merchantRules: List<MerchantRule>,
        val recurringBills: List<RecurringBill>,
        val biometricLock: Boolean,
        val refundAutoOffset: Boolean
    )

    private data class CoreSnapshot(
        val range: PeriodRange,
        val transactions: List<Transaction>,
        val prevTransactions: List<Transaction>,
        val accounts: List<Account>,
        val categories: List<Category>,
        val traceCounts: Map<Long, Int>,
        val budgetLimit: Long,
        val categoryBudgets: List<Budget> = emptyList(),
        val merchantRules: List<MerchantRule> = emptyList(),
        val recurringBills: List<RecurringBill> = emptyList(),
        val biometricLockEnabled: Boolean = false,
        val refundAutoOffsetEnabled: Boolean = false,
        val ignoreZeroFareRides: Boolean = false
    )

    private data class ExtraStates(
        val privacyLogs: List<PrivacyAuditRecord>,
        val ocrUi: OcrUiState,
        val billImportUi: BillImportUiState,
        val screenshotAutoEnabled: Boolean,
        val undoBanner: UndoBannerState?
    )

    private data class AiAndPrefs(
        val themePreset: TraceThemePreset,
        val privacyMask: Boolean,
        val captureAudits: List<CaptureAuditEntry>,
        val aiConfig: AiPrivacyConfig,
        val privacyLogs: List<PrivacyAuditRecord>,
        val ocrUi: OcrUiState,
        val billImportUi: BillImportUiState,
        val screenshotAutoEnabled: Boolean,
        val undoBanner: UndoBannerState?
    )

    companion object {
        private val ShortMd = DateTimeFormatter.ofPattern("M/d")

        private fun computePeriodRange(mode: BillPeriodMode, anchor: LocalDate, zone: ZoneId): PeriodRange {
            val today = LocalDate.now(zone)
            val (start, end, label) = when (mode) {
                BillPeriodMode.WEEK -> {
                    val mon = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    val sun = mon.plusDays(6)
                    Triple(mon, sun, "${mon.format(ShortMd)} - ${sun.format(ShortMd)}")
                }
                BillPeriodMode.MONTH -> {
                    val ym = YearMonth.from(anchor)
                    Triple(ym.atDay(1), ym.atEndOfMonth(), "${ym.year}年${ym.monthValue}月")
                }
                BillPeriodMode.YEAR -> {
                    val s = LocalDate.of(anchor.year, 1, 1)
                    val e = LocalDate.of(anchor.year, 12, 31)
                    Triple(s, e, "${anchor.year}年")
                }
            }

            val startMs = start.atStartOfDay(zone).toInstant().toEpochMilli()
            val endMs = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
            val remainingDays = when {
                today.isBefore(start) -> (end.toEpochDay() - start.toEpochDay() + 1).toInt().coerceAtLeast(1)
                today.isAfter(end) -> 1
                else -> (end.toEpochDay() - today.toEpochDay() + 1).toInt().coerceAtLeast(1)
            }
            return PeriodRange(mode, anchor, start, end, startMs, endMs, label, remainingDays)
        }

        private fun computePreviousRange(current: PeriodRange, zone: ZoneId): PeriodRange {
            val prevAnchor = when (current.mode) {
                BillPeriodMode.WEEK -> current.anchorDate.minusWeeks(1)
                BillPeriodMode.MONTH -> current.anchorDate.minusMonths(1)
                BillPeriodMode.YEAR -> current.anchorDate.minusYears(1)
            }
            return computePeriodRange(current.mode, prevAnchor, zone)
        }

        private fun calculateIncomeBreakdown(
            transactions: List<Transaction>,
            categories: List<Category>
        ): List<CategoryBreakdown> {
            val incomes = transactions.filter { it.type == TransactionType.INCOME }
            val total = incomes.sumOf { it.amountCents }
            if (total <= 0L) return emptyList()
            val catMap = categories.associateBy { it.id }
            return incomes
                .groupBy { it.categoryId }
                .entries
                .map { (catId, list) ->
                    val sum = list.sumOf { it.amountCents }
                    val cat = catMap[catId]
                    CategoryBreakdown(
                        categoryId = catId,
                        categoryName = cat?.name ?: "收入",
                        iconKey = cat?.iconKey ?: "income",
                        totalCents = sum,
                        ratio = sum.toFloat() / total.toFloat()
                    )
                }
                .sortedByDescending { it.totalCents }
        }

        private fun buildWeekdayTotals(transactions: List<Transaction>, zone: ZoneId): List<Long> {
            val buckets = LongArray(7)
            for (tx in transactions) {
                if (tx.type != TransactionType.EXPENSE) continue
                val idx = (Instant.ofEpochMilli(tx.occurredAt).atZone(zone).toLocalDate().dayOfWeek.value - 1).coerceIn(0, 6)
                buckets[idx] += tx.amountCents
            }
            return buckets.toList()
        }

        private fun buildTrendPoints(
            range: PeriodRange,
            transactions: List<Transaction>,
            zone: ZoneId
        ): List<TrendBarPoint> {
            return when (range.mode) {
                BillPeriodMode.WEEK -> {
                    val labels = listOf("一", "二", "三", "四", "五", "六", "日")
                    val expBuckets = LongArray(7)
                    val incBuckets = LongArray(7)
                    for (tx in transactions) {
                        val idx = (Instant.ofEpochMilli(tx.occurredAt).atZone(zone).toLocalDate().dayOfWeek.value - 1).coerceIn(0, 6)
                        when (tx.type) {
                            TransactionType.EXPENSE -> expBuckets[idx] += tx.amountCents
                            TransactionType.INCOME -> incBuckets[idx] += tx.amountCents
                            else -> Unit
                        }
                    }
                    labels.mapIndexed { i, lb -> TrendBarPoint(lb, expBuckets[i], incBuckets[i]) }
                }
                BillPeriodMode.MONTH -> {
                    val labels = listOf("第1周", "第2周", "第3周", "第4周", "月末")
                    val expBuckets = LongArray(5)
                    val incBuckets = LongArray(5)
                    for (tx in transactions) {
                        val day = Instant.ofEpochMilli(tx.occurredAt).atZone(zone).toLocalDate().dayOfMonth
                        val idx = ((day - 1) / 7).coerceIn(0, 4)
                        when (tx.type) {
                            TransactionType.EXPENSE -> expBuckets[idx] += tx.amountCents
                            TransactionType.INCOME -> incBuckets[idx] += tx.amountCents
                            else -> Unit
                        }
                    }
                    labels.mapIndexed { i, lb -> TrendBarPoint(lb, expBuckets[i], incBuckets[i]) }
                }
                BillPeriodMode.YEAR -> {
                    val expBuckets = LongArray(12)
                    val incBuckets = LongArray(12)
                    for (tx in transactions) {
                        val m = (Instant.ofEpochMilli(tx.occurredAt).atZone(zone).toLocalDate().monthValue - 1).coerceIn(0, 11)
                        when (tx.type) {
                            TransactionType.EXPENSE -> expBuckets[m] += tx.amountCents
                            TransactionType.INCOME -> incBuckets[m] += tx.amountCents
                            else -> Unit
                        }
                    }
                    (1..12).map { m -> TrendBarPoint("${m}月", expBuckets[m - 1], incBuckets[m - 1]) }
                }
            }
        }

        /**
         * 生成锚定月份的真实星期对齐消费热力日历（含当日笔数与最大商户名）。
         */
        private fun buildMonthlyHeatmap(
            anchor: LocalDate,
            transactions: List<Transaction>,
            zone: ZoneId
        ): Triple<Int, List<HeatmapDayCell>, Int> {
            val ym = YearMonth.from(anchor)
            val days = ym.lengthOfMonth()
            val firstDayOffset = (ym.atDay(1).dayOfWeek.value - 1).coerceIn(0, 6)
            val dailySums = LongArray(days + 1)
            val dailyCounts = IntArray(days + 1)
            val dailyTopTx = arrayOfNulls<Transaction>(days + 1)

            for (tx in transactions) {
                if (tx.type != TransactionType.EXPENSE) continue
                val d = Instant.ofEpochMilli(tx.occurredAt).atZone(zone).toLocalDate()
                if (d.year == ym.year && d.monthValue == ym.monthValue) {
                    val dom = d.dayOfMonth
                    dailySums[dom] += tx.amountCents
                    dailyCounts[dom]++
                    val prevTop = dailyTopTx[dom]
                    if (prevTop == null || tx.amountCents > prevTop.amountCents) {
                        dailyTopTx[dom] = tx
                    }
                }
            }

            val maxDay = dailySums.maxOrNull()?.coerceAtLeast(1L) ?: 1L
            val today = LocalDate.now(zone)
            val elapsedDays = if (ym == YearMonth.from(today)) today.dayOfMonth else days
            var zeroDays = 0

            val cells = (1..days).map { day ->
                val cents = dailySums[day]
                if (cents == 0L && day <= elapsedDays) zeroDays++
                val level = when {
                    cents <= 0L -> 0
                    cents * 4L <= maxDay -> 1
                    cents * 2L <= maxDay -> 2
                    cents * 4L <= maxDay * 3L -> 3
                    else -> 4
                }
                HeatmapDayCell(
                    dayOfMonth = day,
                    expenseCents = cents,
                    intensityLevel = level,
                    txCount = dailyCounts[day],
                    topMerchant = dailyTopTx[day]?.merchant.orEmpty()
                )
            }
            return Triple(firstDayOffset, cells, zeroDays)
        }
    }
}

class LedgerViewModelFactory(
    private val repository: LedgerRepository,
    private val captureCoordinator: CaptureCoordinator,
    private val aiConfigStore: AiConfigStore,
    private val cloudStore: CloudStore,
    private val aiClient: PrivacyGuardedAiClient,
    private val ocrProcessor: MlKitLocalOcrProcessor,
    private val screenshotAutoObserver: ScreenshotAutoObserver,
    private val themePresetStore: ThemePresetStore,
    private val smsHistoryScanner: SmsInboxHistoryScanner = SmsInboxHistoryScanner()
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(LedgerViewModel::class.java)) {
            return LedgerViewModel(
                repository = repository,
                captureCoordinator = captureCoordinator,
                aiConfigStore = aiConfigStore,
                cloudStore = cloudStore,
                aiClient = aiClient,
                ocrProcessor = ocrProcessor,
                screenshotAutoObserver = screenshotAutoObserver,
                themePresetStore = themePresetStore,
                smsHistoryScanner = smsHistoryScanner
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
