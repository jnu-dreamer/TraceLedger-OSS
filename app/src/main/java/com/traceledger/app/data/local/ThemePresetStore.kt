package com.traceledger.app.data.local

import android.content.Context
import com.traceledger.app.core.designsystem.TraceThemePreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 本地外观与基础偏好持久化存储：
 * - 记住用户在 6 套 Stringers 风格中的主题选择；
 * - 记住是否已跳过自动演示样本注入（防止用户清空测试数据后重启又复活）。
 */
class ThemePresetStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _preset = MutableStateFlow(loadInitial())
    val preset: StateFlow<TraceThemePreset> = _preset.asStateFlow()

    private val _biometricLockEnabled = MutableStateFlow(prefs.getBoolean(KEY_BIOMETRIC_LOCK, false))
    val biometricLockEnabled: StateFlow<Boolean> = _biometricLockEnabled.asStateFlow()

    private val _refundAutoOffsetEnabled = MutableStateFlow(prefs.getBoolean(KEY_REFUND_AUTO_OFFSET, false))
    val refundAutoOffsetEnabled: StateFlow<Boolean> = _refundAutoOffsetEnabled.asStateFlow()

    private val _ignoreZeroFareRides = MutableStateFlow(prefs.getBoolean(KEY_IGNORE_ZERO_FARE_RIDES, false))
    /** 仅限本机的记账偏好，不随账本同步或备份。 */
    val ignoreZeroFareRides: StateFlow<Boolean> = _ignoreZeroFareRides.asStateFlow()

    private val _autoCaptureEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CAPTURE, true))
    val autoCaptureEnabled: StateFlow<Boolean> = _autoCaptureEnabled.asStateFlow()

    private val _overlayConfirmEnabled = MutableStateFlow(prefs.getBoolean(KEY_OVERLAY_CONFIRM, true))
    val overlayConfirmEnabled: StateFlow<Boolean> = _overlayConfirmEnabled.asStateFlow()

    private val _foregroundKeepAliveEnabled = MutableStateFlow(prefs.getBoolean(KEY_FOREGROUND_KEEP_ALIVE, true))
    val foregroundKeepAliveEnabled: StateFlow<Boolean> = _foregroundKeepAliveEnabled.asStateFlow()

    private val _accessibilityCaptureEnabled = MutableStateFlow(prefs.getBoolean(KEY_ACCESSIBILITY_CAPTURE, false))
    val accessibilityCaptureEnabled: StateFlow<Boolean> = _accessibilityCaptureEnabled.asStateFlow()

    fun select(preset: TraceThemePreset) {
        prefs.edit().putString(KEY_PRESET, preset.name).apply()
        _preset.value = preset
    }

    fun setBiometricLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC_LOCK, enabled).apply()
        _biometricLockEnabled.value = enabled
    }

    fun setRefundAutoOffsetEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_REFUND_AUTO_OFFSET, enabled).apply()
        _refundAutoOffsetEnabled.value = enabled
    }

    /** 持久化用户选择，并通知正在展示流水和预览的界面。 */
    fun setIgnoreZeroFareRides(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_IGNORE_ZERO_FARE_RIDES, enabled).apply()
        _ignoreZeroFareRides.value = enabled
    }

    fun setAutoCaptureEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CAPTURE, enabled).apply()
        _autoCaptureEnabled.value = enabled
    }

    fun setOverlayConfirmEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OVERLAY_CONFIRM, enabled).apply()
        _overlayConfirmEnabled.value = enabled
    }

    fun setForegroundKeepAliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FOREGROUND_KEEP_ALIVE, enabled).apply()
        _foregroundKeepAliveEnabled.value = enabled
    }

    fun setAccessibilityCaptureEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ACCESSIBILITY_CAPTURE, enabled).apply()
        _accessibilityCaptureEnabled.value = enabled
    }

    fun shouldCleanLegacyDemoCards(): Boolean = !prefs.getBoolean(KEY_LEGACY_DEMO_CARDS_CLEANED, false)

    fun markLegacyDemoCardsCleaned() {
        prefs.edit().putBoolean(KEY_LEGACY_DEMO_CARDS_CLEANED, true).apply()
    }

    fun shouldAutoSeedDemoData(): Boolean = !prefs.getBoolean(KEY_DEMO_SEED_CONSUMED, false)

    fun markDemoSeedConsumed() {
        prefs.edit().putBoolean(KEY_DEMO_SEED_CONSUMED, true).apply()
    }

    fun shouldShowStartupPermissions(): Boolean = !prefs.getBoolean(KEY_PERM_PROMPTED, false)

    fun markStartupPermissionsPrompted() {
        prefs.edit().putBoolean(KEY_PERM_PROMPTED, true).apply()
    }

    private fun loadInitial(): TraceThemePreset {
        val raw = prefs.getString(KEY_PRESET, null)
        return TraceThemePreset.entries.firstOrNull { it.name == raw } ?: TraceThemePreset.CALMER_INDIGO
    }

    companion object {
        private const val PREFS_NAME = "traceledger_theme_prefs"
        private const val KEY_PRESET = "selected_theme_preset"
        private const val KEY_DEMO_SEED_CONSUMED = "demo_seed_consumed"
        private const val KEY_PERM_PROMPTED = "startup_perm_prompted_v1"
        private const val KEY_BIOMETRIC_LOCK = "biometric_lock_enabled"
        private const val KEY_REFUND_AUTO_OFFSET = "refund_auto_offset_enabled"
        private const val KEY_IGNORE_ZERO_FARE_RIDES = "ignore_zero_fare_rides"
        private const val KEY_AUTO_CAPTURE = "auto_capture_enabled"
        private const val KEY_OVERLAY_CONFIRM = "overlay_confirm_enabled"
        private const val KEY_FOREGROUND_KEEP_ALIVE = "foreground_keep_alive_enabled"
        private const val KEY_ACCESSIBILITY_CAPTURE = "accessibility_capture_enabled"
        private const val KEY_LEGACY_DEMO_CARDS_CLEANED = "legacy_demo_cards_cleaned_v1"
    }
}
