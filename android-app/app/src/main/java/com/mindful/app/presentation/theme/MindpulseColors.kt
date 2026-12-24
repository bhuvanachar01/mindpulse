package com.mindful.app.presentation.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Colours that carry meaning rather than style.
 *
 * They sit beside the Material scheme because Material has no slot for "this
 * is the respiration metric" or "this state is elevated".
 */
@Immutable
data class MindpulseColors(
    val heart: Color,
    val oxygen: Color,
    val respiration: Color,
    val skinConductance: Color,
    val ecg: Color,
    val calm: Color,
    val stateCalm: Color,
    val stateNormal: Color,
    val stateElevated: Color,
    val stateHigh: Color
)

val MindpulseLightColors = MindpulseColors(
    heart = MetricHeartLight,
    oxygen = MetricOxygenLight,
    respiration = MetricRespirationLight,
    skinConductance = MetricSkinConductanceLight,
    ecg = MetricEcgLight,
    calm = MetricCalmLight,
    stateCalm = StateCalmLight,
    stateNormal = StateNormalLight,
    stateElevated = StateElevatedLight,
    stateHigh = StateHighLight
)

val MindpulseDarkColors = MindpulseColors(
    heart = MetricHeartDark,
    oxygen = MetricOxygenDark,
    respiration = MetricRespirationDark,
    skinConductance = MetricSkinConductanceDark,
    ecg = MetricEcgDark,
    calm = MetricCalmDark,
    stateCalm = StateCalmDark,
    stateNormal = StateNormalDark,
    stateElevated = StateElevatedDark,
    stateHigh = StateHighDark
)

val LocalMindpulseColors = staticCompositionLocalOf { MindpulseLightColors }

/**
 * The semantic palette for the current theme.
 */
val MindpulseTheme: MindpulseColors
    @Composable
    @ReadOnlyComposable
    get() = LocalMindpulseColors.current
