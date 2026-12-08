package com.pocketsound.app.settings

import android.content.Context
import com.pocketsound.app.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User preferences shared by the UI, the streaming service and the Quick Settings tile.
 * One instance per process ([get]); every value is a StateFlow so screens update live.
 */
class AppSettings private constructor(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("pocketsound_prefs", Context.MODE_PRIVATE)

    private val _themeMode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(prefs.getString(K_THEME, null) ?: "") }.getOrDefault(ThemeMode.DARK)
    )
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _dynamicColor = MutableStateFlow(prefs.getBoolean(K_DYNAMIC, false))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _autoConnect = MutableStateFlow(prefs.getBoolean(K_AUTO_CONNECT, true))
    val autoConnect: StateFlow<Boolean> = _autoConnect.asStateFlow()

    private val _lowLatency = MutableStateFlow(prefs.getBoolean(K_LOW_LATENCY, true))
    val lowLatency: StateFlow<Boolean> = _lowLatency.asStateFlow()

    private val _bitrateKbps = MutableStateFlow(prefs.getInt(K_BITRATE, 320))
    val bitrateKbps: StateFlow<Int> = _bitrateKbps.asStateFlow()

    private val _autoBitrate = MutableStateFlow(prefs.getBoolean(K_AUTO_BITRATE, false))
    val autoBitrate: StateFlow<Boolean> = _autoBitrate.asStateFlow()

    private val _onboardingDone = MutableStateFlow(prefs.getBoolean(K_ONBOARDED, false))
    val onboardingDone: StateFlow<Boolean> = _onboardingDone.asStateFlow()

    private val _lastServerIp = MutableStateFlow(prefs.getString(K_LAST_IP, "") ?: "")
    val lastServerIp: StateFlow<String> = _lastServerIp.asStateFlow()

    private val _lastServerName = MutableStateFlow(prefs.getString(K_LAST_NAME, "") ?: "")
    val lastServerName: StateFlow<String> = _lastServerName.asStateFlow()

    fun setThemeMode(mode: ThemeMode) { _themeMode.value = mode; prefs.edit().putString(K_THEME, mode.name).apply() }
    fun setDynamicColor(on: Boolean) { _dynamicColor.value = on; prefs.edit().putBoolean(K_DYNAMIC, on).apply() }
    fun setAutoConnect(on: Boolean) { _autoConnect.value = on; prefs.edit().putBoolean(K_AUTO_CONNECT, on).apply() }
    fun setLowLatency(on: Boolean) { _lowLatency.value = on; prefs.edit().putBoolean(K_LOW_LATENCY, on).apply() }
    fun setBitrateKbps(kbps: Int) { _bitrateKbps.value = kbps; prefs.edit().putInt(K_BITRATE, kbps).apply() }
    fun setAutoBitrate(on: Boolean) { _autoBitrate.value = on; prefs.edit().putBoolean(K_AUTO_BITRATE, on).apply() }
    fun setOnboardingDone(done: Boolean) { _onboardingDone.value = done; prefs.edit().putBoolean(K_ONBOARDED, done).apply() }

    fun rememberServer(ip: String, name: String) {
        _lastServerIp.value = ip
        _lastServerName.value = name
        prefs.edit().putString(K_LAST_IP, ip).putString(K_LAST_NAME, name).apply()
    }

    companion object {
        val BITRATES = listOf(320, 256, 192, 128, 96, 64)

        private const val K_THEME = "theme_mode"
        private const val K_DYNAMIC = "dynamic_color"
        private const val K_AUTO_CONNECT = "auto_connect"
        private const val K_LOW_LATENCY = "low_latency_mode"
        private const val K_BITRATE = "bitrate_kbps"
        private const val K_AUTO_BITRATE = "auto_bitrate"
        private const val K_ONBOARDED = "onboarding_done"
        private const val K_LAST_IP = "server_ip"          // same key as 0.1.0, so the last PC carries over
        private const val K_LAST_NAME = "server_name"

        @Volatile private var instance: AppSettings? = null
        fun get(context: Context): AppSettings =
            instance ?: synchronized(this) { instance ?: AppSettings(context).also { instance = it } }
    }
}
