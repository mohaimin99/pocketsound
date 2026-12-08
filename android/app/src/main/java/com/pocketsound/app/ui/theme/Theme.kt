package com.pocketsound.app.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Brand colours, measured from the logo. See branding/BRAND.md. */
object Brand {
    val Abyss = Color(0xFF010322)
    val Navy = Color(0xFF0B105E)
    val Indigo = Color(0xFF150B74)
    val Royal = Color(0xFF00399B)
    val Electric = Color(0xFF0C56FF)
    val Cyan = Color(0xFF0FC7FE)
    val Violet = Color(0xFF5E2DDC)
    val Orchid = Color(0xFFA73EFD)
    val Mist = Color(0xFFEEF1FC)
    val Lavender = Color(0xFFCBD6FD)

    // UI tints that stay readable on dark surfaces (BRAND.md, "UI tints").
    val Sky = Color(0xFF8FB0FF)
    val Lilac = Color(0xFFC8A6FF)
    val Deep = Color(0xFF11174A)

    /** Cyan → Electric → Violet → Orchid, as in the logo's waves. Accents only. */
    val gradient = listOf(Cyan, Electric, Violet, Orchid)
}

private val DarkColors = darkColorScheme(
    primary = Brand.Sky,
    onPrimary = Color(0xFF02144A),
    primaryContainer = Color(0xFF1C3A9E),
    onPrimaryContainer = Color(0xFFDCE4FF),
    secondary = Brand.Lilac,
    onSecondary = Color(0xFF2A0E63),
    secondaryContainer = Color(0xFF3E2290),
    onSecondaryContainer = Color(0xFFEADDFF),
    tertiary = Brand.Cyan,
    onTertiary = Color(0xFF00313F),
    tertiaryContainer = Color(0xFF004D63),
    onTertiaryContainer = Color(0xFFC0EDFF),
    background = Color(0xFF04072A),
    onBackground = Brand.Mist,
    surface = Color(0xFF04072A),
    onSurface = Brand.Mist,
    surfaceVariant = Color(0xFF1C245E),
    onSurfaceVariant = Brand.Lavender,
    surfaceTint = Brand.Sky,
    surfaceContainerLowest = Brand.Abyss,
    surfaceContainerLow = Color(0xFF0A0F38),
    surfaceContainer = Brand.Deep,
    surfaceContainerHigh = Color(0xFF171E55),
    surfaceContainerHighest = Color(0xFF1E2662),
    surfaceBright = Color(0xFF242C69),
    surfaceDim = Color(0xFF04072A),
    outline = Color(0xFF8A93C8),
    outlineVariant = Color(0xFF323B78),
    inverseSurface = Brand.Mist,
    inverseOnSurface = Brand.Navy,
    inversePrimary = Brand.Electric,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    scrim = Color.Black,
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1449E0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FF),
    onPrimaryContainer = Color(0xFF001551),
    secondary = Brand.Violet,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEADDFF),
    onSecondaryContainer = Color(0xFF22005D),
    tertiary = Color(0xFF00677F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFBCE9FF),
    onTertiaryContainer = Color(0xFF001F28),
    background = Color(0xFFF8F9FF),
    onBackground = Brand.Navy,
    surface = Color(0xFFF8F9FF),
    onSurface = Brand.Navy,
    surfaceVariant = Color(0xFFE1E5F8),
    onSurfaceVariant = Color(0xFF3F4675),
    surfaceTint = Color(0xFF1449E0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF2F4FE),
    surfaceContainer = Color(0xFFECEFFC),
    surfaceContainerHigh = Color(0xFFE6E9F8),
    surfaceContainerHighest = Color(0xFFE0E4F5),
    surfaceBright = Color(0xFFF8F9FF),
    surfaceDim = Color(0xFFD8DCEE),
    outline = Color(0xFF6E76A6),
    outlineVariant = Color(0xFFC3C8E3),
    inverseSurface = Brand.Navy,
    inverseOnSurface = Brand.Mist,
    inversePrimary = Brand.Sky,
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    scrim = Color.Black,
)

val PocketShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Colours for states, each paired with an icon and a word wherever it is shown. */
@Immutable
data class StatusColors(val good: Color, val busy: Color, val idle: Color)

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(good = Color(0xFF6FE3A6), busy = Color(0xFFFFCB6B), idle = Color(0xFF8A93C8))
}

private val DarkStatus = StatusColors(good = Color(0xFF6FE3A6), busy = Color(0xFFFFCB6B), idle = Color(0xFF8A93C8))
private val LightStatus = StatusColors(good = Color(0xFF006D3D), busy = Color(0xFF7A5300), idle = Color(0xFF5A6290))

enum class ThemeMode { SYSTEM, DARK, LIGHT }

@Composable
fun PocketSoundTheme(
    dark: Boolean,
    dynamicColor: Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalStatusColors provides if (dark) DarkStatus else LightStatus
    ) {
        MaterialTheme(colorScheme = colors, shapes = PocketShapes, content = content)
    }
}

fun brandBrush(): Brush = Brush.linearGradient(Brand.gradient)
