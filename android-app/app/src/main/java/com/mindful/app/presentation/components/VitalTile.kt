package com.mindful.app.presentation.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * One vital sign: its own coloured icon for recognition, then the name, value
 * and unit in text.
 *
 * The icon never stands in for the reading, so the tile is still fully legible
 * without it.
 */
@Composable
fun VitalTile(
    metric: Metric,
    value: String,
    modifier: Modifier = Modifier,
    note: String? = null
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Column(modifier = Modifier.padding(MindpulseSpacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(id = metric.iconResId),
                    contentDescription = null,
                    tint = metric.color,
                    modifier = Modifier.size(MindpulseSizes.metricIcon)
                )
                Spacer(Modifier.width(MindpulseSpacing.sm))
                Text(
                    text = stringResource(metric.labelResId),
                    style = MaterialTheme.typography.labelMedium
                )
            }

            Spacer(Modifier.height(MindpulseSpacing.sm))

            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.width(MindpulseSpacing.xs))
                Text(
                    text = stringResource(metric.unitResId),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(bottom = 3.dp)
                )
            }

            if (note != null) {
                Spacer(Modifier.height(MindpulseSpacing.xs))
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

/**
 * A compact single-line reading, for places where a full tile is too heavy.
 */
@Composable
fun VitalInline(
    metric: Metric,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = metric.iconResId),
            contentDescription = null,
            tint = metric.color,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(MindpulseSpacing.xs))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * A quiet inline badge marking a value as demonstration data.
 */
@Composable
fun DemoDataChip(
    text: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(
                horizontal = MindpulseSpacing.sm,
                vertical = MindpulseSpacing.xs
            )
        )
    }
}

/** Shown in place of a value that was not measured; the tile's note says why. */
const val NO_VALUE = "—"

/** The data-source chip's label for [MonitoringDataOrigin]. */
@androidx.annotation.StringRes
fun com.mindful.app.domain.model.MonitoringDataOrigin.chipResId(): Int = when (this) {
    com.mindful.app.domain.model.MonitoringDataOrigin.DEVICE -> com.mindful.app.R.string.data_origin_device
    com.mindful.app.domain.model.MonitoringDataOrigin.SIMULATOR -> com.mindful.app.R.string.data_origin_simulator
    com.mindful.app.domain.model.MonitoringDataOrigin.NO_DATA -> com.mindful.app.R.string.data_origin_none
}
