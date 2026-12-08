package com.pocketsound.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pocketsound.app.MainActivity
import com.pocketsound.app.R
import com.pocketsound.app.dsp.DspEqualizerEngine
import com.pocketsound.app.mic.MicAudioRecorder
import com.pocketsound.app.model.ConnectionState
import com.pocketsound.app.model.StreamMetrics
import com.pocketsound.app.network.NetworkFailoverManager
import com.pocketsound.app.network.ServerDiscovery
import com.pocketsound.app.network.UdpAudioReceiver
import com.pocketsound.app.protocol.PspProtocol
import com.pocketsound.app.settings.AppSettings
import com.pocketsound.app.telephony.CallDuckingManager
import com.pocketsound.app.usb.AoaDacManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Owns everything that runs while PocketSound streams: the UDP receiver and native engine,
 * discovery, network failover, call ducking, USB accessory mode and the microphone uplink.
 *
 * Started (foreground) while streaming; bound by the UI the rest of the time.
 */
class AudioReceiverService : Service() {
    companion object {
        const val ACTION_START = "com.pocketsound.app.START"
        const val ACTION_STOP = "com.pocketsound.app.STOP"
        const val EXTRA_SERVER_IP = "EXTRA_SERVER_IP"
        const val EXTRA_SERVER_NAME = "EXTRA_SERVER_NAME"
        const val EXTRA_PORT = "EXTRA_PORT"

        private const val CHANNEL_ID = "pocketsound_audio_stream_channel"
        private const val NOTIFICATION_ID = 1001

        /** Start streaming to [ip], or to the last PC when [ip] is null. */
        fun start(context: Context, ip: String? = null, name: String? = null) {
            val intent = Intent(context, AudioReceiverService::class.java).apply {
                action = ACTION_START
                ip?.let { putExtra(EXTRA_SERVER_IP, it) }
                name?.let { putExtra(EXTRA_SERVER_NAME, it) }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, AudioReceiverService::class.java).apply { action = ACTION_STOP })
        }
    }

    private val binder = LocalBinder()
    private lateinit var settings: AppSettings
    private lateinit var receiver: UdpAudioReceiver
    private lateinit var micRecorder: MicAudioRecorder
    private lateinit var serverDiscovery: ServerDiscovery
    private lateinit var callDuckingManager: CallDuckingManager
    private lateinit var failoverManager: NetworkFailoverManager
    private lateinit var aoaDacManager: AoaDacManager

    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var metricsJob: Job? = null
    private var isForeground = false

    inner class LocalBinder : Binder() {
        fun getService(): AudioReceiverService = this@AudioReceiverService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings.get(this)
        receiver = UdpAudioReceiver(this)
        micRecorder = MicAudioRecorder(this) { data -> receiver.sendRaw(data) }
        serverDiscovery = ServerDiscovery(this).also { it.startDiscovery() }

        callDuckingManager = CallDuckingManager(
            context = this,
            onSetVolume = { receiver.setMasterVolume(it) },
            onDuckingStateChanged = { receiver.setCallDuckingActive(it) }
        ).apply { start() }

        failoverManager = NetworkFailoverManager(this) { transport, targetIp ->
            receiver.switchEndpoint(targetIp, transportName = transport)
        }.apply { start(settings.lastServerIp.value) }

        serviceScope.launch {
            serverDiscovery.latestDiscoveredServer.collect { server ->
                if (server != null) failoverManager.updateWifiServerIp(server.ip)
            }
        }

        aoaDacManager = AoaDacManager(this) { isUsb, targetIp ->
            receiver.setAoaDacActive(isUsb)
            val fallback = if (isUsb) "10.81.101.129" else settings.lastServerIp.value
            receiver.switchEndpoint(targetIp.ifEmpty { fallback }, transportName = if (isUsb) "USB accessory" else "Wi-Fi")
        }.apply { start() }

        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val ip = intent.getStringExtra(EXTRA_SERVER_IP) ?: settings.lastServerIp.value
                if (ip.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val name = intent.getStringExtra(EXTRA_SERVER_NAME)
                    ?: settings.lastServerName.value.takeIf { settings.lastServerIp.value == ip }
                    ?: ""
                val port = intent.getIntExtra(EXTRA_PORT, PspProtocol.DEFAULT_PORT)
                settings.rememberServer(ip, name)
                goForeground(getString(R.string.notif_connecting, name.ifBlank { ip }))
                startStreaming(ip, port)
            }
            ACTION_STOP -> {
                stopStreaming()
                if (isForeground) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    isForeground = false
                }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    // --- State for the UI -------------------------------------------------------------------

    val metrics: StateFlow<StreamMetrics> get() = receiver.metrics
    val discoveredServers: StateFlow<List<PspProtocol.DiscoveredServer>> get() = serverDiscovery.discoveredServers
    val isMicRecording: StateFlow<Boolean> get() = micRecorder.isRecording
    val micLevel: StateFlow<Float> get() = micRecorder.micLevel
    val isCallDuckingEnabled: StateFlow<Boolean> get() = callDuckingManager.isDuckingEnabled
    val isCallActive: StateFlow<Boolean> get() = callDuckingManager.isCallActive
    val isAoaEnabled: StateFlow<Boolean> get() = aoaDacManager.isAoaEnabled
    val isUsbConnected: StateFlow<Boolean> get() = aoaDacManager.isUsbConnected
    val dspEngine: DspEqualizerEngine get() = receiver.dspEngine

    // --- Commands from the UI ---------------------------------------------------------------

    fun setBitrate(kbps: Int) = receiver.setBitrate(kbps)
    fun setAutoBitrate(enabled: Boolean) = receiver.setAutoBitrate(enabled)
    fun setLowLatency(enabled: Boolean) = receiver.setGamingMode(enabled)
    fun searchAgain() = serverDiscovery.triggerFastScan()

    fun setMasterVolume(percent: Int) {
        callDuckingManager.updateCurrentVolume(percent)
        receiver.setMasterVolume(percent)
    }

    fun setCallDuckingEnabled(enabled: Boolean) = callDuckingManager.setAutoDuckingEnabled(enabled)

    /** Re-register the call listener, e.g. after the phone-state permission was granted. */
    fun restartCallMonitoring() {
        callDuckingManager.stop()
        callDuckingManager.start()
    }

    fun setUsbAccessoryEnabled(enabled: Boolean) =
        aoaDacManager.setAoaModeEnabled(enabled, settings.lastServerIp.value)

    fun setMicEnabled(enable: Boolean): Boolean {
        if (!enable) {
            micRecorder.stop()
            if (isForeground) updateForegroundType(mic = false)
            return true
        }
        if (isForeground) updateForegroundType(mic = true)
        return micRecorder.start()
    }

    // --- Streaming --------------------------------------------------------------------------

    private fun startStreaming(ip: String, port: Int) {
        failoverManager.updateWifiServerIp(ip)
        failoverManager.setStreamingActive(true)
        receiver.setGamingMode(settings.lowLatency.value)
        receiver.start(ip, port, settings.bitrateKbps.value)
        receiver.setAutoBitrate(settings.autoBitrate.value)
        acquireWakeLock()

        metricsJob?.cancel()
        metricsJob = serviceScope.launch {
            var lastUpdate = 0L
            var lastState: ConnectionState? = null
            var lastDevice = ""
            receiver.metrics.collect { m ->
                val now = System.currentTimeMillis()
                val changed = m.connectionState != lastState || m.outputDeviceName != lastDevice
                if (changed || now - lastUpdate >= 5000L) {
                    if (m.connectionState != lastState) requestTileUpdate()
                    lastState = m.connectionState
                    lastDevice = m.outputDeviceName
                    lastUpdate = now
                    if (isForeground) notify(notificationText(m))
                }
            }
        }
        requestTileUpdate()
    }

    private fun stopStreaming() {
        metricsJob?.cancel()
        failoverManager.setStreamingActive(false)
        micRecorder.stop()
        receiver.stop()
        releaseWakeLock()
        requestTileUpdate()
    }

    private fun notificationText(m: StreamMetrics): String {
        val pc = settings.lastServerName.value.ifBlank { m.serverIp }
        return when (m.connectionState) {
            ConnectionState.CONNECTED -> getString(
                R.string.notif_playing, pc, m.totalEstimatedLatencyMs.toInt(), m.outputDeviceName
            )
            ConnectionState.CONNECTING -> getString(R.string.notif_connecting, pc)
            ConnectionState.RECONNECTING -> getString(R.string.notif_reconnecting, pc)
            ConnectionState.DISCONNECTED -> getString(R.string.status_disconnected)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketSound::Stream").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun requestTileUpdate() {
        runCatching {
            TileService.requestListeningState(this, ComponentName(this, ConnectTileService::class.java))
        }
    }

    override fun onDestroy() {
        stopStreaming()
        serverDiscovery.stopDiscovery()
        callDuckingManager.stop()
        failoverManager.stop()
        aoaDacManager.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    // --- Notification -----------------------------------------------------------------------

    private fun goForeground(text: String) {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), foregroundType(mic = false))
        isForeground = true
    }

    private fun updateForegroundType(mic: Boolean) {
        runCatching {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(notificationText(receiver.metrics.value)), foregroundType(mic)
            )
        }
    }

    private fun foregroundType(mic: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (mic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return type
    }

    private fun notify(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW
        ).apply { description = getString(R.string.notif_channel_desc) }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AudioReceiverService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_pocketsound_glyph)
            .setColor(getColor(R.color.brand_electric))
            .setContentIntent(open)
            .addAction(R.drawable.ic_stop, getString(R.string.action_stop), stop)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }
}
