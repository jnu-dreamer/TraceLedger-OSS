package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.BuildConfig
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.LongPressGuardButton
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceThemePreset
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.traceSwitchColors
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.core.designsystem.toColorTokens

@Composable
internal fun AppSettingsScreen(
    state: LedgerUiState,
    onSelectThemePreset: (TraceThemePreset) -> Unit,
    onTogglePrivacyMask: () -> Unit,
    onToggleBiometricLock: (Boolean) -> Unit,
    onToggleRefundAutoOffset: (Boolean) -> Unit,
    onToggleIgnoreZeroFareRides: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    var showThemes by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }

    DetailPage("设置", onBack, modifier) {
        item {
            PreferenceSection("外观") {
                PreferenceLine("界面主题", { showThemes = true }, value = state.themePreset.displayName)
            }
        }
        item {
            PreferenceSection("隐私与安全") {
                PreferenceSwitch("隐藏金额", "隐藏主要页面金额并限制截屏", state.privacyMaskEnabled) {
                    onTogglePrivacyMask()
                }
                InsetDivider(startIndent = 16.dp)
                PreferenceSwitch("应用锁", "验证指纹或锁屏密码，并限制截屏",
                    state.biometricLockEnabled, onToggleBiometricLock)
            }
        }
        item {
            PreferenceSection("记账偏好") {
                PreferenceSwitch("退款抵扣原账单", "仅自动抵扣能确定的原单，其余退款单独保留",
                    state.refundAutoOffsetEnabled, onToggleRefundAutoOffset)
                InsetDivider(startIndent = 16.dp)
                PreferenceSwitch("忽略零元骑行", "自动记账和导入时跳过实付为零的骑行，历史记录在本机隐藏，关闭后恢复显示",
                    state.ignoreZeroFareRides, onToggleIgnoreZeroFareRides)
                InsetDivider(startIndent = 16.dp)
                ExchangeRatePreference()
            }
        }
        item {
            GroupedSurfaceCard {
                PreferenceLine("关于智溯记账", { showAbout = !showAbout },
                    value = "v${BuildConfig.VERSION_NAME}", expanded = showAbout)
                if (showAbout) {
                    InsetDivider(startIndent = 16.dp)
                    Text(
                        "支持手动记账、支付通知、短信、截图及微信和支付宝账单导入。\n本地存储 · Room SQLite v4",
                        Modifier.padding(16.dp), color = colors.inkSecondary, style = TraceTypography.bodySecondary
                    )
                }
            }
        }
    }
    if (showThemes) {
        Dialog(onDismissRequest = { showThemes = false }) {
            GroupedSurfaceCard {
                Row(
                    Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("界面主题", Modifier.weight(1f).semantics { heading() },
                        style = TraceTypography.titleMedium, color = colors.inkPrimary)
                    Box(Modifier.size(48.dp).applePressable { showThemes = false },
                        contentAlignment = Alignment.Center) {
                        Icon(TraceIcons.Close, "关闭", Modifier.size(20.dp), tint = colors.inkSecondary)
                    }
                }
                LazyColumn(Modifier.selectableGroup().weight(1f, fill = false),
                    contentPadding = PaddingValues(bottom = 8.dp)) {
                    items(TraceThemePreset.entries, key = { it.name }) { preset ->
                        ThemeOption(preset, preset == state.themePreset) {
                            onSelectThemePreset(preset)
                            showThemes = false
                        }
                    }
                }
            }
        }
    }
}

/** 本机文件操作与云端同步分开。清空和重置必须主动展开，并保留原有确认流程。 */
@Composable
internal fun LocalDataScreen(
    onExportJsonBackup: () -> Unit,
    onRestoreJsonBackup: () -> Unit,
    onExportCsv: () -> Unit,
    onRollback: () -> Unit,
    onConflictCopy: (() -> Unit)?,
    onClearDemoData: () -> Unit,
    onInjectDemoData: () -> Unit,
    onClearAllTransactions: () -> Unit,
    onResetLedger: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    var demos by rememberSaveable { mutableStateOf(false) }
    var cleanup by remember { mutableStateOf(false) }
    DetailPage("本地数据", onBack, modifier) {
        item {
            PreferenceSection("备份与恢复") {
                PreferenceLine("导出加密备份", onExportJsonBackup, hint = "保存账户、流水、来源与规则")
                InsetDivider(startIndent = 16.dp)
                PreferenceLine("从文件恢复", onRestoreJsonBackup, hint = "选择加密备份或旧版 JSON，预览后再确认")
                InsetDivider(startIndent = 16.dp)
                PreferenceLine("找回上次账本", onRollback, hint = "预览本机上次合并、重置或恢复前的账本")
                if (onConflictCopy != null) {
                    InsetDivider(startIndent = 16.dp)
                    PreferenceLine("找回云端冲突副本", onConflictCopy, hint = "预览上次保留本机修改前的云端账本")
                }
            }
        }
        item {
            PreferenceSection("表格导出") {
                PreferenceLine("导出 CSV 表格", onExportCsv, hint = "仅含流水，文件未加密，请妥善保管")
            }
        }
        item {
            PreferenceSection("账本维护") {
                PreferenceLine("演示数据", { demos = !demos; cleanup = false }, expanded = demos)
                if (demos) {
                    InsetDivider(startIndent = 16.dp)
                    PreferenceLine("添加演示账单", onInjectDemoData, hint = "12 笔样本计入统计，不改变账户余额")
                    InsetDivider(startIndent = 16.dp)
                    PreferenceLine("移除演示账单", onClearDemoData, hint = "仅移除带演示标记的样本")
                }
                InsetDivider(startIndent = 16.dp)
                PreferenceLine("清空与重置", { cleanup = !cleanup; demos = false }, expanded = cleanup)
                if (cleanup) {
                    InsetDivider(startIndent = 16.dp)
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("清空会移除全部流水和溯源记录并回滚余额。已开启同步时，变更也会同步到其他设备。",
                            style = TraceTypography.bodySecondary, color = colors.inkSecondary)
                        LongPressGuardButton(
                            text = "长按清空全部账单",
                            holdingText = "继续按住以清空",
                            onConfirmed = { cleanup = false; onClearAllTransactions() }
                        )
                    }
                    InsetDivider(startIndent = 16.dp)
                    PreferenceLine("重置整个账本", { cleanup = false; onResetLedger() },
                        hint = "清除账户、流水、分类、预算与规则，先查看范围", destructive = true)
                }
            }
        }
    }
}

@Composable
internal fun PreferenceSwitch(
    title: String,
    hint: String,
    checked: Boolean,
    onChanged: (Boolean) -> Unit
) {
    val colors = LocalTraceColors.current
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChanged)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
            Text(hint, style = TraceTypography.metaCaption, color = colors.inkSecondary)
        }
        Switch(checked, onCheckedChange = null, colors = traceSwitchColors())
    }
}

@Composable
private fun ThemeOption(preset: TraceThemePreset, selected: Boolean, choose: () -> Unit) {
    val colors = LocalTraceColors.current
    val sample = preset.toColorTokens()
    val shape = RoundedCornerShape(7.dp)
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = choose)
            .heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            Modifier.size(42.dp, 32.dp).clip(shape).background(sample.background)
                .border(1.dp, colors.hairline, shape).padding(6.dp),
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            Spacer(Modifier.size(16.dp, 3.dp).background(sample.accentTeal, shape))
            Spacer(Modifier.size(28.dp, 2.dp).background(sample.inkSecondary, shape))
        }
        Text(preset.displayName, Modifier.weight(1f), style = TraceTypography.bodyPrimary, color = colors.inkPrimary)
        Text(if (selected) "当前" else if (preset.isDark) "深色" else "浅色",
            style = TraceTypography.metaCaption, color = if (selected) colors.accentTeal else colors.inkSecondary)
    }
}
