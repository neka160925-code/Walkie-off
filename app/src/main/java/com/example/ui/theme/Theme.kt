package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val DarkCyberPitchScheme = darkColorScheme(
    primary = NeonEmerald,
    onPrimary = PitchBlack,
    primaryContainer = NeonEmeraldContainer,
    onPrimaryContainer = NeonEmerald,
    secondary = CyberCyan,
    onSecondary = PitchBlack,
    secondaryContainer = CyberCyanContainer,
    onSecondaryContainer = CyberCyan,
    tertiary = TacticalAmber,
    onTertiary = PitchBlack,
    tertiaryContainer = TacticalAmberContainer,
    onTertiaryContainer = TacticalAmber,
    error = TacticalCrimson,
    onError = TextPrimary,
    errorContainer = TacticalCrimsonContainer,
    onErrorContainer = TacticalCrimson,
    background = PitchBlack,
    onBackground = TextPrimary,
    surface = PitchSurface,
    onSurface = TextPrimary,
    surfaceVariant = PitchSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = PitchSurfaceBorder,
    outlineVariant = ColorTokens.SubtleDivider
)

object ColorTokens {
    val SubtleDivider = androidx.compose.ui.graphics.Color(0xFF1D2835)
}

@Composable
fun RadioLinkTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = DarkCyberPitchScheme,
        typography = Typography,
        content = content
    )
}
