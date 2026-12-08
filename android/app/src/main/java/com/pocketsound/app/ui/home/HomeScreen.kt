package com.pocketsound.app.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WifiFind
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pocketsound.app.R
import com.pocketsound.app.model.ConnectionState
import com.pocketsound.app.protocol.PspProtocol
import com.pocketsound.app.ui.PrefsUi
import com.pocketsound.app.ui.StreamUi
import com.pocketsound.app.ui.components.InfoBanner
import com.pocketsound.app.ui.components.SectionCard
import com.pocketsound.app.ui.components.SwitchRow
import com.pocketsound.app.ui.components.animationsDisabled
import com.pocketsound.app.ui.theme.LocalStatusColors
import com.pocketsound.app.ui.theme.brandBrush
import kotlinx.coroutines.delay

private data class Target(val ip: String, val name: String)

@Composable
fun HomeScreen(
    stream: StreamUi,
    prefs: PrefsUi,
    onConnect: (ip: String, name: String) -> Unit,
    onDisconnect: () -> Unit,
    onSearchAgain: () -> Unit,
    onPcVolume: (Int) -> Unit,
    onMic: (Boolean) -> Unit,
    onOpenSetupHelp: () -> Unit,
) {
    val m = stream.metrics
    val view = LocalView.current
    var selectedIp by rememberSaveable { mutableStateOf(prefs.lastServerIp) }
    var showManual by remember { mutableStateOf(false) }

    // The PC the big button connects to: the one picked in the list, else the last one used.
    val target: Target? = run {
        val picked = stream.servers.firstOrNull { it.ip == selectedIp }
        when {
            picked != null -> Target(picked.ip, picked.serverName)
            stream.servers.size == 1 -> stream.servers[0].let { Target(it.ip, it.serverName) }
            selectedIp.isNotBlank() -> Target(selectedIp, if (selectedIp == prefs.lastServerIp) prefs.lastServerName else "")
            else -> null
        }
    }
    val pcName = prefs.lastServerName.ifBlank { m.serverIp }

    fun haptic() {
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // --- Connect control and status --------------------------------------------------
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ConnectButton(
                state = stream.state,
                enabled = stream.isActive || target != null,
                connectLabel = target?.let { stringResource(R.string.cd_connect_to, it.name.ifBlank { it.ip }) }
                    ?: stringResource(R.string.cd_connect_no_pc),
                onClick = {
                    haptic()
                    if (stream.isActive) onDisconnect() else target?.let { onConnect(it.ip, it.name) }
                },
            )
            StatusLine(stream.state, pcName)
        }

        ConnectingHint(stream.state)

        if (stream.state == ConnectionState.CONNECTED) {
            NowPlaying(stream)
            if (m.isBluetooth) {
                InfoBanner(
                    icon = Icons.Filled.Bluetooth,
                    title = stringResource(R.string.bt_hint_title),
                    body = stringResource(R.string.bt_hint_body, m.playbackLatencyMs.toInt()),
                )
            }
        }

        // --- PC list ------------------------------------------------------------------------
        if (!stream.isActive) {
            PcList(
                stream = stream,
                selectedIp = target?.ip ?: "",
                onSelect = { selectedIp = it },
                onSearchAgain = onSearchAgain,
                onManual = { showManual = true },
                onOpenSetupHelp = onOpenSetupHelp,
            )
        }

        // --- PC controls (only what this server supports) -----------------------------------
        if (stream.serverHasVolume || stream.serverHasMic) {
            PcControls(stream, onPcVolume, onMic)
        }
    }

    if (showManual) {
        ManualAddressDialog(
            initial = prefs.lastServerIp,
            onDismiss = { showManual = false },
            onConnect = { ip ->
                showManual = false
                selectedIp = ip
                haptic()
                onConnect(ip, "")
            },
        )
    }
}

@Composable
private fun ConnectButton(state: ConnectionState, enabled: Boolean, connectLabel: String, onClick: () -> Unit) {
    val active = state != ConnectionState.DISCONNECTED
    val busy = state == ConnectionState.CONNECTING || state == ConnectionState.RECONNECTING
    val pulse = if (busy && !animationsDisabled()) {
        val t = rememberInfiniteTransition(label = "pulse")
        t.animateFloat(1f, 1.06f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse").value
    } else 1f
    val stopLabel = stringResource(R.string.cd_stop)

    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(6.dp, brandBrush()),
        modifier = Modifier
            .size(148.dp)
            .scale(pulse)
            .semantics {
                contentDescription = if (active) stopLabel else connectLabel
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            // The button's own description says it all; hide the visible label from TalkBack.
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clearAndSetSemantics {}) {
                Icon(
                    if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                )
                Text(
                    stringResource(if (active) R.string.action_stop else R.string.action_connect),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun StatusLine(state: ConnectionState, pc: String) {
    val colors = LocalStatusColors.current
    val (icon: ImageVector, tint, text) = when (state) {
        ConnectionState.CONNECTED -> Triple(Icons.Filled.CheckCircle, colors.good, stringResource(R.string.status_playing, pc))
        ConnectionState.CONNECTING -> Triple(Icons.Filled.Sync, colors.busy, stringResource(R.string.status_connecting, pc))
        ConnectionState.RECONNECTING -> Triple(Icons.Filled.Sync, colors.busy, stringResource(R.string.status_reconnecting, pc))
        ConnectionState.DISCONNECTED -> Triple(Icons.Outlined.Circle, colors.idle, stringResource(R.string.status_disconnected))
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        // weight(fill = false): wraps next to the icon instead of pushing it to the edge.
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
    }
}

/** After a few seconds without an answer, say what to check. */
@Composable
private fun ConnectingHint(state: ConnectionState) {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        slow = false
        if (state == ConnectionState.CONNECTING || state == ConnectionState.RECONNECTING) {
            delay(6000)
            slow = true
        }
    }
    if (slow) {
        InfoBanner(
            icon = Icons.Filled.ErrorOutline,
            title = stringResource(R.string.slow_title),
            body = stringResource(R.string.slow_body),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NowPlaying(stream: StreamUi) {
    val m = stream.metrics
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InfoChip(stringResource(R.string.chip_latency, m.totalEstimatedLatencyMs.toInt()))
        InfoChip(m.outputDeviceName, if (m.isBluetooth) Icons.Filled.Bluetooth else Icons.Filled.VolumeUp)
        InfoChip(
            if (m.isAutoBitrate) stringResource(R.string.chip_quality_auto, m.bitrateKbps)
            else stringResource(R.string.chip_quality, m.bitrateKbps)
        )
    }
}

@Composable
private fun PcList(
    stream: StreamUi,
    selectedIp: String,
    onSelect: (String) -> Unit,
    onSearchAgain: () -> Unit,
    onManual: () -> Unit,
    onOpenSetupHelp: () -> Unit,
) {
    SectionCard(title = stringResource(R.string.pcs_title), icon = Icons.Filled.Computer) {
        if (stream.servers.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.WifiFind, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.pcs_searching), style = MaterialTheme.typography.bodyLarge)
            }
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.pcs_empty_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onOpenSetupHelp, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.pcs_setup_help))
            }
        } else {
            stream.servers.forEach { srv ->
                val selected = srv.ip == selectedIp
                val platform = platformName(stream, srv)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(srv.ip) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(srv.serverName.ifBlank { srv.ip }, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            listOfNotNull(srv.ip, platform).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onSearchAgain, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.pcs_search_again))
            }
            OutlinedButton(onClick = onManual, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.pcs_enter_address))
            }
        }
    }
}

@Composable
private fun platformName(stream: StreamUi, srv: PspProtocol.DiscoveredServer): String? =
    if (stream.isActive && stream.metrics.serverIp == srv.ip) when (stream.metrics.serverPlatform) {
        PspProtocol.PLATFORM_WINDOWS -> stringResource(R.string.platform_windows)
        PspProtocol.PLATFORM_LINUX -> stringResource(R.string.platform_linux)
        else -> null
    } else null

@Composable
private fun PcControls(stream: StreamUi, onPcVolume: (Int) -> Unit, onMic: (Boolean) -> Unit) {
    val context = LocalContext.current
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onMic(true)
    }
    SectionCard(title = stringResource(R.string.pc_controls_title), icon = Icons.Filled.Computer) {
        if (stream.serverHasVolume) {
            var volume by remember { mutableFloatStateOf(stream.metrics.volumePercent.toFloat()) }
            val volumeLabel = stringResource(R.string.pc_volume)
            val valueText = stringResource(R.string.percent, volume.toInt())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(volumeLabel, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(valueText, style = MaterialTheme.typography.bodyLarge)
            }
            Slider(
                value = volume,
                onValueChange = { volume = it },
                onValueChangeFinished = { onPcVolume(volume.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier.semantics { contentDescription = volumeLabel; stateDescription = valueText },
            )
            if (stream.callActive && stream.callDucking) {
                Text(stringResource(R.string.pc_volume_ducked), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (stream.serverHasMic) {
            SwitchRow(
                title = stringResource(R.string.mic_title),
                summary = stringResource(R.string.mic_summary),
                icon = Icons.Filled.Mic,
                checked = stream.micOn,
                onCheckedChange = { on ->
                    if (on && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED
                    ) micPermission.launch(Manifest.permission.RECORD_AUDIO) else onMic(on)
                },
            )
            if (stream.micOn) {
                LinearProgressIndicator(
                    progress = { stream.micLevel.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ManualAddressDialog(initial: String, onDismiss: () -> Unit, onConnect: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val valid = text.trim().matches(Regex("""^[A-Za-z0-9.\-:]+$"""))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.manual_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.manual_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.manual_label)) },
                    placeholder = { Text("192.168.1.20") },
                    singleLine = true,
                    isError = text.isNotBlank() && !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConnect(text.trim()) }, enabled = valid) { Text(stringResource(R.string.action_connect)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** A read-only chip: looks like an outlined chip but isn't a button. */
@Composable
private fun InfoChip(text: String, icon: ImageVector? = null) {
    Surface(
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}
