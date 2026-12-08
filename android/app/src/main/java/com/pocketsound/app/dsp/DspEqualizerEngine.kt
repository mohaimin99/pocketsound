package com.pocketsound.app.dsp

import android.content.Context
import com.pocketsound.app.audio.NativeAudioEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * 10-band EQ + bass shelf, processed natively inside the audio callback.
 *
 * The previous version attached android.media.audiofx Equalizer/BassBoost to the AudioTrack
 * session; attaching effects takes the stream off the low-latency fast path. The UI API
 * (flows, presets, band info in millibels) is unchanged.
 */
class DspEqualizerEngine(context: Context) {
    companion object {
        private const val PREFS_NAME = "pocketsound_dsp_prefs"
        private const val KEY_PRESET = "selected_preset"
        private const val KEY_BASS_BOOST = "bass_boost_strength"
        private const val KEY_ENABLED = "dsp_enabled"
        private const val KEY_BAND_PREFIX = "native_band_level_"

        private val CENTER_FREQS_HZ = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        private const val MIN_MB = -1500
        private const val MAX_MB = 1500
        private const val MAX_BASS_BOOST_DB = 12f
    }

    enum class Preset(val displayName: String, val description: String) {
        FLAT("Audiophile Flat", "Pure studio reference, unaltered bit-perfect sound"),
        GAMING_FPS("Gaming FPS", "Footstep & weapon clarity (+7dB upper-mids/treble)"),
        BASS_BEAST("Bass Beast", "Deep chest-thumping sub-bass (+10dB boost & low shelf)"),
        CINEMA_VOCAL("Cinema & Vocal", "Dialogue intelligibility boost (+5dB speech presence)")
    }

    data class BandInfo(
        val index: Int,
        val centerFreqHz: Int,
        val minMilliBels: Int,
        val maxMilliBels: Int
    )

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val numBands = CENTER_FREQS_HZ.size

    private val _isEnabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _currentPreset = MutableStateFlow(
        runCatching { Preset.valueOf(prefs.getString(KEY_PRESET, Preset.FLAT.name) ?: Preset.FLAT.name) }
            .getOrDefault(Preset.FLAT)
    )
    val currentPreset: StateFlow<Preset> = _currentPreset.asStateFlow()

    private val _bassStrength = MutableStateFlow(prefs.getInt(KEY_BASS_BOOST, 0))
    val bassStrength: StateFlow<Int> = _bassStrength.asStateFlow()

    private val _bands = MutableStateFlow(
        CENTER_FREQS_HZ.mapIndexed { i, hz -> BandInfo(i, hz, MIN_MB, MAX_MB) }
    )
    val bands: StateFlow<List<BandInfo>> = _bands.asStateFlow()

    private val _bandLevels = MutableStateFlow(
        (0 until numBands).associateWith { prefs.getInt("$KEY_BAND_PREFIX$it", 0) }
    )
    val bandLevels: StateFlow<Map<Int, Int>> = _bandLevels.asStateFlow()

    /** Push the current settings to the native engine (call after the engine starts). */
    fun applyToNative() {
        val gains = FloatArray(numBands) { (_bandLevels.value[it] ?: 0) / 100f }
        val bassDb = _bassStrength.value / 1000f * MAX_BASS_BOOST_DB
        NativeAudioEngine.setEq(_isEnabled.value, gains, bassDb)
    }

    fun setEnabled(enabled: Boolean) {
        _isEnabled.value = enabled
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        applyToNative()
    }

    fun setPreset(preset: Preset) {
        _currentPreset.value = preset
        prefs.edit().putString(KEY_PRESET, preset.name).apply()

        val levels = (0 until numBands).associateWith { i -> presetLevel(preset, i) }
        val editor = prefs.edit()
        levels.forEach { (band, level) -> editor.putInt("$KEY_BAND_PREFIX$band", level) }
        editor.apply()
        _bandLevels.value = levels

        setBassBoost(
            when (preset) {
                Preset.FLAT, Preset.GAMING_FPS -> 0
                Preset.BASS_BEAST -> 850
                Preset.CINEMA_VOCAL -> 300
            }
        )
    }

    fun setBassBoost(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        _bassStrength.value = clamped
        prefs.edit().putInt(KEY_BASS_BOOST, clamped).apply()
        applyToNative()
    }

    fun setBandLevel(bandIndex: Int, levelMilliBels: Int) {
        if (bandIndex !in 0 until numBands) return
        val clamped = levelMilliBels.coerceIn(MIN_MB, MAX_MB)
        _bandLevels.value = _bandLevels.value.toMutableMap().apply { put(bandIndex, clamped) }
        prefs.edit().putInt("$KEY_BAND_PREFIX$bandIndex", clamped).apply()
        applyToNative()
    }

    private fun presetLevel(preset: Preset, band: Int): Int {
        val progress = band.toFloat() / (numBands - 1)
        val level = when (preset) {
            Preset.FLAT -> 0
            // Boost upper mids and treble (footsteps, reloads), trim rumble.
            Preset.GAMING_FPS -> if (progress >= 0.5f) (700 * ((progress - 0.5f) / 0.5f)).toInt() else -100
            // Heavy sub-bass.
            Preset.BASS_BEAST -> if (progress <= 0.4f) (1000 * (1f - progress / 0.4f)).toInt() else 100
            // Vocal presence around the middle bands.
            Preset.CINEMA_VOCAL -> (550 * (1f - abs(progress - 0.5f) * 2f)).toInt()
        }
        return level.coerceIn(MIN_MB, MAX_MB)
    }
}
