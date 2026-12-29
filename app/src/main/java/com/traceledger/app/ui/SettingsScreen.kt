package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceSpacing
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.sync.SyncStatus

/** 只有真实的授权、登录或同步状态才放在入口旁。常用工具直接执行，其他行进入二级页。 */
@Composable
internal fun SettingsScreen(
    notificationReady: Boolean,
    onOpenAppSettings: () -> Unit,
    onOpenLocalData: () -> Unit,
    onOpenCloud: () -> Unit,
    cloudConnected: Boolean,
    sync: SyncStatus,
    onOpenCaptureCenter: () -> Unit,
    onOpenAiPrivacySettings: () -> Unit,
    onOpenBillImport: () -> Unit,
    onPickScreenshotOcr: () -> Unit,
    onOpenFinanceRules: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    // 两栏各自为图标、边距和最长的六字提示预留空间，极窄屏幕改用上下两行。
    val compact = LocalConfiguration.current.screenWidthDp < 176 + 150 * LocalDensity.current.fontScale
    val syncLabel = when {
        !cloudConnected -> "未登录"
        sync.review != null -> "待核对"
        sync.busy -> "同步中"
        sync.enabled -> "自动同步已开"
        else -> "已登录"
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = TraceSpacing.PageHorizontal, end = TraceSpacing.PageHorizontal,
            top = 12.dp, bottom = 16.dp
        ),
        verticalArrangement = Arrangement.spacedBy(TraceSpacing.SectionGap)
    ) {
        item {
            MainHeader("我的") {
                Row(
                    Modifier.heightIn(min = 48.dp).applePressable(enableHaptic = true, onClick = onOpenAppSettings)
                        .semantics(mergeDescendants = true) { role = Role.Button }
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(TraceIcons.Gear, null, Modifier.size(20.dp), tint = colors.inkPrimary)
                    Text("设置", style = TraceTypography.bodySecondary, color = colors.inkPrimary)
                }
            }
            Spacer(Modifier.height(12.dp))
            GroupedSurfaceCard {
                if (compact) {
                    PreferenceLine("账单导入", onOpenBillImport, TraceIcons.ImportBills, hint = "微信、支付宝")
                    InsetDivider()
                    PreferenceLine("截图记账", onPickScreenshotOcr, TraceIcons.ImageScan, hint = "从相册选择")
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Shortcut("账单导入", "微信、支付宝", TraceIcons.ImportBills, onOpenBillImport)
                        Spacer(Modifier.size(1.dp, 32.dp).background(colors.hairline))
                        Shortcut("截图记账", "从相册选择", TraceIcons.ImageScan, onPickScreenshotOcr)
                    }
                }
            }
        }
        item {
            PreferenceSection("记账管理") {
                PreferenceLine("自动记账与权限", onOpenCaptureCenter, TraceIcons.Notification,
                    value = if (notificationReady) "通知已授权" else "通知未授权")
                InsetDivider()
                PreferenceLine("预算、订阅与分类", onOpenFinanceRules, TraceIcons.Settings)
                InsetDivider()
                PreferenceLine("识别与隐私", onOpenAiPrivacySettings, TraceIcons.ShieldCheck)
            }
        }
        item {
            PreferenceSection("数据与账号") {
                PreferenceLine("同步与备份", onOpenCloud, TraceIcons.Cloud, value = syncLabel)
                InsetDivider()
                PreferenceLine("本地数据", onOpenLocalData, TraceIcons.Folder, value = "备份、恢复与导出")
            }
        }
    }
}

@Composable
private fun RowScope.Shortcut(title: String, hint: String, icon: ImageVector, onClick: () -> Unit) {
    val colors = LocalTraceColors.current
    Row(
        Modifier.weight(1f).heightIn(min = 80.dp)
            .applePressable(enableHaptic = true, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = colors.accentTeal)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = colors.inkPrimary, style = TraceTypography.bodyPrimary)
            Text(hint, color = colors.inkSecondary, style = TraceTypography.metaCaption)
        }
    }
}

@Composable
internal fun PreferenceSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 4.dp).semantics { heading() },
            style = TraceTypography.sectionLabel, color = LocalTraceColors.current.inkSecondary)
        GroupedSurfaceCard(content = content)
    }
}

@Composable
internal fun PreferenceLine(
    title: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    value: String = "",
    hint: String = "",
    expanded: Boolean? = null,
    destructive: Boolean = false
) {
    val colors = LocalTraceColors.current
    val stacked = value.isNotEmpty() &&
        LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 285
    Row(
        Modifier.fillMaxWidth().heightIn(min = TraceSpacing.RowHeight)
            .applePressable(enableHaptic = true, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(21.dp), tint = colors.inkSecondary)
            Spacer(Modifier.width(15.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = TraceTypography.bodyPrimary,
                color = if (destructive) colors.warningRed else colors.inkPrimary)
            if (hint.isNotBlank()) Text(hint, style = TraceTypography.metaCaption, color = colors.inkSecondary)
            if (stacked) Text(value, style = TraceTypography.metaCaption, color = colors.inkSecondary)
        }
        if (!stacked && value.isNotEmpty()) {
            Text(value, Modifier.padding(start = 8.dp), style = TraceTypography.metaCaption, color = colors.inkSecondary)
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            if (expanded == true) TraceIcons.ChevronDown else TraceIcons.ChevronRight,
            when (expanded) { true -> "收起"; false -> "展开"; null -> null },
            Modifier.size(17.dp), tint = colors.inkMuted
        )
    }
}
