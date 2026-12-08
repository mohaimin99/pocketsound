package com.pocketsound.app.ui.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pocketsound.app.R
import com.pocketsound.app.model.ConnectionState
import com.pocketsound.app.protocol.PspProtocol
import com.pocketsound.app.ui.StreamUi
import com.pocketsound.app.ui.components.SectionCard
import com.pocketsound.app.ui.components.StatRow
import java.text.NumberFormat
import java.util.Locale

@Composable
fun StatsScreen(stream: StreamUi) {
    val m = stream.metrics
    if (stream.state == ConnectionState.DISCONNECTED) {
        SectionCard(title = stringResource(R.string.stats_title), icon = Icons.Filled.Insights) {
            Text(stringResource(R.string.stats_empty), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val n = NumberFormat.getIntegerInstance()
    var details by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionCard(title = stringResource(R.string.stats_latency), icon = Icons.Filled.Timer) {
            StatRow(stringResource(R.string.stats_total), ms(m.totalEstimatedLatencyMs))
            StatRow(stringResource(R.string.stats_network), ms(m.networkRttMs / 2))
            StatRow(stringResource(R.string.stats_buffer), ms(m.jitterBufferMs))
            StatRow(stringResource(R.string.stats_output), ms(m.playbackLatencyMs))
            StatRow(stringResource(R.string.stats_device), m.outputDeviceName)
            Text(stringResource(R.string.stats_latency_note), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = stringResource(R.string.stats_reliability), icon = Icons.Filled.NetworkCheck) {
            StatRow(stringResource(R.string.stats_received), n.format(m.packetsReceived))
            StatRow(stringResource(R.string.stats_lost),
                String.format(Locale.getDefault(), "%s (%.2f %%)", n.format(m.packetsLost), m.packetLossPercent))
            StatRow(stringResource(R.string.stats_recovered), n.format(m.fecRecoveredFrames))
            StatRow(stringResource(R.string.stats_concealed), n.format(m.concealedFrames))
            StatRow(stringResource(R.string.stats_underruns), n.format(m.audioUnderruns))
        }

        SectionCard(title = stringResource(R.string.stats_connection), icon = Icons.Filled.Tune) {
            StatRow(stringResource(R.string.stats_pc), m.serverIp)
            StatRow(stringResource(R.string.stats_pc_system), when (m.serverPlatform) {
                PspProtocol.PLATFORM_WINDOWS -> stringResource(R.string.platform_windows)
                PspProtocol.PLATFORM_LINUX -> stringResource(R.string.platform_linux)
                else -> stringResource(R.string.unknown)
            })
            StatRow(stringResource(R.string.stats_link), m.transportType)
            StatRow(stringResource(R.string.stats_quality),
                if (m.isAutoBitrate) stringResource(R.string.chip_quality_auto, m.bitrateKbps)
                else stringResource(R.string.chip_quality, m.bitrateKbps))

            TextButton(onClick = { details = !details }, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(if (details) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
                Text(stringResource(if (details) R.string.stats_hide_details else R.string.stats_show_details))
            }
            if (details) {
                StatRow(stringResource(R.string.stats_jitter), String.format(Locale.getDefault(), "%.1f ms", m.jitterMs))
                StatRow(stringResource(R.string.stats_target), ms(m.jitterTargetMs))
                StatRow(stringResource(R.string.stats_rtt), ms(m.networkRttMs))
                StatRow(stringResource(R.string.stats_format),
                    stringResource(R.string.stats_format_value, m.sampleRate / 1000, m.channels))
                StatRow(stringResource(R.string.stats_exclusive),
                    stringResource(if (m.isExclusiveOutput) R.string.yes else R.string.no))
            }
        }
    }
}

@Composable
private fun ms(v: Double): String = stringResource(R.string.ms, v.toInt())
