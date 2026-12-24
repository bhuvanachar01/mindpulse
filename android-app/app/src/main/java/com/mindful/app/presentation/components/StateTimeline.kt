package com.mindful.app.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mindful.app.domain.model.MonitoringHistoryItem
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * A run of days shown as state markers on a connecting line, oldest first.
 *
 * It answers "how has the state been trending" without pretending the stored
 * daily categories are a continuous measured signal, which a line or bar chart
 * would imply.
 */
@Composable
fun StateTimeline(
    history: List<MonitoringHistoryItem>,
    modifier: Modifier = Modifier
) {
    if (history.isEmpty()) return

    val ordered = history.asReversed()

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            // The connecting line sits behind the markers.
            Spacer(
                modifier = Modifier
                    .fillMaxWidth(DEFAULT_LINE_FRACTION)
                    .height(2.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ordered.forEach { item ->
                    Box(
                        modifier = Modifier
                            .size(MARKER_SIZE)
                            .clip(CircleShape)
                            .background(item.stressCategory.stateColor)
                    )
                }
            }
        }

        Spacer(Modifier.height(MindpulseSpacing.sm))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ordered.forEach { item ->
                Column(
                    modifier = Modifier.width(MARKER_COLUMN_WIDTH),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(item.stressCategory.labelResId()),
                        style = MaterialTheme.typography.labelSmall,
                        color = item.stressCategory.stateColor,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = item.dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

private val MARKER_SIZE = 14.dp
private val MARKER_COLUMN_WIDTH = 46.dp
private const val DEFAULT_LINE_FRACTION = 0.92f
