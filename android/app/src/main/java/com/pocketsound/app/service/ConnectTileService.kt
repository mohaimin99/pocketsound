package com.pocketsound.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pocketsound.app.MainActivity
import com.pocketsound.app.R
import com.pocketsound.app.model.ConnectionState
import com.pocketsound.app.settings.AppSettings

/** Quick Settings tile: one tap connects to the last PC, another tap stops. */
class ConnectTileService : TileService() {

    private var service: AudioReceiverService? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? AudioReceiverService.LocalBinder)?.getService()
            refresh()
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null }
    }

    override fun onStartListening() {
        super.onStartListening()
        // Bind without creating: if the service isn't running we are simply idle.
        bindService(Intent(this, AudioReceiverService::class.java), connection, 0)
        refresh()
    }

    override fun onStopListening() {
        runCatching { unbindService(connection) }
        service = null
        super.onStopListening()
    }

    private fun state(): ConnectionState =
        service?.metrics?.value?.connectionState ?: ConnectionState.DISCONNECTED

    override fun onClick() {
        super.onClick()
        if (state() != ConnectionState.DISCONNECTED) {
            AudioReceiverService.stop(this)
        } else if (AppSettings.get(this).lastServerIp.value.isBlank()) {
            openApp()  // nothing to reconnect to yet
        } else {
            runCatching { AudioReceiverService.start(this) }.onFailure { openApp() }
        }
        qsTile?.let { it.state = Tile.STATE_ACTIVE; it.updateTile() }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val settings = AppSettings.get(this)
        val pc = settings.lastServerName.value.ifBlank { settings.lastServerIp.value }
        val st = state()
        tile.icon = Icon.createWithResource(this, R.drawable.ic_pocketsound_glyph)
        tile.label = getString(R.string.app_name)
        tile.state = if (st == ConnectionState.DISCONNECTED) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (st) {
                ConnectionState.CONNECTED -> getString(R.string.tile_playing)
                ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> getString(R.string.status_connecting_short)
                ConnectionState.DISCONNECTED -> pc.ifBlank { getString(R.string.tile_no_pc) }
            }
        }
        tile.updateTile()
    }
}
