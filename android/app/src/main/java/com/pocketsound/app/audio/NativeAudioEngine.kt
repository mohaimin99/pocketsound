package com.pocketsound.app.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Kotlin facade for the native playback engine (libopus decode + adaptive jitter buffer +
 * Oboe/AAudio low-latency output + in-callback EQ). See src/main/cpp/pocket_engine.cpp.
 */
object NativeAudioEngine {
    init {
        System.loadLibrary("pocketsound_native")
    }

    // Stats indices. Keep in sync with StatIndex in pocket_engine.h.
    const val STAT_PACKETS_RECEIVED = 0
    const val STAT_PACKETS_LOST = 1
    const val STAT_FEC_RECOVERED = 2
    const val STAT_PLC_FRAMES = 3
    const val STAT_LATE_DROPPED = 4
    const val STAT_UNDERRUNS = 5
    const val STAT_BUFFER_LEVEL_MS = 6
    const val STAT_TARGET_MS = 7
    const val STAT_JITTER_MS = 8
    const val STAT_OUTPUT_LATENCY_MS = 9
    const val STAT_XRUNS = 10
    const val STAT_FRAMES_PER_BURST = 11
    const val STAT_EXCLUSIVE = 12
    const val STAT_DEVICE_ID = 13
    const val STAT_NEXT_SEQ = 14
    const val STAT_ACCELERATE_DROPS = 15
    const val STAT_PLAYBACK_RATIO = 16
    const val STAT_AUDIO_API = 17
    const val STAT_STREAM_RESTARTS = 18
    const val STAT_REDUNDANT_RECOVERED = 19
    const val STAT_COUNT = 20

    fun start(): Boolean = nativeStart()
    fun stop() = nativeStop()

    /** Called from the UDP receive thread only. [seq] is the raw uint32 sequence number. */
    fun pushPacket(data: ByteArray, offset: Int, length: Int, seq: Long, flags: Short) =
        nativePushPacket(data, offset, length, seq.toInt(), flags.toInt() and 0xFFFF)

    fun setGamingMode(enabled: Boolean) = nativeSetGamingMode(enabled)

    fun setEq(enabled: Boolean, bandGainsDb: FloatArray, bassBoostDb: Float) =
        nativeSetEq(enabled, bandGainsDb, bassBoostDb)

    fun getStats(out: DoubleArray) = nativeGetStats(out)

    /** Human-readable name of the device the native stream is routed to. */
    fun describeOutputDevice(context: Context, deviceId: Int): Pair<String, Boolean> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: emptyArray()
        outputs.firstOrNull { it.id == deviceId }?.let { return parseDeviceInfo(it) }

        var fallback = Pair("Phone Speaker", false)
        for (device in outputs) {
            if (!device.isSink) continue
            val info = parseDeviceInfo(device)
            if (info.second) return info
            fallback = info
        }
        return fallback
    }

    private fun parseDeviceInfo(device: AudioDeviceInfo): Pair<String, Boolean> {
        val isBt = when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
            else -> false
        }
        val name = when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP (${device.productName})"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE Audio (${device.productName})"
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE Speaker (${device.productName})"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headphones"
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Audio (${device.productName})"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone Speaker"
            else -> device.productName.toString().ifEmpty { "Default Output" }
        }
        return Pair(name, isBt)
    }

    private external fun nativeStart(): Boolean
    private external fun nativeStop()
    private external fun nativePushPacket(data: ByteArray, offset: Int, length: Int, seq: Int, flags: Int)
    private external fun nativeSetGamingMode(enabled: Boolean)
    private external fun nativeSetEq(enabled: Boolean, bandGainsDb: FloatArray, bassBoostDb: Float)
    private external fun nativeGetStats(out: DoubleArray)
}
