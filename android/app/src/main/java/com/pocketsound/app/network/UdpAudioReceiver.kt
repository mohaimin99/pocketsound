package com.pocketsound.app.network

import android.content.Context
import android.os.Process
import android.util.Log
import com.pocketsound.app.audio.NativeAudioEngine
import com.pocketsound.app.dsp.DspEqualizerEngine
import com.pocketsound.app.model.ConnectionState
import com.pocketsound.app.model.StreamMetrics
import com.pocketsound.app.protocol.PspProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class UdpAudioReceiver(private val context: Context) {
    companion object {
        private const val TAG = "UdpReceiver"
        private const val SOCKET_TIMEOUT_MS = 2000
    }

    private val netIoExecutor = Executors.newSingleThreadExecutor()

    private val _metrics = MutableStateFlow(StreamMetrics())
    val metrics: StateFlow<StreamMetrics> = _metrics.asStateFlow()

    private val isRunning = AtomicBoolean(false)
    private var rxThread: Thread? = null
    private var telemetryThread: Thread? = null

    private var socket: DatagramSocket? = null
    private var serverAddress: InetAddress? = null
    private var serverPort: Int = PspProtocol.DEFAULT_PORT

    // Decode, jitter buffering, concealment, clock-drift trim, EQ and output all run natively
    // inside the Oboe/AAudio callback (src/main/cpp). This class only does networking/telemetry.
    val dspEngine = DspEqualizerEngine(context)
    private val stats = DoubleArray(NativeAudioEngine.STAT_COUNT)
    private val statsLock = Any()
    private var isGamingMode = true
    @Volatile private var serverPlatform = PspProtocol.PLATFORM_UNKNOWN
    @Volatile private var serverFeatures = PspProtocol.FEATURES_LEGACY

    private var measuredRttMs: Double = 0.0
    private var currentBitrateKbps: Int = 320
    private var lastPacketTimeNs: Long = 0L

    fun start(serverIp: String, port: Int = PspProtocol.DEFAULT_PORT, initialBitrateKbps: Int = 320): Boolean {
        if (isRunning.get()) stop()

        currentBitrateKbps = initialBitrateKbps
        serverPort = port

        try {
            serverAddress = InetAddress.getByName(serverIp)
            socket = DatagramSocket().apply {
                soTimeout = SOCKET_TIMEOUT_MS
                receiveBufferSize = 256 * 1024
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create socket or resolve host $serverIp", e)
            return false
        }

        serverPlatform = PspProtocol.PLATFORM_UNKNOWN
        serverFeatures = PspProtocol.FEATURES_LEGACY
        NativeAudioEngine.setGamingMode(isGamingMode)
        if (!NativeAudioEngine.start()) {
            Log.e(TAG, "Native audio engine failed to start")
            socket?.close()
            return false
        }
        dspEngine.applyToNative()

        isRunning.set(true)
        lastPacketTimeNs = System.nanoTime()

        currentTransportName = if (serverIp.startsWith("10.") || serverIp.startsWith("192.168.42.") || serverIp == "127.0.0.1") {
            "USB Tethering"
        } else {
            "Wi-Fi"
        }

        _metrics.value = StreamMetrics(
            connectionState = ConnectionState.CONNECTING,
            serverIp = serverIp,
            bitrateKbps = initialBitrateKbps,
            transportType = currentTransportName
        )

        rxThread = Thread({ rxLoop() }, "PocketSound-UDP-Rx").apply { start() }
        telemetryThread = Thread({ telemetryLoop() }, "PocketSound-Telemetry").apply { start() }

        return true
    }

    fun stop() {
        if (!isRunning.getAndSet(false)) return

        try {
            socket?.close()
        } catch (_: Exception) {}

        rxThread?.join(500)
        telemetryThread?.join(500)

        NativeAudioEngine.stop()

        _metrics.value = _metrics.value.copy(
            connectionState = ConnectionState.DISCONNECTED
        )
    }

    private var isAutoBitrate: Boolean = false
    private var stableCycles: Int = 0
    private var currentVolumePercent: Int = 100
    private var currentTransportName: String = "Wi-Fi"
    private var isCallDuckingActive: Boolean = false
    private var isAoaDacActive: Boolean = false

    fun setAutoBitrate(enabled: Boolean) {
        isAutoBitrate = enabled
        _metrics.value = _metrics.value.copy(isAutoBitrate = enabled)
    }

    fun setGamingMode(enabled: Boolean) {
        isGamingMode = enabled
        NativeAudioEngine.setGamingMode(enabled)
    }

    private fun readStats(): DoubleArray = synchronized(statsLock) {
        NativeAudioEngine.getStats(stats)
        stats.copyOf()
    }

    fun setCallDuckingActive(active: Boolean) {
        isCallDuckingActive = active
        _metrics.value = _metrics.value.copy(isCallDuckingActive = active)
    }

    fun setAoaDacActive(active: Boolean) {
        isAoaDacActive = active
        _metrics.value = _metrics.value.copy(isAoaDacActive = active)
    }

    fun setTransportName(name: String) {
        currentTransportName = name
        _metrics.value = _metrics.value.copy(transportType = name)
    }

    fun setMasterVolume(volumePercent: Int) {
        currentVolumePercent = volumePercent.coerceIn(0, 100)
        val packet = PspProtocol.buildVolumeControlPacket(currentVolumePercent)
        sendRaw(packet)
        _metrics.value = _metrics.value.copy(volumePercent = currentVolumePercent)
    }

    fun getCurrentVolume(): Int = currentVolumePercent

    fun switchEndpoint(newIp: String, newPort: Int = PspProtocol.DEFAULT_PORT, transportName: String = "Wi-Fi") {
        if (newIp.isBlank()) return
        currentTransportName = transportName
        netIoExecutor.execute {
            try {
                val newAddr = InetAddress.getByName(newIp)
                serverAddress = newAddr
                serverPort = newPort
                Log.i(TAG, "[Failover] Zero-drop hot-switched active endpoint to $newIp:$newPort ($transportName)")
                sendPing()
                _metrics.value = _metrics.value.copy(
                    serverIp = newIp,
                    transportType = transportName
                )
            } catch (e: Exception) {
                Log.e(TAG, "[Failover] Failed to switch endpoint to $newIp", e)
            }
        }
    }

    fun setBitrate(bitrateKbps: Int) {
        currentBitrateKbps = bitrateKbps
        val targetBps = bitrateKbps * 1000L
        val packet = PspProtocol.buildControlPacket(PspProtocol.CMD_SET_BITRATE, targetBps)
        sendRaw(packet)
        _metrics.value = _metrics.value.copy(bitrateKbps = bitrateKbps)
    }

    private fun sendPing() {
        val nowUs = System.nanoTime() / 1000L
        val pingBytes = PspProtocol.buildPingPacket(nowUs)
        sendRaw(pingBytes)
        // Re-advertised with every ping so a restarted server learns it again.
        sendRaw(PspProtocol.buildClientCapsPacket(PspProtocol.CAP_REDUNDANT_AUDIO))
    }

    private fun sendFeedback(s: DoubleArray) {
        val totalRcv = s[NativeAudioEngine.STAT_PACKETS_RECEIVED].toLong()
        val totalLost = s[NativeAudioEngine.STAT_PACKETS_LOST].toLong()
        val lossFraction = if (totalRcv + totalLost > 0) {
            ((totalLost * 10000) / (totalRcv + totalLost)).toInt()
        } else 0

        val fbBytes = PspProtocol.buildFeedbackPacket(
            lastSeqReceived = s[NativeAudioEngine.STAT_NEXT_SEQ].toLong(),
            totalPacketsReceived = totalRcv,
            totalPacketsLost = totalLost,
            lossFractionPercent = lossFraction,
            jitterUs = (s[NativeAudioEngine.STAT_JITTER_MS] * 1000.0).toInt().coerceIn(0, 65535),
            bufferDelayMs = s[NativeAudioEngine.STAT_BUFFER_LEVEL_MS].toInt().coerceIn(0, 65535),
            rttMs = measuredRttMs.toInt()
        )
        sendRaw(fbBytes)
    }

    fun sendRaw(data: ByteArray) {
        val s = socket ?: return
        val addr = serverAddress ?: return
        netIoExecutor.execute {
            try {
                val dgram = DatagramPacket(data, data.size, addr, serverPort)
                s.send(dgram)
            } catch (e: Exception) {
                Log.e(TAG, "sendRaw failed to $addr:$serverPort", e)
            }
        }
    }

    private fun pushAudioPayload(data: ByteArray, offset: Int, size: Int, header: PspProtocol.Header) {
        val flags = header.flags.toInt()
        if (flags and PspProtocol.FLAG_REDUNDANT.toInt() == 0) {
            NativeAudioEngine.pushPacket(data, offset, size, header.seqNum, header.flags)
            return
        }
        // [u16 primary_len][primary][previous frame]. The engine ignores the redundant copy
        // if it already has that frame, and uses it if the original packet was lost.
        if (size < 3) return
        val primaryLen = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        if (primaryLen <= 0 || 2 + primaryLen > size) return
        val primaryFlags = (flags and PspProtocol.FLAG_REDUNDANT.toInt().inv()).toShort()
        NativeAudioEngine.pushPacket(data, offset + 2, primaryLen, header.seqNum, primaryFlags)
        val redundantLen = size - 2 - primaryLen
        if (redundantLen > 0) {
            NativeAudioEngine.pushPacket(
                data, offset + 2 + primaryLen, redundantLen,
                (header.seqNum - 1) and 0xFFFFFFFFL, PspProtocol.FLAG_REDUNDANT
            )
        }
    }

    private fun rxLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rxBuffer = ByteArray(2048)
        val packet = DatagramPacket(rxBuffer, rxBuffer.size)

        // Send initial ping from background thread
        sendPing()
        Log.i(TAG, "Sent initial PING to $serverAddress:$serverPort")

        while (isRunning.get()) {
            try {
                val s = socket ?: break
                packet.length = rxBuffer.size // Ensure buffer length is not truncated by previous small packet
                s.receive(packet)

                lastPacketTimeNs = System.nanoTime()
                val receiveTimeUs = lastPacketTimeNs / 1000L

                val byteBuffer = ByteBuffer.wrap(packet.data, packet.offset, packet.length)
                val header = PspProtocol.parseHeader(byteBuffer) ?: continue

                when (header.type) {
                    PspProtocol.PKT_AUDIO_FRAME -> {
                        val payloadOffset = packet.offset + PspProtocol.HEADER_SIZE
                        val payloadSize = header.payloadSize
                        if (payloadSize > 0 && payloadOffset + payloadSize <= packet.offset + packet.length) {
                            pushAudioPayload(packet.data, payloadOffset, payloadSize, header)
                        }
                    }

                    PspProtocol.PKT_PONG -> {
                        if (packet.length >= PspProtocol.HEADER_SIZE + 16) {
                            val pldBuf = ByteBuffer.wrap(packet.data, packet.offset + PspProtocol.HEADER_SIZE, 16)
                                .order(ByteOrder.BIG_ENDIAN)
                            val clientSendTimeUs = pldBuf.long
                            val roundTripUs = receiveTimeUs - clientSendTimeUs
                            if (roundTripUs in 1..2_000_000) {
                                measuredRttMs = measuredRttMs * 0.8 + (roundTripUs / 1000.0) * 0.2
                            }
                        }
                    }

                    PspProtocol.PKT_SERVER_ANNOUNCE -> {
                        if (packet.length >= PspProtocol.HEADER_SIZE + 20) {
                            val pldBuf = ByteBuffer.wrap(packet.data, packet.offset + PspProtocol.HEADER_SIZE, 20)
                                .order(ByteOrder.BIG_ENDIAN)
                            pldBuf.int // sample rate
                            pldBuf.short // channels
                            pldBuf.short // frame samples
                            val bitrate = pldBuf.int
                            currentBitrateKbps = bitrate / 1000
                            pldBuf.get() // codec
                            val platform = pldBuf.get().toInt() and 0xFF
                            val features = pldBuf.get().toInt() and 0xFF
                            if (platform != PspProtocol.PLATFORM_UNKNOWN) {
                                serverPlatform = platform
                                serverFeatures = features
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // Socket timeout or read error
                if (!isRunning.get()) break
            }
        }
    }

    private fun telemetryLoop() {
        var pingCounter = 0

        while (isRunning.get()) {
            try {
                Thread.sleep(500) // 2Hz stats update & feedback
            } catch (_: Exception) {
                break
            }

            pingCounter++
            if (pingCounter % 4 == 0) { // Every 1 second
                sendPing()
            }
            val s = readStats()
            sendFeedback(s)

            val nowNs = System.nanoTime()
            val timeSinceLastPacketMs = (nowNs - lastPacketTimeNs) / 1_000_000.0

            val connectionState = when {
                timeSinceLastPacketMs > 3000.0 -> {
                    // Watchdog: attempt auto-reconnect ping
                    sendPing()
                    ConnectionState.RECONNECTING
                }
                s[NativeAudioEngine.STAT_PACKETS_RECEIVED] > 0 -> ConnectionState.CONNECTED
                else -> ConnectionState.CONNECTING
            }

            val rtt = measuredRttMs
            val jitter = s[NativeAudioEngine.STAT_JITTER_MS]
            val jbufDelay = s[NativeAudioEngine.STAT_BUFFER_LEVEL_MS]
            val reportedOutputMs = s[NativeAudioEngine.STAT_OUTPUT_LATENCY_MS]
            val playDelay = if (reportedOutputMs >= 0.0) {
                reportedOutputMs
            } else {
                // No hardware timestamp yet: assume the two-burst buffer we configured.
                s[NativeAudioEngine.STAT_FRAMES_PER_BURST] * 2.0 / 48.0
            }
            val totalEstLatency = (rtt / 2.0) + jbufDelay + playDelay

            val totalRcv = s[NativeAudioEngine.STAT_PACKETS_RECEIVED].toLong()
            val totalLost = s[NativeAudioEngine.STAT_PACKETS_LOST].toLong()
            val lossPct = if (totalRcv + totalLost > 0) {
                (totalLost.toDouble() / (totalRcv + totalLost).toDouble()) * 100.0
            } else 0.0

            // Dynamic Congestion Control (Smart Auto-Pilot Bitrate)
            if (isAutoBitrate && connectionState == ConnectionState.CONNECTED) {
                if (lossPct > 1.2 || rtt > 50.0) {
                    val nextBitrate = when (currentBitrateKbps) {
                        320 -> 256
                        256 -> 192
                        192 -> 128
                        128 -> 64
                        else -> 64
                    }
                    if (nextBitrate != currentBitrateKbps) {
                        setBitrate(nextBitrate)
                        stableCycles = 0
                        Log.i(TAG, "[AutoBitrate] Congestion detected (loss=${lossPct}%, rtt=${rtt}ms) -> Stepped down to ${nextBitrate}k")
                    }
                } else if (lossPct < 0.2 && rtt < 25.0) {
                    stableCycles++
                    if (stableCycles >= 4) { // Clean channel for 2 seconds
                        val nextBitrate = when (currentBitrateKbps) {
                            64 -> 128
                            128 -> 192
                            192 -> 256
                            256 -> 320
                            else -> 320
                        }
                        if (nextBitrate != currentBitrateKbps) {
                            setBitrate(nextBitrate)
                            stableCycles = 0
                            Log.i(TAG, "[AutoBitrate] Link clean -> Stepped up to ${nextBitrate}k")
                        }
                    }
                } else {
                    stableCycles = 0
                }
            }

            val (devName, isBt) = NativeAudioEngine.describeOutputDevice(
                context, s[NativeAudioEngine.STAT_DEVICE_ID].toInt()
            )

            _metrics.value = StreamMetrics(
                connectionState = connectionState,
                serverIp = serverAddress?.hostAddress ?: "",
                bitrateKbps = currentBitrateKbps,
                sampleRate = 48000,
                channels = "Stereo",
                networkRttMs = rtt,
                jitterMs = jitter,
                jitterBufferMs = jbufDelay,
                playbackLatencyMs = playDelay,
                totalEstimatedLatencyMs = totalEstLatency,
                outputDeviceName = devName,
                isBluetooth = isBt,
                packetLossPercent = lossPct,
                packetsReceived = totalRcv,
                packetsLost = totalLost,
                audioUnderruns = (s[NativeAudioEngine.STAT_UNDERRUNS] + s[NativeAudioEngine.STAT_XRUNS]).toInt(),
                concealedFrames = s[NativeAudioEngine.STAT_PLC_FRAMES].toLong(),
                fecRecoveredFrames = (s[NativeAudioEngine.STAT_FEC_RECOVERED] +
                    s[NativeAudioEngine.STAT_REDUNDANT_RECOVERED]).toLong(),
                jitterTargetMs = s[NativeAudioEngine.STAT_TARGET_MS],
                isExclusiveOutput = s[NativeAudioEngine.STAT_EXCLUSIVE] > 0.5,
                serverPlatform = serverPlatform,
                serverFeatures = serverFeatures,
                isAutoBitrate = isAutoBitrate,
                volumePercent = currentVolumePercent,
                transportType = currentTransportName,
                isCallDuckingActive = isCallDuckingActive,
                isAoaDacActive = isAoaDacActive
            )
        }
    }
}
