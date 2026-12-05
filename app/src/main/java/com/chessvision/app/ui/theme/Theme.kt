package com.chessvision.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BackgroundDark = Color(0xFF0E1116)
val SurfaceDark = Color(0xFF161B22)
val SurfaceVariantDark = Color(0xFF1F2630)
val PrimaryAccent = Color(0xFF4ADE80)
val OnPrimaryDark = Color(0xFF06210F)
val TextPrimary = Color(0xFFF0F6FC)
val TextSecondary = Color(0xFF8B949E)
val BorderSubtle = Color(0xFF2B323D)
val StatusOffline = Color(0xFFEF4444)
val StatusInitializing = Color(0xFFF59E0B)

val BoardLightSquare = Color(0xFF333C4A)
val BoardDarkSquare = Color(0xFF1C222B)

private val ChessVisionColorScheme = darkColorScheme(
    primary = PrimaryAccent,
    onPrimary = OnPrimaryDark,
    secondary = SurfaceVariantDark,
    onSecondary = TextPrimary,
    background = BackgroundDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    error = StatusOffline
)

/**
 * Minimalist dark Material 3 theme for ChessVision.
 */
@Composable
fun ChessVisionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ChessVisionColorScheme,
        content = content
    )
}
