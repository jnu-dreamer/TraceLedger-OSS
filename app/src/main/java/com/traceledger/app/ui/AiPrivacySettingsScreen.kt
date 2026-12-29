package com.traceledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.LongPressGuardButton
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import com.traceledger.app.data.local.AiPrivacyConfig
import com.traceledger.app.domain.privacy.PrivacyMode
import com.traceledger.app.domain.privacy.ModelGuard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val AuditLogDateFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

/** 外部自动辅助识别默认关闭。单笔文本脱敏须长按授权，配置服务商与启用识别分别确认。 */
@Composable
fun AiPrivacySettingsScreen(
    state: LedgerUiState,
    onSaveConfig: (AiPrivacyConfig) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTraceColors.current
    var baseUrl by remember(state.aiConfig.baseUrl) { mutableStateOf(state.aiConfig.baseUrl) }
    var modelName by remember(state.aiConfig.modelName) { mutableStateOf(state.aiConfig.modelName) }
    var apiKey by remember(state.aiConfig.apiKey) { mutableStateOf(state.aiConfig.apiKey) }
    var mode by remember(state.aiConfig.privacyMode) { mutableStateOf(state.aiConfig.privacyMode) }
    val perturb = state.aiConfig.ratioPerturbationEnabled
    var captureFallback by remember(state.aiConfig.aiCaptureFallbackEnabled) { mutableStateOf(state.aiConfig.aiCaptureFallbackEnabled) }
    var savedTip by remember { mutableStateOf<String?>(null) }

    var showProvider by remember { mutableStateOf(false) }
    // 修改隐私开关时只写入已保存的服务商信息，避免把编辑中的地址与旧密钥一起保存。
    fun savePrivacy() {
        onSaveConfig(state.aiConfig.copy(privacyMode = mode, aiCaptureFallbackEnabled = captureFallback))
    }

    DetailPage("识别与隐私", onBack, modifier) {

        item {
            PreferenceSection("通知与短信") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val single = mode == PrivacyMode.L2_PII_MASK
                    Text(
                        if (single) "允许单笔脱敏识别" else "本地识别",
                        style = TraceTypography.bodyPrimary, color = colors.inkPrimary
                    )
                    Text(
                        if (single) "手动解析短信或开启自动辅助识别时，会将脱敏后的商户、金额和交易文本发送给所选服务商。"
                        else "默认在本机分类。授权后，使用外部识别会向服务商发送脱敏后的商户、金额和交易文本。",
                        style = TraceTypography.metaCaption, color = colors.inkSecondary
                    )
                    if (!single) {
                        LongPressGuardButton(
                            text = "长按允许单笔脱敏识别",
                            holdingText = "继续按住以允许",
                            onConfirmed = {
                                mode = PrivacyMode.L2_PII_MASK
                                savePrivacy()
                                savedTip = null
                            }
                        )
                    } else {
                        Box(
                            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
                                .background(colors.accentSoft)
                                .applePressable(enableHaptic = true) {
                                    captureFallback = false
                                    mode = PrivacyMode.L1_AGGREGATE_ONLY
                                    savePrivacy()
                                    savedTip = null
                                }, contentAlignment = Alignment.Center
                        ) {
                            Text("关闭授权并恢复本地识别", style = TraceTypography.sectionLabel, color = colors.accentTeal)
                        }
                    }
                }
                if (mode == PrivacyMode.L2_PII_MASK) {
                    InsetDivider(startIndent = 16.dp)
                    PreferenceSwitch(
                        "自动辅助识别", "本地规则无法识别时才调用服务商，调用记录保存在本机。",
                        captureFallback
                    ) { checked ->
                        captureFallback = checked
                        savePrivacy()
                        if (checked && !state.aiConfig.isRemoteConfigured) showProvider = true
                        savedTip = null
                    }
                }
            }
        }

        item {
            PreferenceSection("外部服务") {
                PreferenceLine(
                    "服务商设置", { showProvider = !showProvider },
                    hint = when {
                        state.aiConfig.isRemoteConfigured -> state.aiConfig.modelName
                        captureFallback -> "请先填写并保存接口信息"
                        else -> "可选，使用本地分类无需配置"
                    },
                    expanded = showProvider
                )
                if (showProvider) {
                    InsetDivider(startIndent = 16.dp)
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("密钥仅用于所选服务商，更换接口地址后需重新填写。",
                            style = TraceTypography.metaCaption, color = colors.inkSecondary)
                        val presets = listOf(
                            Triple("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
                            Triple("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),
                            Triple("硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct")
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            presets.forEach { (label, url, mdl) ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.surfaceSub)
                                        .applePressable(enableHaptic = true) {
                                            if (baseUrl != url) apiKey = ""
                                            baseUrl = url
                                            modelName = mdl
                                            savedTip = null
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(text = label, style = TraceTypography.metaCaption, color = colors.inkPrimary)
                                }
                            }
                        }

                        val fieldColors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentTeal,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary
                        )

                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { if (baseUrl != it) apiKey = ""; baseUrl = it; savedTip = null },
                            label = { Text("接口地址", style = TraceTypography.metaCaption) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = modelName,
                            onValueChange = { modelName = it; savedTip = null },
                            label = { Text("模型名称", style = TraceTypography.metaCaption) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it; savedTip = null },
                            label = { Text("API Key", style = TraceTypography.metaCaption) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.primaryCtaBg)
                                .applePressable(enableHaptic = true) {
                                    if (apiKey.isNotBlank() && !ModelGuard.accepts(baseUrl)) {
                                        savedTip = "请填写有效的 HTTPS 接口地址，不含用户信息、参数或片段"
                                        return@applePressable
                                    }
                                    onSaveConfig(AiPrivacyConfig(baseUrl, modelName, apiKey, mode, perturb, captureFallback))
                                    savedTip = if (apiKey.isBlank()) "已清除接口密钥" else "已保存服务商设置"
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "保存配置", style = TraceTypography.bodyPrimary, color = colors.primaryCtaText)
                        }

                        savedTip?.let { tip ->
                            Text(text = tip, style = TraceTypography.metaCaption, color = colors.accentTeal)
                        }
                    }
                }
            }
        }

        // 历史脱敏审计留痕
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "本机调用记录 (${state.privacyAuditLogs.size})",
                    style = TraceTypography.sectionLabel,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                GroupedSurfaceCard {
                    if (state.privacyAuditLogs.isEmpty()) {
                        Text(
                            text = "还没有调用记录",
                            style = TraceTypography.metaCaption,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    } else {
                        state.privacyAuditLogs.take(10).forEachIndexed { idx, log ->
                            if (idx > 0) InsetDivider(startIndent = 16.dp)
                            val timeStr = Instant.ofEpochMilli(log.createdAt)
                                .atZone(ZoneId.systemDefault())
                                .format(AuditLogDateFmt)
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${log.provider} · ${log.status}",
                                        style = TraceTypography.sectionLabel,
                                        color = colors.inkPrimary
                                    )
                                    Text(text = timeStr, style = TraceTypography.monoCaption, color = colors.inkSecondary)
                                }
                                Text(
                                    text = "已处理 ${log.strippedFieldCount} 类敏感信息${if (log.ratioPerturbed) " · 金额已扰动" else ""}",
                                    style = TraceTypography.metaCaption,
                                    color = colors.accentTeal
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
