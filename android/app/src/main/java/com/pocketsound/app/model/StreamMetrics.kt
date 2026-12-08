package com.pocketsound.app.model

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}

data class StreamMetrics(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val serverIp: String = "",
    val bitrateKbps: Int = 320,
    val sampleRate: Int = 48000,
    val channels: String = "Stereo",
    val networkRttMs: Double = 0.0,
    val jitterMs: Double = 0.0,
    val jitterBufferMs: Double = 0.0,
    val playbackLatencyMs: Double = 0.0,
    val totalEstimatedLatencyMs: Double = 0.0,
    val outputDeviceName: String = "Phone Speaker",
    val isBluetooth: Boolean = false,
    val packetLossPercent: Double = 0.0,
    val packetsReceived: Long = 0,
    val packetsLost: Long = 0,
    val audioUnderruns: Int = 0,
    val concealedFrames: Long = 0,
    val fecRecoveredFrames: Long = 0,
    val jitterTargetMs: Double = 0.0,
    val isExclusiveOutput: Boolean = false,
    val serverPlatform: Int = 0,          // PspProtocol.PLATFORM_*
    val serverFeatures: Int = 0x07,       // PspProtocol.FEAT_* bits (legacy default: all)
    val isAutoBitrate: Boolean = false,
    val volumePercent: Int = 100,
    val transportType: String = "Wi-Fi",
    val isCallDuckingActive: Boolean = false,
    val isAoaDacActive: Boolean = false
)
