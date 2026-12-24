package com.mindful.app.presentation.components

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mindful.app.R
import com.mindful.app.domain.model.StressCategory

/**
 * The label shown for a stress category.
 */
@StringRes
fun StressCategory.labelResId(): Int = when (this) {
    StressCategory.RELAXED -> R.string.stress_category_relaxed
    StressCategory.NORMAL -> R.string.stress_category_normal
    StressCategory.STRESS -> R.string.stress_category_stress
    StressCategory.HIGHLY_STRESSED -> R.string.stress_category_highly_stressed
}

/**
 * The accent colour used to render a stress category.
 */
@Composable
fun StressCategory.accentColor(): Color = when (this) {
    StressCategory.RELAXED -> MaterialTheme.colorScheme.primary
    StressCategory.NORMAL -> MaterialTheme.colorScheme.secondary
    StressCategory.STRESS -> MaterialTheme.colorScheme.tertiary
    StressCategory.HIGHLY_STRESSED -> MaterialTheme.colorScheme.error
}

/**
 * The container colour used behind a stress category accent.
 */
@Composable
fun StressCategory.containerColor(): Color = when (this) {
    StressCategory.RELAXED -> MaterialTheme.colorScheme.primaryContainer
    StressCategory.NORMAL -> MaterialTheme.colorScheme.secondaryContainer
    StressCategory.STRESS -> MaterialTheme.colorScheme.tertiaryContainer
    StressCategory.HIGHLY_STRESSED -> MaterialTheme.colorScheme.errorContainer
}

/**
 * The content colour that pairs with [containerColor].
 */
@Composable
fun StressCategory.onContainerColor(): Color = when (this) {
    StressCategory.RELAXED -> MaterialTheme.colorScheme.onPrimaryContainer
    StressCategory.NORMAL -> MaterialTheme.colorScheme.onSecondaryContainer
    StressCategory.STRESS -> MaterialTheme.colorScheme.onTertiaryContainer
    StressCategory.HIGHLY_STRESSED -> MaterialTheme.colorScheme.onErrorContainer
}
