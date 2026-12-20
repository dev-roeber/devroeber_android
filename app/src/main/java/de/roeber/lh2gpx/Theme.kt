package de.roeber.lh2gpx

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Hell"),
    DARK("dark", "Dunkel");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

// LH2GPX „Gelände“ Design Tokens (aligned with LH2GPX_Webseite/dist/tokens.css & iOS LHTheme)
object GelaendeColors {
    val HeroStart = Color(0xFF103E31)
    val HeroEnd = Color(0xFF1F5E3A)
    val HeatLight = Color(0xFFD2491A)
    val HeatDark = Color(0xFFFF8A4C)
    val SyncLight = Color(0xFF0F6E7A)
    val SyncDark = Color(0xFF5CC6D0)
}

private val GelaendeLightScheme = lightColorScheme(
    primary = Color(0xFF1F5E3A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCEBDD),
    onPrimaryContainer = Color(0xFF1F5E3A),
    secondary = Color(0xFF0F6E7A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCEBDD),
    onSecondaryContainer = Color(0xFF1E2A1C),
    tertiary = Color(0xFFD2491A),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F1E6),
    onBackground = Color(0xFF1E2A1C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1E2A1C),
    surfaceVariant = Color(0xFFF1E9D8),
    onSurfaceVariant = Color(0xFF56604F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF8F1),
    surfaceContainer = Color(0xFFF6F1E6),
    surfaceContainerHigh = Color(0xFFF1E9D8),
    surfaceContainerHighest = Color(0xFFE8DFCD),
    outline = Color(0xFFE3D8C0),
    outlineVariant = Color(0xFFE3D8C0),
    error = Color(0xFFA3321F),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE7E0),
    onErrorContainer = Color(0xFFA3321F)
)

private val GelaendeDarkScheme = darkColorScheme(
    primary = Color(0xFF6FD08F),
    onPrimary = Color(0xFF08140C),
    primaryContainer = Color(0xFF1F3A27),
    onPrimaryContainer = Color(0xFF8FE0A8),
    secondary = Color(0xFF5CC6D0),
    onSecondary = Color(0xFF08140C),
    secondaryContainer = Color(0xFF1F3A27),
    onSecondaryContainer = Color(0xFFEEF0E6),
    tertiary = Color(0xFFFF8A4C),
    onTertiary = Color(0xFF08140C),
    background = Color(0xFF0F1611),
    onBackground = Color(0xFFEEF0E6),
    surface = Color(0xFF18211A),
    onSurface = Color(0xFFEEF0E6),
    surfaceVariant = Color(0xFF212C23),
    onSurfaceVariant = Color(0xFFA9B3A2),
    surfaceContainerLowest = Color(0xFF0C120E),
    surfaceContainerLow = Color(0xFF141C16),
    surfaceContainer = Color(0xFF18211A),
    surfaceContainerHigh = Color(0xFF212C23),
    surfaceContainerHighest = Color(0xFF29362B),
    outline = Color(0xFF2C3A2E),
    outlineVariant = Color(0xFF2C3A2E),
    error = Color(0xFFFF9A85),
    onError = Color(0xFF2B0E09),
    errorContainer = Color(0xFF3A1D17),
    onErrorContainer = Color(0xFFFF9A85)
)

@Composable
fun GelaendeTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (dark) GelaendeDarkScheme else GelaendeLightScheme,
        content = content
    )
}
