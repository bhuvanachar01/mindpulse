package com.mindful.app.presentation.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.PersistentStressAlert

/**
 * Surfaces the predefined persistent-pattern demonstration state.
 *
 * The dialog reports what the demonstration data says and nothing more. It
 * performs no assessment, contacts no one, and sends no notification.
 */
@Composable
fun PersistentStressAlertDialog(
    alert: PersistentStressAlert,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        icon = {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null
            )
        },
        title = { Text(text = alert.title) },
        text = {
            Column {
                Text(
                    text = alert.message,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(
                        R.string.persistent_alert_days,
                        alert.consecutiveHighStressDays
                    ),
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.persistent_alert_disclaimer),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.persistent_alert_close))
            }
        }
    )
}
