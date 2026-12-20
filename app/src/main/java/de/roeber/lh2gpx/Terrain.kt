package de.roeber.lh2gpx

import androidx.compose.material3.*
import androidx.compose.ui.graphics.Color

// Same palette as dist/tokens.css and LHTheme on iOS.
fun terrainColors(dark: Boolean): ColorScheme {
    val accent = if (dark) Color(0xFF6FD08F) else Color(0xFF1F5E3A)
    val paper = if (dark) Color(0xFF0F1611) else Color(0xFFF6F1E6)
    val surface = if (dark) Color(0xFF18211A) else Color.White
    val ink = if (dark) Color(0xFFEEF0E6) else Color(0xFF1E2A1C)
    val muted = if (dark) Color(0xFFA9B3A2) else Color(0xFF56604F)
    val soft = if (dark) Color(0xFF1F3A27) else Color(0xFFDCEBDD)
    val scheme = if (dark) darkColorScheme() else lightColorScheme()
    return scheme.copy(
        primary = accent, onPrimary = if (dark) Color(0xFF08140C) else Color.White,
        secondary = accent, primaryContainer = soft, onPrimaryContainer = ink,
        secondaryContainer = soft, onSecondaryContainer = ink,
        background = paper, onBackground = ink, surface = surface, onSurface = ink,
        surfaceContainer = surface, surfaceContainerLow = surface, surfaceContainerHigh = surface,
        surfaceContainerHighest = surface, surfaceTint = accent,
        surfaceVariant = if (dark) Color(0xFF212C23) else Color(0xFFF1E9D8),
        onSurfaceVariant = muted, outline = muted,
        outlineVariant = if (dark) Color(0xFF2C3A2E) else Color(0xFFE3D8C0),
        error = if (dark) Color(0xFFFF9A85) else Color(0xFFA3321F)
    )
}
