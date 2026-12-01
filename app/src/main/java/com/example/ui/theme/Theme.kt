package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val TideForgeDarkColorScheme = darkColorScheme(
    primary = OceanicCyan,
    onPrimary = AbyssalSlate,
    primaryContainer = OceanicCyanDark,
    onPrimaryContainer = IceWhite,
    secondary = ShallowReefTeal,
    onSecondary = AbyssalSlate,
    tertiary = BuoySafetyAmber,
    onTertiary = AbyssalSlate,
    background = AbyssalSlate,
    onBackground = IceWhite,
    surface = DeepHullNavy,
    onSurface = IceWhite,
    surfaceVariant = GlassPanelSurface,
    onSurfaceVariant = SeaMist,
    surfaceContainer = GlassPanelSurface,
    surfaceContainerHigh = GlassPanelElevated,
    outline = GlassHairlineBorder,
    outlineVariant = MutedSteel,
    error = StormCoral,
    onError = AbyssalSlate
)

@Composable
fun TideForgeTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = TideForgeDarkColorScheme,
        typography = TideForgeTypography,
        content = content
    )
}
