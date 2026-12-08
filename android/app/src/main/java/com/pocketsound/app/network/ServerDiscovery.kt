package com.pocketsound.app.network

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.pocketsound.app.protocol.PspProtocol
import com.pocketsound.app.usb.UsbIpResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer

class ServerDiscovery(private val context: Context) {
    companion object {
        private const val TAG = "ServerDiscovery"
        private const val DISCOVERY_PORT = PspProtocol.DEFAULT_PORT
    }

    private val _discoveredServers = MutableStateFlow<List<PspProtocol.DiscoveredServer>>(emptyList())
    val discoveredServers: StateFlow<List<PspProtocol.DiscoveredServer>> = _discoveredServers.asStateFlow()

    private val _latestDiscoveredServer = MutableStateFlow<PspProtocol.DiscoveredServer?>(null)
    val latestDiscoveredServer: StateFlow<PspProtocol.DiscoveredServer?> = _latestDiscoveredServer.asStateFlow()

    private val scanTriggerChannel = Channel<Unit>(Channel.CONFLATED)
    private var discoveryJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    fun startDiscovery() {
        if (discoveryJob?.isActive == true) return

        discoveryJob = scope.launch {
            var socket: DatagramSocket? = null
            var multicastLock: WifiManager.MulticastLock? = null

            try {
                val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                try {
                    multicastLock = wifiManager?.createMulticastLock("PocketSoundDiscoveryLock")?.apply {
                        setReferenceCounted(true)
                        acquire()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "MulticastLock acquire failed: ${e.message}")
                }

                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1200
                    bind(InetSocketAddress(0)) // Ephemeral port to receive probe responses
                }

                val rxBuffer = ByteArray(1024)
                val rxPacket = DatagramPacket(rxBuffer, rxBuffer.size)
                val probeData = PspProtocol.buildDiscoveryProbePacket()

                val serverMap = mutableMapOf<String, Pair<PspProtocol.DiscoveredServer, Long>>()

                while (isActive) {
                    val broadcastTargets = getBroadcastTargets()
                    for (target in broadcastTargets) {
                        try {
                            val probePacket = DatagramPacket(probeData, probeData.size, target, DISCOVERY_PORT)
                            socket.send(probePacket)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed probe send to $target: ${e.message}")
                        }
                    }

                    // Listen for beacons/responses for 1.8 seconds
                    val windowStart = System.currentTimeMillis()
                    while (System.currentTimeMillis() - windowStart < 1800L && isActive) {
                        try {
                            rxPacket.length = rxBuffer.size
                            socket.receive(rxPacket)

                            val ip = rxPacket.address.hostAddress ?: continue
                            val byteBuffer = ByteBuffer.wrap(rxPacket.data, rxPacket.offset, rxPacket.length)
                            val header = PspProtocol.parseHeader(byteBuffer)

                            if (header != null && (header.type == PspProtocol.PKT_DISCOVERY_BEACON || header.type == PspProtocol.PKT_SERVER_ANNOUNCE)) {
                                val payloadBuffer = ByteBuffer.wrap(
                                    rxPacket.data,
                                    rxPacket.offset + PspProtocol.HEADER_SIZE,
                                    rxPacket.length - PspProtocol.HEADER_SIZE
                                )
                                val server = PspProtocol.parseDiscoveryBeacon(payloadBuffer, ip)
                                if (server != null) {
                                    val now = System.currentTimeMillis()
                                    serverMap[server.ip] = Pair(server, now)
                                    _latestDiscoveredServer.value = server

                                    // Filter stale servers (> 12s) and prioritize high-speed USB interface
                                    val activeList = serverMap.values
                                        .filter { now - it.second < 12_000L }
                                        .map { it.first }
                                        .sortedByDescending { it.ip.startsWith("10.") || it.ip.startsWith("172.") }
                                    _discoveredServers.value = activeList
                                    Log.i(TAG, "Discovered active PocketSound host: ${server.serverName} at ${server.ip}:${server.port}")
                                }
                            }
                        } catch (_: Exception) {
                            // Socket timeout or packet read timeout
                        }
                    }

                    // Drop servers that have gone quiet, even when no new beacon arrived.
                    val cutoff = System.currentTimeMillis() - 12_000L
                    serverMap.entries.removeAll { it.value.second < cutoff }
                    val fresh = serverMap.values.map { it.first }
                        .sortedByDescending { it.ip.startsWith("10.") || it.ip.startsWith("172.") }
                    if (fresh != _discoveredServers.value) _discoveredServers.value = fresh

                    // Wait 3s or wake immediately on manual scan trigger
                    kotlinx.coroutines.selects.select<Unit> {
                        scanTriggerChannel.onReceive { }
                        scope.launch { delay(3000L) }.onJoin { }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Discovery error", e)
            } finally {
                socket?.close()
                multicastLock?.let {
                    if (it.isHeld) it.release()
                }
            }
        }
    }

    fun triggerFastScan() {
        scanTriggerChannel.trySend(Unit)
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
    }

    private fun getBroadcastTargets(): Set<InetAddress> {
        val targets = mutableSetOf<InetAddress>()
        try {
            // 1. Global broadcast fallback
            targets.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {}

        try {
            // 2. Discover all local subnet broadcasts across Wi-Fi, Ethernet, and USB
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val netIf = interfaces.nextElement()
                if (!netIf.isUp || netIf.isLoopback) continue

                for (ifAddr in netIf.interfaceAddresses) {
                    val bcast = ifAddr.broadcast
                    if (bcast != null) {
                        targets.add(bcast)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed enumerating network interfaces: ${e.message}")
        }

        try {
            // 3. USB Tethering Host Gateway Direct Unicast
            val usbHostIp = UsbIpResolver.resolveUsbHostIp()
            if (usbHostIp.isNotBlank() && usbHostIp != "10.81.101.129" && usbHostIp != "127.0.0.1") {
                targets.add(InetAddress.getByName(usbHostIp))
            }
            targets.add(InetAddress.getByName("10.81.101.129"))
        } catch (_: Exception) {}

        return targets
    }
}
