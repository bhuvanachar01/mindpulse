package com.mindful.app.presentation.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.DeviceConnectionState

/**
 * A compact badge describing where the monitoring data is currently coming from.
 */
@Composable
fun DeviceStatusChip(
    state: DeviceConnectionState,
    modifier: Modifier = Modifier
) {
    val labelResId = when (state) {
        DeviceConnectionState.CONNECTED -> R.string.device_state_connected
        DeviceConnectionState.CONNECTING -> R.string.device_state_connecting
        DeviceConnectionState.NOT_CONNECTED -> R.string.device_state_not_connected
    }
    val icon = when (state) {
        DeviceConnectionState.CONNECTED -> Icons.Filled.CheckCircle
        DeviceConnectionState.CONNECTING, DeviceConnectionState.NOT_CONNECTED -> Icons.Filled.Warning
    }
    val containerColor = when (state) {
        DeviceConnectionState.CONNECTED -> MaterialTheme.colorScheme.secondaryContainer
        DeviceConnectionState.CONNECTING, DeviceConnectionState.NOT_CONNECTED -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when (state) {
        DeviceConnectionState.CONNECTED -> MaterialTheme.colorScheme.onSecondaryContainer
        DeviceConnectionState.CONNECTING, DeviceConnectionState.NOT_CONNECTED -> MaterialTheme.colorScheme.onErrorContainer
    }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(labelResId),
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}
