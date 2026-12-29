package com.traceledger.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.traceledger.app.capture.voice.VoiceSpeechController
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.AppleSegmentedControl
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.NebulaLiquidOrb
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.model.TransactionType
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.sin

/**
 * L3 极速记账模态面板（完整融合 Stringers `fluid-keypad-morph-sheet` 60fps 物理参数）：
 * - 面板切换「键盘记账 / 一句记多笔」与收支类型采用 `spring(0.80f, 157.9f)` 流态高度形变；
 * - 金额数字逐位弹簧弹入/退格收缩（`dampingRatio = 0.68f, stiffness = 204f`，入场缩放 `0.55 → 1`）；
 * - 无效输入/零金额保存触发 380ms 3 周期阻尼正弦摇晃（`sin(t * 6π) * 9dp * (1 - t)`）；
 * - 流态键盘按键：按下瞬缩至 `0.86f`（`stiffness = 3260f`）+ 高光晕 `0.8 → 1`，松手微弹（`dampingRatio = 0.55f, stiffness = 246.7f`）。
 */
@Composable
fun QuickEntrySheetContent(
    state: LedgerUiState,
    onSave: (
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        accountId: Long,
        targetAccountId: Long?,
        merchant: String,
        note: String,
        occurredAt: Long,
        tagsCsv: String
    ) -> Unit,
    onSaveNaturalLanguage: (String) -> Int,
    onPickScreenshotOcr: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalTraceColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var entryModeIndex by remember { mutableIntStateOf(0) } // 0: 键盘记账, 1: 一句记多笔
    var nlpInput by remember { mutableStateOf("") }
    var nlpFeedback by remember { mutableStateOf<String?>(null) }
    var voiceListening by remember { mutableStateOf(false) }

    val speechController = remember(context) {
        VoiceSpeechController(
            context = context,
            onListeningChanged = { voiceListening = it },
            onAudioLevel = { },
            onPartialText = { if (it.isNotBlank()) nlpInput = it },
            onFinalText = { if (it.isNotBlank()) nlpInput = it },
            onStatusMessage = { msg ->
                if (!voiceListening && msg.contains("权限")) {
                    nlpFeedback = msg
                }
            }
        )
    }

    DisposableEffect(speechController) {
        onDispose { speechController.stopListening() }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            speechController.startListening()
        } else {
            nlpFeedback = "未授予麦克风权限"
        }
    }

    fun toggleVoiceEntry() {
        if (voiceListening) {
            speechController.stopListening()
            return
        }
        val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (ok) {
            nlpFeedback = null
            speechController.startListening()
        } else {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    var typeIndex by remember { mutableIntStateOf(0) }
    val selectedType = when (typeIndex) {
        0 -> TransactionType.EXPENSE
        1 -> TransactionType.INCOME
        else -> TransactionType.TRANSFER
    }

    val filteredCats = remember(state.categories, selectedType) {
        val list = state.categories.filter { it.type == selectedType }
        list.ifEmpty { state.categories }
    }
    var selectedCatId by remember(filteredCats) {
        mutableStateOf(filteredCats.firstOrNull()?.id ?: 1L)
    }
    var selectedAccountIndex by remember { mutableIntStateOf(0) }
    var targetAccountIndex by remember { mutableIntStateOf(1) }
    var dayOffset by remember { mutableIntStateOf(0) } // 0=今天, 1=昨天, 2=前天
    var selectedTags by remember { mutableStateOf(setOf<String>()) }
    var amountInput by remember { mutableStateOf("0") }
    var merchantInput by remember { mutableStateOf("") }

    // Stringers fluid-keypad-morph-sheet 无效输入 380ms 阻尼正弦摇晃
    val shakeProgress = remember { Animatable(1f) }
    fun triggerInvalidShake() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            shakeProgress.snapTo(0f)
            shakeProgress.animateTo(1f, tween(380, easing = LinearEasing))
        }
    }

    val shakeOffsetPx = if (shakeProgress.value < 1f) {
        val st = shakeProgress.value
        val dpShift = sin(st * PI * 6.0).toFloat() * 9f * (1f - st)
        with(density) { dpShift.dp.toPx() }
    } else 0f

    // 金额超长自动微缩防溢出（rowScale: response 0.42, damping 0.80 -> stiffness 223.8f）
    val targetAmountScale = when {
        amountInput.length <= 7 -> 1f
        amountInput.length == 8 -> 0.90f
        amountInput.length == 9 -> 0.82f
        else -> 0.74f
    }
    val amountRowScale by animateFloatAsState(
        targetValue = targetAmountScale,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 223.8f),
        label = "fluidAmountScale"
    )

    val selectedAccount = state.accounts.getOrNull(selectedAccountIndex) ?: state.accounts.firstOrNull()
    val resolvedTargetIndex = remember(selectedAccountIndex, targetAccountIndex, state.accounts.size) {
        if (state.accounts.size <= 1) 0
        else if (targetAccountIndex % state.accounts.size == selectedAccountIndex % state.accounts.size) {
            (selectedAccountIndex + 1) % state.accounts.size
        } else {
            targetAccountIndex % state.accounts.size
        }
    }
    val targetAccount = if (selectedType == TransactionType.TRANSFER && state.accounts.size > 1) {
        state.accounts.getOrNull(resolvedTargetIndex)
    } else null

    // 流态高度形变容器（opening spring: response 0.50, damping 0.80 -> stiffness 157.9f）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .animateContentSize(animationSpec = spring(dampingRatio = 0.80f, stiffness = 157.9f))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = TraceSpacing.PageHorizontal, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 顶部入口切换：键盘记账 / 一句记多笔 + 离线 OCR 选图按钮
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppleSegmentedControl(
                options = listOf("键盘记账", "一句记多笔"),
                selectedIndex = entryModeIndex,
                onSelect = { entryModeIndex = it },
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "截图OCR",
                style = TraceTypography.sectionLabel,
                color = colors.accentTeal,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentSoft)
                    .applePressable(enableHaptic = true) {
                        onDismiss()
                        onPickScreenshotOcr()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }

        if (entryModeIndex == 1) {
            // 自然语言一句记多笔模式（支持语音转文字 + 星云液态光球语义反馈）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    NebulaLiquidOrb(active = nlpInput.isNotBlank() || voiceListening, size = 20.dp)
                    Text(
                        text = "一句话记多笔",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary
                    )
                }
                Text(
                    text = if (voiceListening) "停止说话" else "语音输入",
                    style = TraceTypography.sectionLabel,
                    color = if (voiceListening) colors.warningRed else colors.accentTeal,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (voiceListening) colors.warningRed.copy(alpha = 0.14f) else colors.accentSoft)
                        .applePressable(enableHaptic = true, onClick = { toggleVoiceEntry() })
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
            OutlinedTextField(
                value = nlpInput,
                onValueChange = {
                    nlpInput = it
                    nlpFeedback = null
                },
                placeholder = {
                    Text(
                        text = "如：午餐 28，咖啡 16",
                        style = TraceTypography.metaCaption,
                        color = colors.inkMuted
                    )
                },
                minLines = 3,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accentTeal,
                    unfocusedBorderColor = colors.hairline,
                    focusedTextColor = colors.inkPrimary,
                    unfocusedTextColor = colors.inkPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
            nlpFeedback?.let {
                Text(text = it, style = TraceTypography.metaCaption, color = colors.warningRed)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.primaryCtaBg)
                    .applePressable(enableHaptic = true) {
                        val count = onSaveNaturalLanguage(nlpInput)
                        if (count > 0) {
                            onDismiss()
                        } else {
                            nlpFeedback = "未识别出有效金额，请输入如「午餐18.5元，地铁4块」"
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "智能拆分并入账",
                    style = TraceTypography.bodyPrimary,
                    color = colors.primaryCtaText,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        } else {
            // 流态极速键盘记账模式
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppleSegmentedControl(
                    options = listOf("支出", "收入", "转账"),
                    selectedIndex = typeIndex,
                    onSelect = { typeIndex = it },
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = selectedAccount?.name ?: "默认账户",
                    style = TraceTypography.sectionLabel,
                    color = colors.accentTeal,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentSoft)
                        .applePressable(enableHaptic = true) {
                            if (state.accounts.isNotEmpty()) {
                                selectedAccountIndex = (selectedAccountIndex + 1) % state.accounts.size
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                )
                if (targetAccount != null) {
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "→ ${targetAccount.name}",
                        style = TraceTypography.sectionLabel,
                        color = colors.incomeGreen,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.incomeGreen.copy(alpha = 0.14f))
                            .applePressable(enableHaptic = true) {
                                if (state.accounts.size > 1) {
                                    var next = (resolvedTargetIndex + 1) % state.accounts.size
                                    if (next == selectedAccountIndex % state.accounts.size) {
                                        next = (next + 1) % state.accounts.size
                                    }
                                    targetAccountIndex = next
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            // 补记日期 + 快捷标签行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val dayLabel = when (dayOffset) {
                    0 -> "今天"
                    1 -> "昨天"
                    else -> "前天"
                }
                Text(
                    text = dayLabel,
                    style = TraceTypography.metaCaption,
                    color = if (dayOffset > 0) colors.accentTeal else colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (dayOffset > 0) colors.accentSoft else colors.surfaceSub)
                        .border(TraceSpacing.HairlineWidth, colors.hairline, RoundedCornerShape(8.dp))
                        .applePressable(enableHaptic = true) { dayOffset = (dayOffset + 1) % 3 }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
                listOf("待报销", "请客", "旅行").forEach { tag ->
                    val active = tag in selectedTags
                    Text(
                        text = "#$tag",
                        style = TraceTypography.metaCaption,
                        color = if (active) colors.accentTeal else colors.inkMuted,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) colors.accentSoft else colors.surfaceSub)
                            .applePressable(enableHaptic = true) {
                                selectedTags = if (active) selectedTags - tag else selectedTags + tag
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
            }

            // 流态金额逐位弹入区（含阻尼正弦错误摇晃与自动缩放）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = if (targetAccount != null) "转入 ${targetAccount.name}" else {
                        filteredCats.firstOrNull { it.id == selectedCatId }?.name ?: "分类"
                    },
                    style = TraceTypography.metaCaption,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 10.dp, bottom = 4.dp)
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.graphicsLayer {
                        translationX = shakeOffsetPx
                        scaleX = amountRowScale
                        scaleY = amountRowScale
                    }
                ) {
                    Text(
                        text = "¥",
                        style = TraceTypography.displayAmountFraction,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(bottom = 3.dp, end = 3.dp)
                    )
                    FluidAmountDigitsRow(
                        text = amountInput,
                        color = if (selectedType == TransactionType.INCOME) colors.incomeGreen else colors.inkPrimary
                    )
                }
            }

            OutlinedTextField(
                value = merchantInput,
                onValueChange = { merchantInput = it },
                placeholder = {
                    Text("输入商户或备注（可选）", style = TraceTypography.metaCaption, color = colors.inkMuted)
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accentTeal,
                    unfocusedBorderColor = colors.hairline,
                    focusedTextColor = colors.inkPrimary,
                    unfocusedTextColor = colors.inkPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )

            if (selectedType != TransactionType.TRANSFER) {
                val rows = filteredCats.take(8).chunked(4)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { rowCats ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowCats.forEach { cat ->
                                val active = cat.id == selectedCatId
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .applePressable(enableHaptic = true) { selectedCatId = cat.id },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(RoundedCornerShape(13.dp))
                                            .background(if (active) colors.primaryCtaBg else colors.surfaceSub),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = TraceIcons.forCategoryKey(cat.iconKey),
                                            contentDescription = cat.name,
                                            tint = if (active) colors.primaryCtaText else colors.inkPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Text(
                                        text = cat.name,
                                        style = TraceTypography.metaCaption,
                                        color = if (active) colors.inkPrimary else colors.inkSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            repeat(4 - rowCats.size) { Spacer(modifier = Modifier.weight(1f)) }
                        }
                    }
                }
            }

            // 流态数字键盘（按下瞬缩 0.86f + 高光晕 + 弹性松手）
            val padRows = listOf(
                listOf("1", "2", "3", "DEL"),
                listOf("4", "5", "6", "C"),
                listOf("7", "8", "9", "."),
                listOf("0", "00", "SAVE")
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                padRows.forEach { rowKeys ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowKeys.forEach { key ->
                            val isSave = key == "SAVE"
                            val weight = if (isSave) 2f else 1f
                            FluidKeypadButton(
                                key = key,
                                isSave = isSave,
                                modifier = Modifier.weight(weight),
                                onPress = {
                                    when (key) {
                                        "DEL" -> amountInput = if (amountInput.length > 1) amountInput.dropLast(1) else "0"
                                        "C" -> amountInput = "0"
                                        "." -> {
                                            if (amountInput.contains(".")) {
                                                triggerInvalidShake()
                                            } else {
                                                amountInput += "."
                                            }
                                        }
                                        "SAVE" -> {
                                            val cents = MoneyFormatter.parseYuanToCents(amountInput)
                                            if (cents != null && cents > 0L && selectedAccount != null) {
                                                val zone = ZoneId.systemDefault()
                                                val occurredAtMs = if (dayOffset == 0) {
                                                    System.currentTimeMillis()
                                                } else {
                                                    LocalDate.now(zone)
                                                        .minusDays(dayOffset.toLong())
                                                        .atTime(LocalTime.now(zone))
                                                        .atZone(zone)
                                                        .toInstant()
                                                        .toEpochMilli()
                                                }
                                                onSave(
                                                    cents,
                                                    selectedType,
                                                    selectedCatId,
                                                    selectedAccount.id,
                                                    targetAccount?.id,
                                                    merchantInput,
                                                    "",
                                                    occurredAtMs,
                                                    selectedTags.joinToString(",")
                                                )
                                                onDismiss()
                                            } else {
                                                triggerInvalidShake()
                                            }
                                        }
                                        else -> {
                                            val next = if (amountInput == "0") {
                                                if (key == "00") "0" else key
                                            } else {
                                                amountInput + key
                                            }
                                            val parts = next.split(".")
                                            if (next.length <= 10 && (parts.size < 2 || parts[1].length <= 2)) {
                                                amountInput = next
                                            } else {
                                                triggerInvalidShake()
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/**
 * 金额逐位流态入场/退格动画（保留 `fluid-keypad-morph-sheet` 的 `g.a = (0.44, 0.68)` 弹性参数）。
 */
@Composable
private fun FluidAmountDigitsRow(
    text: String,
    color: Color
) {
    Row(verticalAlignment = Alignment.Bottom) {
        text.forEachIndexed { idx, ch ->
            AnimatedContent(
                targetState = ch,
                transitionSpec = {
                    val enter = slideInVertically(
                        animationSpec = spring(dampingRatio = 0.68f, stiffness = 204f),
                        initialOffsetY = { it / 2 }
                    ) + scaleIn(
                        animationSpec = spring(dampingRatio = 0.68f, stiffness = 204f),
                        initialScale = 0.58f
                    ) + fadeIn(tween(140))

                    val exit = slideOutVertically(
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = 224f),
                        targetOffsetY = { -it / 2 }
                    ) + scaleOut(
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = 224f),
                        targetScale = 0.60f
                    ) + fadeOut(tween(110))
                    ContentTransform(enter, exit)
                },
                label = "fluidDigit_$idx"
            ) { targetChar ->
                Text(
                    text = targetChar.toString(),
                    style = TraceTypography.displayAmount,
                    color = color,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * 流态数字键盘按键（严格移植 `fluid-keypad-morph-sheet` 的按下 `0.86f / response=0.11` 与松手 `damping=0.55 / response=0.40`）。
 */
@Composable
private fun FluidKeypadButton(
    key: String,
    isSave: Boolean,
    modifier: Modifier = Modifier,
    onPress: () -> Unit
) {
    val colors = LocalTraceColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val pressProgress = remember { Animatable(0f) }

    // response=0.11 -> stiffness≈3260f (damping=1f)；release response=0.40, damping=0.55 -> stiffness≈246.7f
    val pressDownSpring = remember { spring<Float>(dampingRatio = 1f, stiffness = 3260f) }
    val releaseSpring = remember {
        if (isSave) spring<Float>(dampingRatio = 0.60f, stiffness = 438.6f)
        else spring<Float>(dampingRatio = 0.55f, stiffness = 246.7f)
    }

    val q = pressProgress.value
    val keyScale = 1f - 0.14f * q // lerp(1, 0.86, q)
    val glowScale = 0.80f + 0.20f * q
    val glowAlpha = 0.13f * q.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .height(48.dp)
            .graphicsLayer {
                scaleX = keyScale
                scaleY = keyScale
            }
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSave) colors.primaryCtaBg else colors.surfaceSub)
            .pointerInput(key, onPress) {
                detectTapGestures(
                    onPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val downJob = scope.launch { pressProgress.animateTo(1f, pressDownSpring) }
                        val released = tryAwaitRelease()
                        downJob.cancel()
                        scope.launch { pressProgress.animateTo(0f, releaseSpring) }
                        if (released) {
                            onPress()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // 按压高光反馈晕层（highlight pill）
        if (glowAlpha > 0.005f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        scaleX = glowScale
                        scaleY = glowScale
                    }
                    .background(
                        if (isSave) Color.White.copy(alpha = glowAlpha * 1.4f)
                        else colors.inkPrimary.copy(alpha = glowAlpha)
                    )
            )
        }

        if (key == "DEL") {
            Icon(
                imageVector = TraceIcons.Backspace,
                contentDescription = "删除",
                tint = colors.inkPrimary,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Text(
                text = if (isSave) "保存入账" else key,
                style = if (isSave) TraceTypography.bodyPrimary else TraceTypography.titleMedium,
                color = if (isSave) colors.primaryCtaText else colors.inkPrimary,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
