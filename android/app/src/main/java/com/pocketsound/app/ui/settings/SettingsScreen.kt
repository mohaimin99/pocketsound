package com.pocketsound.app.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pocketsound.app.BuildConfig
import com.pocketsound.app.R
import com.pocketsound.app.settings.AppSettings
import com.pocketsound.app.ui.PrefsUi
import com.pocketsound.app.ui.StreamUi
import com.pocketsound.app.ui.components.SectionCard
import com.pocketsound.app.ui.components.SwitchRow
import com.pocketsound.app.ui.theme.ThemeMode

const val REPO_URL = "https://github.com/mohaimin99/pocketsound"

@Composable
fun SettingsScreen(
    prefs: PrefsUi,
    stream: StreamUi,
    onAutoBitrate: (Boolean) -> Unit,
    onBitrate: (Int) -> Unit,
    onAutoConnect: (Boolean) -> Unit,
    onUsbAccessory: (Boolean) -> Unit,
    onCallDucking: (Boolean) -> Unit,
    onThemeMode: (ThemeMode) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    onShowIntro: () -> Unit,
) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var showLicences by remember { mutableStateOf(false) }
    val phonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onCallDucking(granted)
    }
    val hasPhonePermission = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
        PackageManager.PERMISSION_GRANTED

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionCard(title = stringResource(R.string.set_quality), icon = Icons.Filled.GraphicEq) {
            SwitchRow(
                title = stringResource(R.string.set_auto_quality),
                summary = stringResource(R.string.set_auto_quality_summary),
                checked = prefs.autoBitrate,
                onCheckedChange = onAutoBitrate,
            )
            Column(Modifier.selectableGroup()) {
                AppSettings.BITRATES.forEach { kbps ->
                    RadioRow(
                        selected = !prefs.autoBitrate && prefs.bitrateKbps == kbps,
                        enabled = !prefs.autoBitrate,
                        text = when (kbps) {
                            320 -> stringResource(R.string.set_kbps_best, kbps)
                            128 -> stringResource(R.string.set_kbps_saver, kbps)
                            else -> stringResource(R.string.chip_quality, kbps)
                        },
                        onClick = { onBitrate(kbps) },
                    )
                }
            }
        }

        SectionCard(title = stringResource(R.string.set_connection), icon = Icons.Filled.Wifi) {
            SwitchRow(
                title = stringResource(R.string.set_auto_connect),
                summary = stringResource(R.string.set_auto_connect_summary),
                checked = prefs.autoConnect,
                onCheckedChange = onAutoConnect,
            )
            if (stream.serverHasUsb) {
                SwitchRow(
                    title = stringResource(R.string.set_usb),
                    summary = stringResource(R.string.set_usb_summary),
                    icon = Icons.Filled.Usb,
                    checked = stream.usbAccessory,
                    onCheckedChange = onUsbAccessory,
                )
            }
            SwitchRow(
                title = stringResource(R.string.set_ducking),
                summary = stringResource(R.string.set_ducking_summary),
                icon = Icons.Filled.Call,
                checked = stream.callDucking && hasPhonePermission,
                onCheckedChange = { on ->
                    if (on && !hasPhonePermission) phonePermission.launch(Manifest.permission.READ_PHONE_STATE)
                    else onCallDucking(on)
                },
            )
        }

        SectionCard(title = stringResource(R.string.set_appearance), icon = Icons.Filled.Palette) {
            Column(Modifier.selectableGroup()) {
                listOf(
                    ThemeMode.DARK to R.string.theme_dark,
                    ThemeMode.LIGHT to R.string.theme_light,
                    ThemeMode.SYSTEM to R.string.theme_system,
                ).forEach { (mode, label) ->
                    RadioRow(selected = prefs.themeMode == mode, text = stringResource(label), onClick = { onThemeMode(mode) })
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SwitchRow(
                    title = stringResource(R.string.set_dynamic),
                    summary = stringResource(R.string.set_dynamic_summary),
                    checked = prefs.dynamicColor,
                    onCheckedChange = onDynamicColor,
                )
            }
        }

        SectionCard(title = stringResource(R.string.set_about), icon = Icons.Filled.Info) {
            Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.about_credits), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinkButton(stringResource(R.string.about_source)) { uri.openUri(REPO_URL) }
            LinkButton(stringResource(R.string.about_licences)) { showLicences = true }
            LinkButton(stringResource(R.string.about_show_intro), onShowIntro)
        }
    }

    if (showLicences) {
        AlertDialog(
            onDismissRequest = { showLicences = false },
            title = { Text(stringResource(R.string.about_licences)) },
            text = {
                Text(
                    stringResource(R.string.licences_body),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { showLicences = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun RadioRow(selected: Boolean, text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LinkButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(text) }
}
