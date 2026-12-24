package com.mindful.app.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.DeviceConnectionState
import com.mindful.app.presentation.format.formatTimeOfDay

/**
 * Where the monitoring stream is coming from and how fresh it is.
 */
@Composable
fun MonitoringStatusCard(
    state: DeviceConnectionState,
    sourceLabel: String,
    sampleRateHz: Int,
    lastUpdatedEpochMillis: Long,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            DeviceStatusChip(state = state)

            Spacer(Modifier.height(16.dp))

            MonitoringStatusRow(
                label = stringResource(R.string.monitoring_status_source),
                value = sourceLabel
            )
            Spacer(Modifier.height(8.dp))
            MonitoringStatusRow(
                label = stringResource(R.string.monitoring_status_sample_rate),
                value = stringResource(R.string.monitoring_status_sample_rate_value, sampleRateHz)
            )
            Spacer(Modifier.height(8.dp))
            MonitoringStatusRow(
                label = stringResource(R.string.monitoring_status_last_update),
                value = formatTimeOfDay(lastUpdatedEpochMillis)
            )
        }
    }
}

@Composable
private fun MonitoringStatusRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
