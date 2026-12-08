package com.pocketsound.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketsound.app.R
import com.pocketsound.app.ui.home.HomeScreen
import com.pocketsound.app.ui.settings.REPO_URL
import com.pocketsound.app.ui.settings.SettingsScreen
import com.pocketsound.app.ui.sound.SoundScreen
import com.pocketsound.app.ui.stats.StatsScreen

enum class Tab(val label: Int, val selected: ImageVector, val unselected: ImageVector) {
    HOME(R.string.tab_home, Icons.Filled.Home, Icons.Outlined.Home),
    SOUND(R.string.tab_sound, Icons.Filled.Tune, Icons.Outlined.Tune),
    STATS(R.string.tab_stats, Icons.Filled.Insights, Icons.Outlined.Insights),
    SETTINGS(R.string.tab_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketSoundApp(vm: PocketSoundViewModel) {
    val stream by vm.stream.collectAsStateWithLifecycle()
    val eq by vm.eq.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val uri = LocalUriHandler.current

    BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Box(Modifier.semantics { heading() }) {
                    if (tab == Tab.HOME) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(painterResource(R.drawable.brand_logo), contentDescription = null, modifier = Modifier.size(32.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.app_name))
                        }
                    } else {
                        Text(stringResource(tab.label))
                    }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (!wide) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(if (tab == t) t.selected else t.unselected, contentDescription = null) },
                            label = { NavLabel(stringResource(t.label)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            if (wide) {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Spacer(Modifier.height(8.dp))
                    Tab.entries.forEach { t ->
                        NavigationRailItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(if (tab == t) t.selected else t.unselected, contentDescription = null) },
                            label = { NavLabel(stringResource(t.label)) },
                        )
                    }
                }
            }
            // Each tab keeps its own scroll position.
            val scroll = key(tab) { rememberScrollState() }
            Box(
                Modifier.weight(1f).fillMaxSize().verticalScroll(scroll),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp)) {
                    when (tab) {
                        Tab.HOME -> HomeScreen(
                            stream = stream,
                            prefs = prefs,
                            onConnect = vm::connect,
                            onDisconnect = vm::disconnect,
                            onSearchAgain = vm::searchAgain,
                            onPcVolume = vm::setPcVolume,
                            onMic = vm::setMic,
                            onOpenSetupHelp = { uri.openUri("$REPO_URL#building") },
                        )
                        Tab.SOUND -> SoundScreen(
                            prefs = prefs,
                            eq = eq,
                            onLowLatency = vm::setLowLatency,
                            onEqEnabled = vm::setEqEnabled,
                            onPreset = vm::setPreset,
                            onBass = vm::setBass,
                            onBand = vm::setBand,
                        )
                        Tab.STATS -> StatsScreen(stream)
                        Tab.SETTINGS -> SettingsScreen(
                            prefs = prefs,
                            stream = stream,
                            onAutoBitrate = vm::setAutoBitrate,
                            onBitrate = vm::setBitrate,
                            onAutoConnect = vm::setAutoConnect,
                            onUsbAccessory = vm::setUsbAccessory,
                            onCallDucking = vm::setCallDucking,
                            onThemeMode = vm::setThemeMode,
                            onDynamicColor = vm::setDynamicColor,
                            onShowIntro = vm::showOnboardingAgain,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Navigation labels grow with the font size up to 1.5x, then stop, so "Settings" never splits
 * across lines in a quarter-width slot. Screen content still follows the full system size.
 */
@Composable
private fun NavLabel(text: String) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale.coerceAtMost(1.5f))) {
        Text(text, maxLines = 1)
    }
}
