package com.mindful.app.presentation.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

private val AimhLightColorScheme = lightColorScheme(
    primary = AimhPrimary,
    onPrimary = AimhOnPrimary,
    primaryContainer = AimhPrimaryContainer,
    onPrimaryContainer = AimhOnPrimaryContainer,
    secondary = AimhSecondary,
    onSecondary = AimhOnSecondary,
    secondaryContainer = AimhSecondaryContainer,
    onSecondaryContainer = AimhOnSecondaryContainer,
    tertiary = AimhTertiary,
    onTertiary = AimhOnTertiary,
    tertiaryContainer = AimhTertiaryContainer,
    onTertiaryContainer = AimhOnTertiaryContainer,
    background = AimhBackground,
    onBackground = AimhOnBackground,
    surface = AimhSurface,
    onSurface = AimhOnSurface,
    surfaceVariant = AimhSurfaceVariant,
    onSurfaceVariant = AimhOnSurfaceVariant,
    outline = AimhOutline
)

private val AimhDarkColorScheme = darkColorScheme(
    primary = AimhDarkPrimary,
    onPrimary = AimhDarkOnPrimary,
    primaryContainer = AimhDarkPrimaryContainer,
    onPrimaryContainer = AimhDarkOnPrimaryContainer,
    secondary = AimhDarkSecondary,
    onSecondary = AimhDarkOnSecondary,
    secondaryContainer = AimhDarkSecondaryContainer,
    onSecondaryContainer = AimhDarkOnSecondaryContainer,
    tertiary = AimhDarkTertiary,
    onTertiary = AimhDarkOnTertiary,
    tertiaryContainer = AimhDarkTertiaryContainer,
    onTertiaryContainer = AimhDarkOnTertiaryContainer,
    background = AimhDarkBackground,
    onBackground = AimhDarkOnBackground,
    surface = AimhDarkSurface,
    onSurface = AimhDarkOnSurface,
    surfaceVariant = AimhDarkSurfaceVariant,
    onSurfaceVariant = AimhDarkOnSurfaceVariant,
    outline = AimhDarkOutline
)

@Composable
fun AimhTheme(
    useDarkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val mindpulseColors = if (useDarkTheme) MindpulseDarkColors else MindpulseLightColors

    CompositionLocalProvider(LocalMindpulseColors provides mindpulseColors) {
        MaterialTheme(
            colorScheme = if (useDarkTheme) AimhDarkColorScheme else AimhLightColorScheme,
            typography = AimhTypography,
            shapes = AimhShapes,
            content = content
        )
    }
}
