package com.traceledger.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import android.view.WindowManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.traceledger.app.capture.permission.PermissionHealthChecker
import com.traceledger.app.capture.security.BiometricLockHelper
import com.traceledger.app.core.designsystem.FloatingTabItem
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LiquidGlassFloatingTabBar
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.MultiDetentSpringSheetContainer
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceLedgerTheme
import com.traceledger.app.core.designsystem.TraceMotion
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.UndoActionBanner
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.core.designsystem.traceThemeCanvasBackground
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import java.time.YearMonth

private enum class MainTab(val label: String, val icon: ImageVector) {
    LEDGER("账单", TraceIcons.Ledger),
    INSIGHTS("洞察", TraceIcons.Insights),
    ASSETS("资产", TraceIcons.Wallet),
    SETTINGS("我的", TraceIcons.Person)
}

private sealed interface SubRoute {
    data object None : SubRoute
    data class TransactionDetail(val id: Long, val origin: SubRoute = SubRoute.None) : SubRoute
    data object CaptureCenter : SubRoute
    data object AiPrivacySettings : SubRoute
    data object BillImport : SubRoute
    class Search(val session: SearchSession = SearchSession()) : SubRoute
    data object Cloud : SubRoute
    data object AppSettings : SubRoute
    data object LocalData : SubRoute
    data object FinanceRules : SubRoute
    data object CardWallet : SubRoute
}

/** 只在当前应用进程记住导航和搜索现场，旋转时复用，不把账单或检索内容写入 Bundle。 */
private class LedgerNavigation : androidx.lifecycle.ViewModel() {
    val tab = mutableStateOf(MainTab.LEDGER)
    val route = mutableStateOf<SubRoute>(SubRoute.None)
    val order = mutableStateOf(SearchSortOrder.NEWEST)
    val type = mutableIntStateOf(0)
    val platform = mutableIntStateOf(0)
    val months = mutableStateOf(setOf<YearMonth>())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TraceLedgerApp(
    viewModel: LedgerViewModel,
    sharedImageUri: Uri? = null,
    onConsumedSharedImage: () -> Unit = {},
    joinLink: String? = null,
    onConsumedJoin: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsState()
    val cloud by viewModel.cloud.ui.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val secure = state.biometricLockEnabled || state.privacyMaskEnabled
    DisposableEffect(context, secure) {
        val window = (context as? android.app.Activity)?.window
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { }
    }

    val navigation = androidx.lifecycle.viewmodel.compose.viewModel { LedgerNavigation() }
    var activeTab by navigation.tab
    var subRoute by navigation.route
    var showQuickEntry by remember { mutableStateOf(false) }
    val ledgerListState = rememberLazyListState()
    var ledgerOrder by navigation.order
    var ledgerFilterIndex by navigation.type
    var ledgerPlatformFilterIndex by navigation.platform
    var expandedYearMonths by navigation.months
    LaunchedEffect(state.anchorDate.year) {
        expandedYearMonths = expandedYearMonths.filterTo(mutableSetOf()) { it.year == state.anchorDate.year }
    }
    var permHealth by remember { mutableStateOf(PermissionHealthChecker.inspect(context)) }
    val notificationReady = permHealth.notificationListenerGranted
    var showSpecialPermDialog by remember { mutableStateOf(false) }
    var startupPermTriggered by remember { mutableStateOf(false) }
    var isAppLocked by remember { mutableStateOf(state.biometricLockEnabled) }
    var resumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val lockWindow = remember { com.traceledger.app.domain.privacy.LockWindow() }
    fun startDocument() = lockWindow.startDocument(android.os.SystemClock.elapsedRealtime())
    var coldLockChecked by remember { mutableStateOf(false) }
    var lastBackgroundedAt by remember { mutableLongStateOf(0L) }
    var biometricPromptError by remember { mutableStateOf<String?>(null) }

    fun triggerBiometricUnlock() {
        biometricPromptError = null
        if (!BiometricLockHelper.canAuthenticate(context)) {
            isAppLocked = true
            biometricPromptError = "当前无法验证身份，请检查系统锁屏设置后重试"
            return
        }
        BiometricLockHelper.authenticate(
            context = context,
            onSuccess = {
                isAppLocked = false
                biometricPromptError = null
            },
            onError = { err ->
                biometricPromptError = err
            }
        )
    }

    LaunchedEffect(state.biometricLockEnabled) {
        if (!coldLockChecked && state.biometricLockEnabled) {
            coldLockChecked = true
            isAppLocked = true
            triggerBiometricUnlock()
        }
    }

    val profilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        val resolver = context.applicationContext.contentResolver
        if (uri != null) viewModel.cloud.connect { requireNotNull(resolver.openInputStream(uri)) }
    }

    val invitePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        if (uri != null) {
            subRoute = SubRoute.Cloud
            val resolver = context.applicationContext.contentResolver
            viewModel.cloud.join { decodeInviteImage(resolver, uri) }
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        result.contents?.let { text ->
            subRoute = SubRoute.Cloud
            viewModel.cloud.join { text }
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startDocument()
            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("将邀请二维码放入框内").setOrientationLocked(false)
                .setBeepEnabled(false).setBarcodeImageEnabled(false))
        } else {
            android.widget.Toast.makeText(context, "未开启相机，可选图或粘贴邀请链接。", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        if (uri != null) {
            viewModel.processScreenshotOcr(context, uri)
        }
    }

    val csvPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        if (uri != null) {
            viewModel.previewCsvUri(context, uri)
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        if (uri != null) {
            viewModel.maintenance.exportTo(uri)
        }
    }

    val restoreJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        if (uri != null) {
            viewModel.maintenance.open(context.applicationContext, uri)
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        lockWindow.documentReturned(android.os.SystemClock.elapsedRealtime())
        if (uri != null) {
            viewModel.exportCsvToUri(context, uri)
        }
    }

    // 等待本机凭据读取和解锁完成，避免首次启动的权限引导遮挡网页入口。
    LaunchedEffect(joinLink, isAppLocked, cloud.busy) {
        if (joinLink == null || isAppLocked || cloud.busy) return@LaunchedEffect
        startupPermTriggered = true
        showSpecialPermDialog = false
        activeTab = MainTab.SETTINGS
        subRoute = SubRoute.Cloud
        viewModel.cloud.join { joinLink }
        onConsumedJoin()
    }

    // 语音和相册权限在相应功能页按需申请。首次启动只介绍可选的自动记账设置。
    val ocrBusy = state.ocrUi.ocrProcessing || state.ocrUi.review != null
    LaunchedEffect(sharedImageUri, isAppLocked, ocrBusy) {
        if (isAppLocked) return@LaunchedEffect
        if (sharedImageUri != null) {
            // 等当前核对结束再消费下一张分享，避免覆盖尚未确认的输入。
            if (ocrBusy) return@LaunchedEffect
            startupPermTriggered = true
            showSpecialPermDialog = false
            activeTab = MainTab.LEDGER
            subRoute = SubRoute.None
            viewModel.processScreenshotOcr(context, sharedImageUri)
            onConsumedSharedImage()
            return@LaunchedEffect
        }
        if (joinLink == null && !startupPermTriggered && viewModel.shouldShowStartupPermissions()) {
            startupPermTriggered = true
            permHealth = PermissionHealthChecker.inspect(context)
            if (!permHealth.notificationListenerGranted || !permHealth.overlayGranted) {
                showSpecialPermDialog = true
            } else {
                viewModel.markStartupPermissionsPrompted()
            }
        }
    }

    // 系统手势/物理返回拦截：优先退出二级页，其次从非首页 Tab 返回「账单」首页
    BackHandler(enabled = subRoute != SubRoute.None || activeTab != MainTab.LEDGER) {
        if (subRoute != SubRoute.None) {
            subRoute = (subRoute as? SubRoute.TransactionDetail)?.origin ?: SubRoute.None
        } else if (activeTab != MainTab.LEDGER) {
            activeTab = MainTab.LEDGER
        }
    }

    DisposableEffect(lifecycleOwner, state.biometricLockEnabled) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
            if (event == Lifecycle.Event.ON_STOP) {
                lastBackgroundedAt = android.os.SystemClock.elapsedRealtime()
            } else if (event == Lifecycle.Event.ON_RESUME) {
                permHealth = PermissionHealthChecker.inspect(context)
                if (permHealth.mediaImagesGranted) {
                    viewModel.onMediaPermissionGranted()
                }
                if (showSpecialPermDialog && permHealth.notificationListenerGranted && permHealth.overlayGranted) {
                    showSpecialPermDialog = false
                    viewModel.markStartupPermissionsPrompted()
                }
                val locked = context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true
                val needsLock = lockWindow.shouldLock(lastBackgroundedAt, android.os.SystemClock.elapsedRealtime(), locked)
                lastBackgroundedAt = 0L
                if (state.biometricLockEnabled && needsLock && !isAppLocked) {
                    isAppLocked = true
                    triggerBiometricUnlock()
                }
                resumed = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    TraceLedgerTheme(preset = state.themePreset) {
        val colors = LocalTraceColors.current
        if (isAppLocked) {
            BiometricLockScreenOverlay(errorText = biometricPromptError, onRetryUnlock = { triggerBiometricUnlock() })
            return@TraceLedgerTheme
        }
        LedgerActionDialog(viewModel.maintenance, state.privacyMaskEnabled)
        val hazeState = remember { HazeState() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .traceThemeCanvasBackground(colors)
                .statusBarsPadding()
        ) {
            when (val route = subRoute) {
                is SubRoute.TransactionDetail -> {
                    TransactionDetailScreen(
                        transactionId = route.id,
                        state = state,
                        viewModel = viewModel,
                        onBack = { subRoute = route.origin },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.CaptureCenter -> {
                    CaptureCenterScreen(
                        state = state,
                        onSimulateEvent = { ch, pkg, title, content ->
                            viewModel.simulateCaptureEvent(ch, pkg, title, content)
                        },
                        onToggleScreenshotAuto = viewModel::setScreenshotAutoEnabled,
                        onMediaPermissionGranted = viewModel::onMediaPermissionGranted,
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.AiPrivacySettings -> {
                    AiPrivacySettingsScreen(
                        state = state,
                        onSaveConfig = viewModel::updateAiConfig,
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.BillImport -> {
                    BillImportScreen(
                        state = state,
                        onPickCsvFile = {
                            startDocument()
                            csvPicker.launch(
                                arrayOf(
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                    "text/csv",
                                    "text/comma-separated-values",
                                    "text/plain",
                                    "application/zip",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
                        onScanSmsHistory = { range -> viewModel.scanSmsHistory(context, range) },
                        onRunAiAssistOnSms = viewModel::runAiAssistOnUnmatchedSms,
                        onMergeExistingDuplicates = viewModel.maintenance::planMerge,
                        onConfirmImport = { previewId, selected, preserve ->
                            viewModel.confirmImportBill(context.applicationContext, previewId, selected, preserve)
                        },
                        onClearPreview = viewModel::clearBillImportPreview,
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                is SubRoute.Search -> {
                    SearchTransactionsScreen(
                        state = state,
                        viewModel = viewModel,
                        session = route.session,
                        onClickTransaction = { subRoute = SubRoute.TransactionDetail(it, route) },
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.Cloud -> CloudScreen(
                    cloud, viewModel.cloud,
                    onScan = { cameraPermission.launch(android.Manifest.permission.CAMERA) },
                    onPickInvite = { startDocument(); invitePicker.launch("image/*") },
                    onImport = {
                        startDocument()
                        profilePicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    },
                    onBack = { subRoute = SubRoute.None },
                    modifier = Modifier.navigationBarsPadding()
                )

                SubRoute.AppSettings -> {
                    AppSettingsScreen(
                        state = state,
                        onSelectThemePreset = viewModel::setThemePreset,
                        onTogglePrivacyMask = viewModel::togglePrivacyMask,
                        onToggleRefundAutoOffset = viewModel::setRefundAutoOffsetEnabled,
                        onToggleIgnoreZeroFareRides = viewModel::setIgnoreZeroFareRides,
                        onToggleBiometricLock = { enabled ->
                            if (!enabled) {
                                viewModel.setBiometricLockEnabled(false)
                            } else if (BiometricLockHelper.canAuthenticate(context)) {
                                BiometricLockHelper.authenticate(
                                    context = context,
                                    title = "验证后开启隐私锁",
                                    subtitle = "确认设备指纹或锁屏密码可用",
                                    onSuccess = {
                                        coldLockChecked = true
                                        viewModel.setBiometricLockEnabled(true)
                                    },
                                    onError = { reason ->
                                        android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                )
                            } else {
                                android.widget.Toast.makeText(context, "请先在系统设置中配置指纹或锁屏密码",
                                    android.widget.Toast.LENGTH_LONG).show()
                            }
                        },
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.LocalData -> {
                    val manager = (context.applicationContext as com.traceledger.app.TraceLedgerApplication).ledgerSync
                    val sync by manager.ui.collectAsState()
                    var hasConflict by remember(manager, sync.revision) { mutableStateOf(false) }
                    LaunchedEffect(manager, sync.revision) {
                        hasConflict = manager.hasConflictCopy()
                    }
                    LocalDataScreen(
                        onExportJsonBackup = {
                            val todayStr = java.time.LocalDate.now().toString()
                            startDocument()
                            exportJsonLauncher.launch("traceledger_backup_$todayStr.tlb")
                        },
                        onRestoreJsonBackup = {
                            startDocument()
                            restoreJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        onExportCsv = {
                            val todayStr = java.time.LocalDate.now().toString()
                            startDocument()
                            exportCsvLauncher.launch("traceledger_bills_$todayStr.csv")
                        },
                        onClearDemoData = viewModel::clearDemoTransactions,
                        onInjectDemoData = viewModel::injectDemoTransactions,
                        onClearAllTransactions = viewModel::clearAllTransactions,
                        onResetLedger = viewModel.maintenance::reset,
                        onRollback = { viewModel.maintenance.rollback(context.applicationContext) },
                        onConflictCopy = if (hasConflict) {
                            { viewModel.maintenance.previewConflict(manager) }
                        } else null,
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.CardWallet -> {
                    CardWalletScreen(
                        state = state,
                        onTogglePrivacyMask = viewModel::togglePrivacyMask,
                        onSaveAccount = viewModel::saveAccount,
                        onCalibrateBalance = viewModel::calibrateAccountBalance,
                        onArchiveAccount = viewModel::archiveAccount,
                        observeAccountTransactions = viewModel::observeAccountTransactions,
                        onClickTransaction = { subRoute = SubRoute.TransactionDetail(it) },
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.FinanceRules -> {
                    FinanceRulesScreen(
                        state = state,
                        onSetCategoryBudget = viewModel::setCategoryBudget,
                        onClearCategoryBudget = viewModel::clearCategoryBudget,
                        onSaveRecurringBill = viewModel::saveRecurringBill,
                        onToggleRecurringBill = viewModel::setRecurringBillEnabled,
                        onDeleteRecurringBill = viewModel::deleteRecurringBill,
                        onPostRecurringBillNow = viewModel::postRecurringBillNow,
                        onAddCategory = viewModel::addCustomCategory,
                        onRenameCategory = viewModel::renameCategory,
                        onDeleteCategory = viewModel::deleteCustomCategory,
                        onDeleteMerchantRule = viewModel::deleteMerchantRule,
                        onBack = { subRoute = SubRoute.None },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }

                SubRoute.None -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .haze(state = hazeState)
                    ) {
                        Crossfade(
                            modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 76.dp),
                            targetState = activeTab,
                            animationSpec = TraceMotion.appleTween(160),
                            label = "mainTabCrossfade"
                        ) { tab ->
                            when (tab) {
                                MainTab.LEDGER -> LedgerScreen(
                                    state = state,
                                    listState = ledgerListState,
                                    order = ledgerOrder,
                                    onOrderChange = { ledgerOrder = it },
                                    filterIndex = ledgerFilterIndex,
                                    onFilterIndexChange = { ledgerFilterIndex = it },
                                    platformFilterIndex = ledgerPlatformFilterIndex,
                                    onPlatformFilterIndexChange = { ledgerPlatformFilterIndex = it },
                                    expandedYearMonths = expandedYearMonths,
                                    onExpandedYearMonthsChange = { expandedYearMonths = it },
                                    onSelectPeriodMode = viewModel::setPeriodMode,
                                    onPrevPeriod = { viewModel.shiftPeriod(-1) },
                                    onNextPeriod = { viewModel.shiftPeriod(1) },
                                    onJumpToday = viewModel::jumpToCurrentPeriod,
                                    onJumpToMonth = viewModel::jumpToMonth,
                                    onTogglePrivacyMask = viewModel::togglePrivacyMask,
                                    onUpdateMonthlyBudget = viewModel::updateMonthlyBudgetLimit,
                                    onPostRecurringBill = viewModel::postRecurringBillNow,
                                    onOpenFinanceRules = { subRoute = SubRoute.FinanceRules },
                                    onOpenSearch = { subRoute = SubRoute.Search() },
                                    onOpenCaptureCenter = { subRoute = SubRoute.CaptureCenter },
                                    onOpenQuickEntry = { showQuickEntry = true },
                                    onClickTransaction = { subRoute = SubRoute.TransactionDetail(it) }
                                )
                                MainTab.INSIGHTS -> InsightsScreen(
                                    state = state,
                                    onSelectPeriodMode = viewModel::setPeriodMode,
                                    onPrevPeriod = { viewModel.shiftPeriod(-1) },
                                    onNextPeriod = { viewModel.shiftPeriod(1) },
                                    onJumpToday = viewModel::jumpToCurrentPeriod,
                                    onClickTransaction = { subRoute = SubRoute.TransactionDetail(it) },
                                )
                                MainTab.ASSETS -> AssetsScreen(
                                    state = state,
                                    onTogglePrivacyMask = viewModel::togglePrivacyMask,
                                    onOpenCardWallet = { subRoute = SubRoute.CardWallet },
                                    onSaveAccount = viewModel::saveAccount,
                                    onCalibrateBalance = viewModel::calibrateAccountBalance,
                                    onArchiveAccount = viewModel::archiveAccount,
                                    observeAccountTransactions = viewModel::observeAccountTransactions,
                                    onClickTransaction = { subRoute = SubRoute.TransactionDetail(it) }
                                )
                                MainTab.SETTINGS -> {
                                    val app = context.applicationContext as com.traceledger.app.TraceLedgerApplication
                                    val sync by app.ledgerSync.ui.collectAsState()
                                    SettingsScreen(
                                        sync = sync,
                                        onOpenLocalData = { subRoute = SubRoute.LocalData },
                                        notificationReady = notificationReady,
                                        onOpenAppSettings = { subRoute = SubRoute.AppSettings },
                                        onOpenCloud = { subRoute = SubRoute.Cloud },
                                        cloudConnected = cloud.username.isNotEmpty(),
                                        onOpenCaptureCenter = { subRoute = SubRoute.CaptureCenter },
                                        onOpenAiPrivacySettings = { subRoute = SubRoute.AiPrivacySettings },
                                        onOpenBillImport = { subRoute = SubRoute.BillImport },
                                        onOpenFinanceRules = { subRoute = SubRoute.FinanceRules },
                                        onPickScreenshotOcr = { startDocument(); imagePicker.launch("image/*") }
                                    )
                                }
                            }
                        }
                    }

                    // 离线 OCR 处理结果悬浮轻提示（仅在触发识别后出现，点一下关闭）
                    state.ocrUi.ocrStatusBanner?.let { banner ->
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = TraceSpacing.PageHorizontal)
                                .navigationBarsPadding()
                                .padding(bottom = 90.dp)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.surface)
                                .border(TraceSpacing.HairlineWidth, colors.accentTeal, RoundedCornerShape(14.dp))
                                .applePressable { viewModel.clearOcrBanner() }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = banner,
                                style = TraceTypography.metaCaption,
                                color = colors.inkPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "知道了",
                                style = TraceTypography.sectionLabel,
                                color = colors.accentTeal,
                                modifier = Modifier.padding(start = 10.dp)
                            )
                        }
                    }

                    // 动效 #5：液态玻璃悬浮胶囊底栏（已去除右下角重复 `+` 圆钮）
                    LiquidGlassFloatingTabBar(
                        items = MainTab.entries.map { FloatingTabItem(it.label, it.icon) },
                        selectedIndex = activeTab.ordinal,
                        hazeState = hazeState,
                        onSelect = { idx -> activeTab = MainTab.entries[idx] },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                    )
                }
            }

            // 全局即时撤销提示条（L1 位于液态底栏正上方，L2 贴近底部安全区）
            val undoBottomPadding = if (subRoute == SubRoute.None) 88.dp else 18.dp
            AnimatedVisibility(
                visible = state.undoBanner != null,
                enter = slideInVertically(TraceMotion.appleTween(220)) { it / 2 } + fadeIn(TraceMotion.appleTween(180)),
                exit = slideOutVertically(TraceMotion.appleTween(180)) { it / 2 } + fadeOut(TraceMotion.appleTween(140)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = TraceSpacing.PageHorizontal)
                    .padding(bottom = undoBottomPadding)
            ) {
                state.undoBanner?.let { banner ->
                    UndoActionBanner(
                        message = banner.message,
                        canUndo = banner.canUndo,
                        onUndo = viewModel::triggerUndo,
                        onDismiss = viewModel::dismissUndoBanner
                    )
                }
            }
        }

        if (showQuickEntry) {
            ModalBottomSheet(
                onDismissRequest = { showQuickEntry = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                shape = RoundedCornerShape(topStart = TraceSpacing.SheetRadius, topEnd = TraceSpacing.SheetRadius),
                containerColor = colors.surface,
                // 保留系统底部安全区，避免三键导航遮住保存按钮。
                dragHandle = null
            ) {
                // 动效 #6：多档位弹簧吸附底部抽屉容器
                MultiDetentSpringSheetContainer(
                    onDismiss = { showQuickEntry = false }
                ) {
                    QuickEntrySheetContent(
                        state = state,
                        onSave = { cents, type, catId, accId, targetId, merchant, note, occurredAt, tagsCsv ->
                            viewModel.addManualTransaction(cents, type, catId, accId, targetId, merchant, note, occurredAt, tagsCsv)
                        },
                        onSaveNaturalLanguage = viewModel::recordNaturalLanguageInput,
                        onPickScreenshotOcr = { startDocument(); imagePicker.launch("image/*") },
                        onDismiss = { showQuickEntry = false }
                    )
                }
            }
        }

        if (resumed) {
            state.ocrUi.review?.let { review ->
                OcrReviewDialog(
                    review = review,
                    accounts = state.accounts,
                    masked = state.privacyMaskEnabled,
                    onConfirm = { viewModel.confirmOcrReview(review) },
                    onCancel = { viewModel.cancelOcrReview(review) }
                )
            }
        }

        if (showSpecialPermDialog && !ocrBusy) {
            StartupPermissionDialog(
                notificationGranted = permHealth.notificationListenerGranted,
                overlayGranted = permHealth.overlayGranted,
                onOpenNotificationSettings = { PermissionHealthChecker.openNotificationListenerSettings(context) },
                onOpenOverlaySettings = { PermissionHealthChecker.openOverlaySettings(context) },
                onDismiss = {
                    showSpecialPermDialog = false
                    viewModel.markStartupPermissionsPrompted()
                }
            )
        }

    }
}

@Composable
private fun BiometricLockScreenOverlay(
    errorText: String?,
    onRetryUnlock: () -> Unit
) {
    val colors = LocalTraceColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.surface)
                    .border(TraceSpacing.HairlineWidth, colors.hairline, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = TraceIcons.ShieldCheck,
                    contentDescription = "隐私锁定",
                    tint = colors.accentTeal,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = "TraceLedger 已锁定",
                style = TraceTypography.titleLarge,
                color = colors.inkPrimary
            )
            errorText?.let {
                Text(
                    text = it,
                    style = TraceTypography.metaCaption,
                    color = colors.warningRed
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.primaryCtaBg)
                    .applePressable(enableHaptic = true, onClick = onRetryUnlock)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "验证身份解锁",
                    style = TraceTypography.sectionLabel,
                    color = colors.primaryCtaText
                )
            }
        }
    }
}

/**
 * 首次启动系统特殊权限直达弹窗（Android 系统安全机制要求通知监听与悬浮窗由用户在系统页切换，
 * 本弹窗把两项直达开关集中到首屏，避免去设置页翻找；开启返回后自动消隐）。
 */
@Composable
private fun StartupPermissionDialog(
    notificationGranted: Boolean,
    overlayGranted: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalTraceColors.current
    Dialog(onDismissRequest = onDismiss) {
        GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "自动记账权限",
                        style = TraceTypography.titleMedium,
                        color = colors.inkPrimary
                    )
                    Text(
                        text = "按需开启以下权限，也可以稍后在监听设置中开启。手动记账无需授权。",
                        style = TraceTypography.metaCaption,
                        color = colors.inkSecondary
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.background)
                ) {
                    StartupPermRow(
                        title = "支付通知监听",
                        subtitle = "捕获微信 / 支付宝 / 银行动账通知",
                        granted = notificationGranted,
                        onOpen = onOpenNotificationSettings
                    )
                    InsetDivider(startIndent = 14.dp, endIndent = 14.dp)
                    StartupPermRow(
                        title = "快捷确认悬浮窗",
                        subtitle = "记账后弹出确认浮层",
                        granted = overlayGranted,
                        onOpen = onOpenOverlaySettings
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enableHaptic = true, onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "稍后",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enableHaptic = true) {
                                if (!notificationGranted) {
                                    onOpenNotificationSettings()
                                } else if (!overlayGranted) {
                                    onOpenOverlaySettings()
                                } else {
                                    onDismiss()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (notificationGranted && overlayGranted) "已完成" else "去开启",
                            style = TraceTypography.sectionLabel,
                            color = colors.primaryCtaText,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StartupPermRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onOpen: () -> Unit
) {
    val colors = LocalTraceColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .applePressable(enabled = !granted, enableHaptic = true, onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = TraceTypography.bodyPrimary,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = TraceTypography.metaCaption,
                color = colors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (granted) colors.incomeGreen else colors.warnAmber)
            )
            Text(
                text = if (granted) "已开启" else "去开启",
                style = TraceTypography.sectionLabel,
                color = if (granted) colors.incomeGreen else colors.accentTeal,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
