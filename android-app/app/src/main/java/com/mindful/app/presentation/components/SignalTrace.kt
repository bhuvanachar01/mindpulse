package com.mindful.app.presentation.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

/**
 * A raw signal drawn auto-scaled to the visible range. Null values are breaks:
 * the line is never bridged across a gap or an invalid sample.
 *
 * [slots] fixes the horizontal spacing, so a buffer that is still filling
 * scrolls at the same speed as a full one.
 */
@Composable
fun SignalTrace(
    values: List<Double?>,
    color: Color,
    height: Dp,
    modifier: Modifier = Modifier,
    slots: Int = values.size
) {
    var lo = Double.POSITIVE_INFINITY
    var hi = Double.NEGATIVE_INFINITY
    for (v in values) if (v != null) {
        if (v < lo) lo = v
        if (v > hi) hi = v
    }
    val span = if (hi > lo) hi - lo else 1.0
    val mid = if (hi > lo) null else lo
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val n = maxOf(slots, values.size)
        val dx = if (n > 1) size.width / (n - 1) else 0f
        var previous: Offset? = null
        values.forEachIndexed { i, v ->
            val y = when {
                v == null -> null
                mid != null -> size.height / 2f
                else -> (size.height * (1.0 - (v - lo) / span)).toFloat()
            }
            val point = y?.let { Offset(i * dx, it) }
            if (point != null && previous != null) drawLine(color, previous!!, point, strokeWidth = 2.5f)
            previous = point
        }
    }
}
