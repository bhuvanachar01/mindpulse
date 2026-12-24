package com.mindful.app.presentation.format

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Formats an epoch-millisecond timestamp as a local time of day.
 */
fun formatTimeOfDay(epochMillis: Long): String =
    DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault()).format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))

/**
 * Formats a skin-conductance reading with a single decimal place.
 */
fun formatSkinConductance(microSiemens: Double): String =
    String.format(Locale.getDefault(), "%.1f", microSiemens)
