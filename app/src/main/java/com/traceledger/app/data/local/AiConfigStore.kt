package com.traceledger.app.data.local

import android.content.Context
import com.traceledger.app.domain.privacy.PrivacyMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AiPrivacyConfig(
    val baseUrl: String = "https://api.deepseek.com/v1",
    val modelName: String = "deepseek-chat",
    val apiKey: String = "",
    val privacyMode: PrivacyMode = PrivacyMode.L1_AGGREGATE_ONLY,
    val ratioPerturbationEnabled: Boolean = false,
    val aiCaptureFallbackEnabled: Boolean = false
) {
    val isRemoteConfigured: Boolean
        get() = baseUrl.isNotBlank() && apiKey.isNotBlank()
}

/**
 * 本地 AI 与隐私脱敏策略配置存储（绝不硬编码密钥，默认 L1 纯聚合模式且零出网）。
 */
class AiConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("traceledger_ai_privacy_prefs", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<AiPrivacyConfig> = _config.asStateFlow()

    private fun encrypted(key: String): String = java.util.Base64.getEncoder()
        .encodeToString(DeviceSecrets.encrypt(key.toByteArray(), "ai"))

    /** 首次读取旧配置时原子替换明文。设备凭据失效时停用远端。 */
    private fun readApiKey(): String = runCatching {
        val encoded = prefs.getString(KEY_ENCRYPTED, null)
        if (encoded != null) {
            DeviceSecrets.decrypt(java.util.Base64.getDecoder().decode(encoded), "ai").toString(Charsets.UTF_8)
        } else {
            val legacy = prefs.getString(KEY_API_KEY, "").orEmpty()
            if (legacy.isNotBlank()) {
                check(prefs.edit().putString(KEY_ENCRYPTED, encrypted(legacy)).remove(KEY_API_KEY).commit())
            }
            legacy
        }
    }.getOrDefault("")

    private fun readConfig(): AiPrivacyConfig {
        val modeName = prefs.getString(KEY_MODE, PrivacyMode.L1_AGGREGATE_ONLY.name)
            ?: PrivacyMode.L1_AGGREGATE_ONLY.name
        val mode = runCatching { PrivacyMode.valueOf(modeName) }
            .getOrDefault(PrivacyMode.L1_AGGREGATE_ONLY)
        return AiPrivacyConfig(
            baseUrl = prefs.getString(KEY_BASE_URL, "https://api.deepseek.com/v1").orEmpty(),
            modelName = prefs.getString(KEY_MODEL, "deepseek-chat").orEmpty(),
            apiKey = readApiKey(),
            privacyMode = mode,
            ratioPerturbationEnabled = prefs.getBoolean(KEY_PERTURB, false),
            aiCaptureFallbackEnabled = prefs.getBoolean(KEY_AI_CAPTURE_FALLBACK, false)
        )
    }

    fun update(newConfig: AiPrivacyConfig) {
        prefs.edit()
            .putString(KEY_BASE_URL, newConfig.baseUrl.trim())
            .putString(KEY_MODEL, newConfig.modelName.trim())
            .remove(KEY_API_KEY)
            .putString(KEY_ENCRYPTED, newConfig.apiKey.trim().takeIf { it.isNotEmpty() }?.let(::encrypted))
            .putString(KEY_MODE, newConfig.privacyMode.name)
            .putBoolean(KEY_PERTURB, newConfig.ratioPerturbationEnabled)
            .putBoolean(KEY_AI_CAPTURE_FALLBACK, newConfig.aiCaptureFallbackEnabled)
            .apply()
        _config.value = newConfig.copy(apiKey = newConfig.apiKey.trim(), baseUrl = newConfig.baseUrl.trim())
    }

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model_name"
        private const val KEY_ENCRYPTED = "protected_api_key"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODE = "privacy_mode"
        private const val KEY_PERTURB = "ratio_perturbation"
        private const val KEY_AI_CAPTURE_FALLBACK = "ai_capture_fallback_enabled"
    }
}
