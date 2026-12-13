package de.cleandroid.pro.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianCanvas = Color(0xFF0B0E14)
val SlateSurface = Color(0xFF131822)
val SlateSurfaceHigh = Color(0xFF1B2230)
val SkyAccent = Color(0xFF38BDF8)
val EmeraldSafe = Color(0xFF22C55E)
val AmberReview = Color(0xFFF59E0B)
val CrimsonBlocked = Color(0xFFEF4444)

private val CleanDroidDarkScheme = darkColorScheme(
    primary = SkyAccent,
    onPrimary = Color(0xFF062030),
    secondary = EmeraldSafe,
    onSecondary = Color(0xFF052E16),
    tertiary = AmberReview,
    background = ObsidianCanvas,
    onBackground = Color(0xFFF1F5F9),
    surface = SlateSurface,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = SlateSurfaceHigh,
    onSurfaceVariant = Color(0xFF94A3B8),
    error = CrimsonBlocked,
    outline = Color(0xFF293347)
)

@Composable
fun CleanDroidTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CleanDroidDarkScheme,
        content = content
    )
}
