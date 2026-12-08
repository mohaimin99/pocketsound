package com.pocketsound.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketsound.app.ui.PocketSoundApp
import com.pocketsound.app.ui.PocketSoundViewModel
import com.pocketsound.app.ui.onboarding.OnboardingScreen
import com.pocketsound.app.ui.theme.PocketSoundTheme
import com.pocketsound.app.ui.theme.ThemeMode

class MainActivity : ComponentActivity() {

    private val vm: PocketSoundViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val prefs by vm.prefs.collectAsStateWithLifecycle()
            val dark = when (prefs.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            // Debug builds only: `adb shell am start ... --ef font_scale 2.0` previews large text
            // without changing the phone's settings.
            val density = LocalDensity.current
            val testScale = if (BuildConfig.DEBUG) intent.getFloatExtra("font_scale", 0f) else 0f
            val scaledDensity = if (testScale > 0f) Density(density.density, testScale) else density
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                PocketSoundTheme(dark = dark, dynamicColor = prefs.dynamicColor) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        if (!prefs.onboardingDone) {
                            Box(Modifier.safeDrawingPadding()) { OnboardingScreen(onDone = vm::finishOnboarding) }
                        } else {
                            LaunchedEffect(Unit) { vm.maybeAutoConnect() }
                            PocketSoundApp(vm)
                        }
                    }
                }
            }
        }
    }
}
