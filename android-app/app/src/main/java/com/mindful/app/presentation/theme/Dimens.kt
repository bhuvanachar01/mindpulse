package com.mindful.app.presentation.theme

import androidx.compose.ui.unit.dp

/**
 * The Mindpulse spacing scale.
 *
 * One scale for the whole application, so screens breathe consistently
 * instead of each one inventing its own padding.
 */
object MindpulseSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** Horizontal inset used by every full screen. */
    val screenHorizontal = 20.dp

    /** Vertical gap between major sections of a screen. */
    val sectionGap = 28.dp
}

/**
 * Shared sizing constants for Mindpulse surfaces and controls.
 */
object MindpulseSizes {
    val minTouchTarget = 48.dp
    val buttonHeight = 56.dp
    val fieldHeight = 56.dp
    val metricIcon = 20.dp
    val brandMarkSmall = 32.dp
    val brandMarkLarge = 72.dp
    val stateVisual = 220.dp
    val ecgPreview = 72.dp
}
