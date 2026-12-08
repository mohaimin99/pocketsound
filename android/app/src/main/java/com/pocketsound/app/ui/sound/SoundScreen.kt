package com.pocketsound.app.ui.sound

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.pocketsound.app.R
import com.pocketsound.app.dsp.DspEqualizerEngine.Preset
import com.pocketsound.app.ui.EqUi
import com.pocketsound.app.ui.PrefsUi
import com.pocketsound.app.ui.components.SectionCard
import com.pocketsound.app.ui.components.SwitchRow
import java.util.Locale

@Composable
fun SoundScreen(
    prefs: PrefsUi,
    eq: EqUi,
    onLowLatency: (Boolean) -> Unit,
    onEqEnabled: (Boolean) -> Unit,
    onPreset: (Preset) -> Unit,
    onBass: (Int) -> Unit,
    onBand: (Int, Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        LatencyModeCard(prefs.lowLatency, onLowLatency)
        EqualizerCard(eq, onEqEnabled, onPreset, onBass, onBand)
    }
}

@Composable
private fun LatencyModeCard(lowLatency: Boolean, onChange: (Boolean) -> Unit) {
    SectionCard(title = stringResource(R.string.latency_mode_title), icon = Icons.Filled.Speed) {
        Column(Modifier.selectableGroup()) {
            ModeOption(
                selected = lowLatency,
                title = stringResource(R.string.mode_low_title),
                body = stringResource(R.string.mode_low_body),
                onClick = { onChange(true) },
            )
            ModeOption(
                selected = !lowLatency,
                title = stringResource(R.string.mode_stable_title),
                body = stringResource(R.string.mode_stable_body),
                onClick = { onChange(false) },
            )
        }
    }
}

@Composable
private fun ModeOption(selected: Boolean, title: String, body: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun presetName(p: Preset): String = stringResource(
    when (p) {
        Preset.FLAT -> R.string.preset_flat
        Preset.GAMING_FPS -> R.string.preset_games
        Preset.BASS_BEAST -> R.string.preset_bass
        Preset.CINEMA_VOCAL -> R.string.preset_voice
    }
)

@Composable
private fun presetBody(p: Preset): String = stringResource(
    when (p) {
        Preset.FLAT -> R.string.preset_flat_body
        Preset.GAMING_FPS -> R.string.preset_games_body
        Preset.BASS_BEAST -> R.string.preset_bass_body
        Preset.CINEMA_VOCAL -> R.string.preset_voice_body
    }
)

private fun db(mb: Int) = String.format(Locale.getDefault(), "%+.1f dB", mb / 100f)
private fun hz(f: Int) = if (f >= 1000) "${f / 1000} kHz" else "$f Hz"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EqualizerCard(
    eq: EqUi,
    onEnabled: (Boolean) -> Unit,
    onPreset: (Preset) -> Unit,
    onBass: (Int) -> Unit,
    onBand: (Int, Int) -> Unit,
) {
    SectionCard(title = stringResource(R.string.eq_title), icon = Icons.Filled.Equalizer) {
        SwitchRow(
            title = stringResource(R.string.eq_enable),
            summary = stringResource(R.string.eq_enable_summary),
            checked = eq.enabled,
            onCheckedChange = onEnabled,
        )

        Text(stringResource(R.string.eq_presets), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Preset.entries.forEach { p ->
                FilterChip(
                    selected = eq.preset == p,
                    onClick = { onPreset(p) },
                    enabled = eq.enabled,
                    label = { Text(presetName(p)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Text(presetBody(eq.preset), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        // Bass boost: 0..1000 maps to 0..12 dB in the engine.
        val bassLabel = stringResource(R.string.eq_bass)
        LabeledSlider(
            label = bassLabel,
            value = eq.bass.toFloat(),
            range = 0f..1000f,
            enabled = eq.enabled,
            valueText = { String.format(Locale.getDefault(), "+%.1f dB", it / 1000f * 12f) },
            onCommit = { onBass(it.toInt()) },
        )

        Text(stringResource(R.string.eq_bands), style = MaterialTheme.typography.titleSmall)
        eq.bands.forEach { band ->
            LabeledSlider(
                label = hz(band.centerFreqHz),
                value = (eq.levels[band.index] ?: 0).toFloat(),
                range = band.minMilliBels.toFloat()..band.maxMilliBels.toFloat(),
                enabled = eq.enabled,
                valueText = { db(it.toInt()) },
                onCommit = { onBand(band.index, it.toInt()) },
            )
        }
        TextButton(onClick = { onPreset(Preset.FLAT) }, enabled = eq.enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.eq_reset))
        }
    }
}

/** Slider with its label and value above it; the value is applied when the finger lifts. */
@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    valueText: (Float) -> String,
    onCommit: (Float) -> Unit,
) {
    var local by remember { mutableFloatStateOf(value) }
    LaunchedEffect(value) { local = value }
    val shown = valueText(local)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(shown, style = MaterialTheme.typography.bodyLarge)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onCommit(local) },
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label; stateDescription = shown },
        )
    }
}
