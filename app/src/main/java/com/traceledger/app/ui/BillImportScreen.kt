package com.traceledger.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.traceledger.app.capture.sms.SmsScanRange
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.traceSwitchColors
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.domain.importer.BillPlatform
import com.traceledger.app.domain.model.TransactionType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val ImportRowDateFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * L2 专项下钻页：官方账单 (.xlsx/.csv) 导入、手机历史银行短信扫描导入与跨渠道智能去重合并。
 */
@Composable
fun BillImportScreen(
    state: LedgerUiState,
    onPickCsvFile: () -> Unit,
    onScanSmsHistory: (SmsScanRange) -> Unit,
    onRunAiAssistOnSms: () -> Unit,
    onMergeExistingDuplicates: () -> Unit,
    onConfirmImport: (
        previewId: Long,
        selectedRowKeys: Set<String>,
        preserveCurrentBalances: Boolean
    ) -> Unit,
    onClearPreview: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    val context = LocalContext.current
    val importUi = state.billImportUi
    val preview = importUi.preview

    var includeNeutralTransfers by remember { mutableStateOf(true) }
    var includeYieldIncomes by remember { mutableStateOf(false) }
    var preserveCurrentBalances by remember { mutableStateOf(true) }
    var selectedSmsRange by remember { mutableStateOf(SmsScanRange.DAYS_90) }
    // 按预览批次记住用户勾选。追加的 AI 候选默认待核对，不重置之前逐笔确认的选择。
    var overrides by remember(preview?.previewId) { mutableStateOf(emptyMap<String, Boolean>()) }
    val excludedRowKeys = remember(preview, overrides) {
        preview?.rows.orEmpty().mapNotNull { row ->
            val key = row.selectionKey()
            key.takeIf { !(overrides[key] ?: !row.needsReview) }
        }.toSet()
    }
    var expandedEvidenceKeys by remember(preview?.previewId) { mutableStateOf(emptySet<String>()) }

    val smsPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onScanSmsHistory(selectedSmsRange)
        } else {
            Toast.makeText(context, "未授予读取短信权限，无法扫描收件箱历史记录", Toast.LENGTH_LONG).show()
        }
    }

    DetailPage("账单与短信导入", onBack, modifier) {

        // 文件选择卡片
        item {
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "微信与支付宝账单",
                        style = TraceTypography.bodyPrimary,
                        color = colors.inkPrimary
                    )
                    Text(
                        text = "支持微信 XLSX、CSV 和支付宝 CSV。自动跳过相同单号，合并同笔支付的通知和短信。",
                        style = TraceTypography.metaCaption,
                        color = colors.inkSecondary
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primaryCtaBg)
                            .applePressable(enabled = !importUi.isBusy, enableHaptic = true, onClick = onPickCsvFile),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (importUi.isBusy) "正在处理..." else "选择账单文件",
                            style = TraceTypography.sectionLabel,
                            color = colors.primaryCtaText
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceSub)
                                .applePressable(enableHaptic = true) {
                                    val schemeIntent = Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("alipays://platformapi/startapp?appId=20000003")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    val ok = runCatching { context.startActivity(schemeIntent) }.isSuccess
                                    if (!ok) {
                                        val launch = context.packageManager.getLaunchIntentForPackage("com.eg.android.AlipayGphone")
                                            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        if (launch != null) {
                                            runCatching { context.startActivity(launch) }
                                        } else {
                                            Toast.makeText(context, "未检测到支付宝客户端", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "打开支付宝账单",
                                style = TraceTypography.metaCaption,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surfaceSub)
                                .applePressable(enableHaptic = true) {
                                    val launch = context.packageManager.getLaunchIntentForPackage("com.tencent.mm")
                                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    if (launch != null) {
                                        Toast.makeText(
                                            context,
                                            "路径：我 → 服务 → 钱包 → 账单 → 常见问题 → 下载账单",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        runCatching { context.startActivity(launch) }
                                    } else {
                                        Toast.makeText(context, "未检测到微信客户端", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "打开微信账单",
                                style = TraceTypography.metaCaption,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    importUi.statusMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = TraceTypography.metaCaption,
                            color = colors.accentTeal
                        )
                    }
                }
            }
        }

        // 历史银行短信离线扫描导入卡片
        item {
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "银行短信",
                        style = TraceTypography.bodyPrimary,
                        color = colors.inkPrimary
                    )
                    Text(
                        text = "在本机扫描所选时段的交易短信，匹配已有账单并补充卡尾号和商户。",
                        style = TraceTypography.metaCaption,
                        color = colors.inkSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SmsScanRange.entries.forEach { range ->
                            val selected = selectedSmsRange == range
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) colors.accentSoft else colors.surfaceSub)
                                    .applePressable(enableHaptic = true) { selectedSmsRange = range },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = range.label,
                                    style = TraceTypography.metaCaption,
                                    color = if (selected) colors.accentTeal else colors.inkSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceSub)
                            .applePressable(enabled = !importUi.isBusy, enableHaptic = true) {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.READ_SMS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    onScanSmsHistory(selectedSmsRange)
                                } else {
                                    smsPermLauncher.launch(Manifest.permission.READ_SMS)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "扫描${selectedSmsRange.label}短信",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkPrimary
                        )
                    }
                }
            }
        }

        // 存量跨渠道重复账单整理卡片
        item {
            GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .applePressable(enabled = !importUi.isBusy, enableHaptic = true, onClick = onMergeExistingDuplicates)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "合并重复账单",
                            style = TraceTypography.bodyPrimary,
                            color = colors.inkPrimary
                        )
                        Text(
                            text = "检查来自通知、短信和文件的重复记录",
                            style = TraceTypography.metaCaption,
                            color = colors.inkSecondary
                        )
                    }
                    Text(
                        text = "预览合并",
                        style = TraceTypography.sectionLabel,
                        color = colors.accentTeal,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // 解析预览与防重/合并报告
        if (preview != null) {
            val readyRows = preview.filterReadyToImport(includeNeutralTransfers, includeYieldIncomes, excludedRowKeys)
            val mergeRows = preview.filterReadyToMerge(includeNeutralTransfers, includeYieldIncomes, excludedRowKeys)
            val allCandidateRows = preview.filterReadyToImport(includeNeutralTransfers, includeYieldIncomes) +
                preview.filterReadyToMerge(includeNeutralTransfers, includeYieldIncomes)
            val dupCount = preview.duplicateCount()
            val neutralCount = preview.neutralTransferCount()
            val yieldCount = preview.yieldIncomeCount()
            val actionableRows = readyRows + mergeRows

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "导入预览 · ${preview.platform.displayName}",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkSecondary
                        )
                        Text(
                            text = "清除",
                            style = TraceTypography.sectionLabel,
                            color = colors.inkSecondary,
                            modifier = Modifier.applePressable(onClick = onClearPreview)
                        )
                    }

                    GroupedSurfaceCard(radius = TraceSpacing.PanelRadius) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PreviewStatRow("来源", preview.fileName)
                            val reviewCount = allCandidateRows.count { it.needsReview }
                            if (reviewCount > 0) PreviewStatRow("待核对 · 勾选后单独记账", "$reviewCount 笔", highlight = true)
                            PreviewStatRow("本次将新增入账", "${readyRows.size} 笔", highlight = readyRows.isNotEmpty())
                            PreviewStatRow("跨渠道合并补全（不累加）", "${mergeRows.size} 笔", highlight = mergeRows.isNotEmpty())
                            PreviewStatRow("完全重复已跳过", "$dupCount 笔")
                            if (importUi.ignoredZeroFareRideCount > 0) {
                                PreviewStatRow("已忽略零元骑行", "${importUi.ignoredZeroFareRideCount} 笔")
                            }
                            if (preview.skippedClosedCount > 0) {
                                PreviewStatRow("已过滤未付款「交易关闭」单", "${preview.skippedClosedCount} 笔")
                            }
                        }

                        InsetDivider(startIndent = 16.dp)
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text("仅补历史流水，不改动当前账户余额", style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                    Text("防止历史旧账单把当前校准好的余额冲乱", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                }
                                Switch(
                                    checked = preserveCurrentBalances,
                                    onCheckedChange = { preserveCurrentBalances = it },
                                    colors = traceSwitchColors()
                                )
                            }

                            if (neutralCount > 0) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text("导入中性资金划转 ($neutralCount 笔)", style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                        Text("基金买入/零钱通转入/还花呗，记为转账不计入消费", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                    }
                                    Switch(
                                        checked = includeNeutralTransfers,
                                        onCheckedChange = { includeNeutralTransfers = it },
                                        colors = traceSwitchColors()
                                    )
                                }
                            }
                            if (yieldCount > 0) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text("导入余额宝每日收益 ($yieldCount 笔)", style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
                                        Text("默认关闭以免小额收益刷屏日常流水", style = TraceTypography.metaCaption, color = colors.inkSecondary)
                                    }
                                    Switch(
                                        checked = includeYieldIncomes,
                                        onCheckedChange = { includeYieldIncomes = it },
                                        colors = traceSwitchColors()
                                    )
                                }
                            }
                        }

                        if (preview.unmatchedCandidateEvents.isNotEmpty()) {
                            InsetDivider(startIndent = 16.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .applePressable(enabled = !importUi.isBusy, enableHaptic = true, onClick = onRunAiAssistOnSms)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "发现 ${preview.unmatchedCandidateEvents.size} 条疑难短信未命中规则",
                                    style = TraceTypography.metaCaption,
                                    color = colors.inkSecondary,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Text(
                                    text = "AI 脱敏解析",
                                    style = TraceTypography.sectionLabel,
                                    color = colors.accentTeal,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        if (preview.platform != BillPlatform.UNKNOWN) {
                            InsetDivider(startIndent = 16.dp)
                            Text(
                                "导入前将更新本机加密副本，可在设置中恢复上一次操作前的账本。",
                                style = TraceTypography.metaCaption,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
                            )
                            Box(
                                modifier = Modifier.padding(16.dp)
                            ) {
                                val canSubmit = actionableRows.isNotEmpty() && !importUi.isBusy
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (actionableRows.isNotEmpty()) colors.accentTeal else colors.surfaceSub)
                                        .applePressable(
                                            enabled = canSubmit,
                                            enableHaptic = true
                                        ) {
                                            onConfirmImport(
                                                preview.previewId,
                                                actionableRows.mapTo(mutableSetOf()) { it.selectionKey() },
                                                preserveCurrentBalances
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    val btnLabel = when {
                                        actionableRows.isEmpty() && allCandidateRows.isNotEmpty() -> "请勾选需要导入的记录"
                                        actionableRows.isEmpty() -> "无可导入记录"
                                        mergeRows.isEmpty() -> "确认导入 ${readyRows.size} 笔账单"
                                        readyRows.isEmpty() -> "确认合并补全 ${mergeRows.size} 笔账单"
                                        else -> "确认导入 ${readyRows.size} 笔 · 合并 ${mergeRows.size} 笔"
                                    }
                                    Text(
                                        text = btnLabel,
                                        style = TraceTypography.sectionLabel,
                                        color = if (actionableRows.isNotEmpty()) colors.primaryCtaText else colors.inkSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 待新增/合并明细预览（支持单条取消勾选与展开查看原短信/原始账单字段）
            if (allCandidateRows.isNotEmpty()) {
                val groups = allCandidateRows.sortedByDescending { it.needsReview }.chunked(10)
                item {
                    Text(
                        text = "明细预览 · 共 ${allCandidateRows.size} 笔，勾选后导入，点原文可核对",
                        style = TraceTypography.sectionLabel,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
                items(groups) { shownRows ->
                    GroupedSurfaceCard {
                        Column {
                            shownRows.forEachIndexed { idx, row ->
                                if (idx > 0) InsetDivider(startIndent = 16.dp)
                                val d = row.draft
                                val rowKey = row.selectionKey()
                                val isIncluded = rowKey !in excludedRowKeys
                                val isEvidenceExpanded = rowKey in expandedEvidenceKeys
                                val hasEvidence = d.rawEvidence.isNotBlank()
                                val timeText = Instant.ofEpochMilli(d.occurredAt)
                                    .atZone(ZoneId.systemDefault())
                                    .format(ImportRowDateFmt)
                                val typeTag = when (d.type) {
                                    TransactionType.REFUND -> "退款"
                                    TransactionType.TRANSFER -> "转账"
                                    else -> d.suggestedCategoryName
                                }
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isIncluded) colors.accentTeal else colors.surfaceSub)
                                                .border(
                                                    width = 1.dp,
                                                    color = if (isIncluded) colors.accentTeal else colors.hairline,
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .applePressable(enableHaptic = true) {
                                                    overrides = overrides + (rowKey to !isIncluded)
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isIncluded) {
                                                Text(
                                                    text = "✓",
                                                    style = TraceTypography.metaCaption,
                                                    color = colors.primaryCtaText
                                                )
                                            }
                                        }

                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .let { mod ->
                                                    if (hasEvidence) {
                                                        mod.applePressable(enableHaptic = false) {
                                                            expandedEvidenceKeys = if (isEvidenceExpanded) {
                                                                expandedEvidenceKeys - rowKey
                                                            } else {
                                                                expandedEvidenceKeys + rowKey
                                                            }
                                                        }
                                                    } else mod
                                                },
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = row.mergedMerchant ?: d.merchant,
                                                    style = TraceTypography.bodyPrimary,
                                                    color = if (isIncluded) colors.inkPrimary else colors.inkMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (row.needsReview) {
                                                    Text("待核对", style = TraceTypography.metaCaption, color = colors.warnAmber)
                                                }
                                                if (row.mergeTargetId != null) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(colors.accentSoft)
                                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(
                                                            text = "合并补全",
                                                            style = TraceTypography.metaCaption,
                                                            color = colors.accentTeal,
                                                            maxLines = 1,
                                                            softWrap = false
                                                        )
                                                    }
                                                }
                                                if (hasEvidence) {
                                                    Text(
                                                        text = if (isEvidenceExpanded) "收起原文" else "原文",
                                                        style = TraceTypography.metaCaption,
                                                        color = colors.accentTeal,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "$timeText · $typeTag${d.cardLast4?.let { " · 尾号$it" } ?: ""}",
                                                style = TraceTypography.metaCaption,
                                                color = colors.inkSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Text(
                                            text = MoneyFormatter.flow(d.amountCents, d.type),
                                            style = TraceTypography.listAmount,
                                            color = if (!isIncluded) colors.inkMuted else when (d.type) {
                                                TransactionType.INCOME, TransactionType.REFUND -> colors.incomeGreen
                                                TransactionType.TRANSFER -> colors.inkSecondary
                                                TransactionType.EXPENSE -> colors.inkPrimary
                                            }
                                        )
                                    }

                                    AnimatedVisibility(visible = isEvidenceExpanded && hasEvidence) {
                                        Text(
                                            text = d.rawEvidence,
                                            style = TraceTypography.metaCaption,
                                            color = colors.inkSecondary,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 46.dp, end = 16.dp, bottom = 12.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(colors.surfaceSub)
                                                .padding(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewStatRow(label: String, value: String, highlight: Boolean = false) {
    val colors = LocalTraceColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = TraceTypography.metaCaption, color = colors.inkSecondary)
        Text(
            text = value,
            style = if (highlight) TraceTypography.listAmount else TraceTypography.metaCaption,
            color = if (highlight) colors.accentTeal else colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
