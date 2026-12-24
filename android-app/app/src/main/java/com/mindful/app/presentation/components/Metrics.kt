package com.mindful.app.presentation.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mindful.app.R
import com.mindful.app.domain.model.StressCategory
import com.mindful.app.presentation.theme.MindpulseTheme

/**
 * The biometric metrics the application presents.
 *
 * Icon, colour and label live together so a metric looks the same on every
 * screen, and so a new screen cannot accidentally invent its own pairing.
 */
enum class Metric(
    @DrawableRes val iconResId: Int,
    @StringRes val labelResId: Int,
    @StringRes val unitResId: Int
) {
    HeartRate(
        iconResId = R.drawable.ic_metric_heart,
        labelResId = R.string.vital_heart_rate,
        unitResId = R.string.vital_heart_rate_unit
    ),
    Oxygen(
        iconResId = R.drawable.ic_metric_oxygen,
        labelResId = R.string.vital_spo2,
        unitResId = R.string.vital_spo2_unit
    ),
    Respiration(
        iconResId = R.drawable.ic_metric_respiration,
        labelResId = R.string.vital_respiration,
        unitResId = R.string.vital_respiration_unit
    ),
    SkinConductance(
        iconResId = R.drawable.ic_metric_skin_conductance,
        labelResId = R.string.vital_skin_conductance,
        unitResId = R.string.vital_skin_conductance_unit
    );

    /** The metric's own hue, so it is recognised before the label is read. */
    val color: Color
        @Composable get() = when (this) {
            HeartRate -> MindpulseTheme.heart
            Oxygen -> MindpulseTheme.oxygen
            Respiration -> MindpulseTheme.respiration
            SkinConductance -> MindpulseTheme.skinConductance
        }
}

/**
 * The colour that represents a stress category across the application.
 */
val StressCategory.stateColor: Color
    @Composable get() = when (this) {
        StressCategory.RELAXED -> MindpulseTheme.stateCalm
        StressCategory.NORMAL -> MindpulseTheme.stateNormal
        StressCategory.STRESS -> MindpulseTheme.stateElevated
        StressCategory.HIGHLY_STRESSED -> MindpulseTheme.stateHigh
    }

/**
 * The icon that represents a stress category.
 */
@DrawableRes
fun StressCategory.stateIconResId(): Int = when (this) {
    StressCategory.RELAXED, StressCategory.NORMAL, StressCategory.STRESS, StressCategory.HIGHLY_STRESSED -> R.drawable.ic_metric_calm
}
