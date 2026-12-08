package com.pocketsound.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioManager
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pocketsound.app.dsp.DspEqualizerEngine
import com.pocketsound.app.model.ConnectionState
import com.pocketsound.app.model.StreamMetrics
import com.pocketsound.app.protocol.PspProtocol
import com.pocketsound.app.service.AudioReceiverService
import com.pocketsound.app.settings.AppSettings
import com.pocketsound.app.ui.theme.ThemeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the screens show about the stream and the PC. */
data class StreamUi(
    val metrics: StreamMetrics = StreamMetrics(),
    val servers: List<PspProtocol.DiscoveredServer> = emptyList(),
    val micOn: Boolean = false,
    val micLevel: Float = 0f,
    val callDucking: Boolean = true,
    val callActive: Boolean = false,
    val usbAccessory: Boolean = false,
    val usbConnected: Boolean = false,
) {
    val state get() = metrics.connectionState
    val isActive get() = state != ConnectionState.DISCONNECTED
    private fun has(feature: Int) = isActive && (metrics.serverFeatures and feature) != 0
    val serverHasMic get() = has(PspProtocol.FEAT_MIC_INPUT)
    val serverHasVolume get() = has(PspProtocol.FEAT_VOLUME_SYNC)
    val serverHasUsb get() = has(PspProtocol.FEAT_USB_ACCESSORY)
}

data class EqUi(
    val enabled: Boolean = true,
    val preset: DspEqualizerEngine.Preset = DspEqualizerEngine.Preset.FLAT,
    val bass: Int = 0,
    val bands: List<DspEqualizerEngine.BandInfo> = emptyList(),
    val levels: Map<Int, Int> = emptyMap(),
)

data class PrefsUi(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val autoConnect: Boolean = true,
    val lowLatency: Boolean = true,
    val bitrateKbps: Int = 320,
    val autoBitrate: Boolean = false,
    val onboardingDone: Boolean = true,
    val lastServerIp: String = "",
    val lastServerName: String = "",
)

@OptIn(ExperimentalCoroutinesApi::class)
class PocketSoundViewModel(app: Application) : AndroidViewModel(app) {

    val settings = AppSettings.get(app)
    private val service = MutableStateFlow<AudioReceiverService?>(null)
    private var autoConnectTried = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service.value = (binder as? AudioReceiverService.LocalBinder)?.getService()
        }
        override fun onServiceDisconnected(name: ComponentName?) { service.value = null }
    }

    init {
        app.bindService(Intent(app, AudioReceiverService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().unbindService(connection) }
        super.onCleared()
    }

    val stream: StateFlow<StreamUi> = service.flatMapLatest { s ->
        if (s == null) flowOf(StreamUi())
        else combine(
            combine(s.metrics, s.discoveredServers, s.isMicRecording, s.micLevel) { m, srv, mic, lvl ->
                StreamUi(metrics = m, servers = srv, micOn = mic, micLevel = lvl)
            },
            combine(s.isCallDuckingEnabled, s.isCallActive, s.isAoaEnabled, s.isUsbConnected) { d, c, a, u ->
                listOf(d, c, a, u)
            }
        ) { ui, f -> ui.copy(callDucking = f[0], callActive = f[1], usbAccessory = f[2], usbConnected = f[3]) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StreamUi())

    val eq: StateFlow<EqUi> = service.flatMapLatest { s ->
        if (s == null) flowOf(EqUi())
        else {
            val e = s.dspEngine
            combine(e.isEnabled, e.currentPreset, e.bassStrength, e.bands, e.bandLevels) { en, p, b, bands, lv ->
                EqUi(en, p, b, bands, lv)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), EqUi())

    val prefs: StateFlow<PrefsUi> = combine(
        combine(settings.themeMode, settings.dynamicColor, settings.autoConnect, settings.lowLatency) { t, d, a, l ->
            PrefsUi(themeMode = t, dynamicColor = d, autoConnect = a, lowLatency = l)
        },
        combine(settings.bitrateKbps, settings.autoBitrate, settings.onboardingDone) { b, ab, o -> Triple(b, ab, o) },
        combine(settings.lastServerIp, settings.lastServerName) { ip, n -> ip to n },
    ) { p, q, last ->
        p.copy(bitrateKbps = q.first, autoBitrate = q.second, onboardingDone = q.third,
            lastServerIp = last.first, lastServerName = last.second)
    }.stateIn(
        viewModelScope, SharingStarted.Eagerly,
        PrefsUi(
            themeMode = settings.themeMode.value, dynamicColor = settings.dynamicColor.value,
            onboardingDone = settings.onboardingDone.value
        )
    )

    init {
        // If the PC we're connected to is renamed, show its new name.
        viewModelScope.launch {
            stream.collect { ui ->
                if (!ui.isActive) return@collect
                val ip = ui.metrics.serverIp
                val name = ui.servers.firstOrNull { it.ip == ip }?.serverName ?: return@collect
                if (ip == settings.lastServerIp.value && name.isNotBlank() && name != settings.lastServerName.value) {
                    settings.rememberServer(ip, name)
                }
            }
        }
    }

    // --- Connection -------------------------------------------------------------------------

    fun connect(ip: String, name: String) {
        AudioReceiverService.start(getApplication(), ip.trim(), name)
    }

    fun disconnect() = AudioReceiverService.stop(getApplication())
    fun searchAgain() { service.value?.searchAgain() }

    /**
     * Reconnect to the last PC once per app launch, if the setting is on and that PC
     * shows up in discovery within a few seconds.
     */
    fun maybeAutoConnect() {
        if (autoConnectTried) return
        autoConnectTried = true
        val ip = settings.lastServerIp.value
        if (!settings.autoConnect.value || ip.isBlank()) return
        // Never start sound on its own right after the first-run intro, or while a call is going on.
        if (onboardedThisLaunch || inCall()) return
        viewModelScope.launch {
            val found = withTimeoutOrNull(6000) {
                stream.first { ui -> ui.isActive || ui.servers.any { it.ip == ip } }
            } ?: return@launch
            if (!found.isActive) {
                val name = found.servers.firstOrNull { it.ip == ip }?.serverName ?: settings.lastServerName.value
                connect(ip, name)
            }
        }
    }

    // --- Sound ------------------------------------------------------------------------------

    fun setLowLatency(on: Boolean) { settings.setLowLatency(on); service.value?.setLowLatency(on) }
    fun setEqEnabled(on: Boolean) { service.value?.dspEngine?.setEnabled(on) }
    fun setPreset(p: DspEqualizerEngine.Preset) { service.value?.dspEngine?.setPreset(p) }
    fun setBass(strength: Int) { service.value?.dspEngine?.setBassBoost(strength) }
    fun setBand(index: Int, mb: Int) { service.value?.dspEngine?.setBandLevel(index, mb) }

    // --- PC controls ------------------------------------------------------------------------

    fun setPcVolume(percent: Int) { service.value?.setMasterVolume(percent) }
    fun setMic(on: Boolean) { service.value?.setMicEnabled(on) }

    // --- Settings ---------------------------------------------------------------------------

    fun setBitrate(kbps: Int) {
        settings.setBitrateKbps(kbps); settings.setAutoBitrate(false)
        service.value?.setAutoBitrate(false)
        if (stream.value.isActive) service.value?.setBitrate(kbps)
    }

    fun setAutoBitrate(on: Boolean) { settings.setAutoBitrate(on); service.value?.setAutoBitrate(on) }
    fun setAutoConnect(on: Boolean) = settings.setAutoConnect(on)
    fun setThemeMode(m: ThemeMode) = settings.setThemeMode(m)
    fun setDynamicColor(on: Boolean) = settings.setDynamicColor(on)
    fun setCallDucking(on: Boolean) {
        service.value?.setCallDuckingEnabled(on)
        if (on) service.value?.restartCallMonitoring()
    }
    fun setUsbAccessory(on: Boolean) { service.value?.setUsbAccessoryEnabled(on) }
    fun finishOnboarding() {
        onboardedThisLaunch = true
        settings.setOnboardingDone(true)
    }

    private var onboardedThisLaunch = false

    private fun inCall(): Boolean {
        val am = getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION ||
            am.mode == AudioManager.MODE_RINGTONE
    }
    fun showOnboardingAgain() = settings.setOnboardingDone(false)
}
