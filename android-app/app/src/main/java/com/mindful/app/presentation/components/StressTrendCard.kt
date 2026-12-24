package com.mindful.app.presentation.components

import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.MonitoringHistoryItem

/**
 * A bar per day of demonstration history, oldest on the left.
 *
 * Each bar's height is simply its stored score drawn to scale, and its colour
 * is the category already carried by the item. Nothing is computed here.
 */
@Composable
fun StressTrendCard(
    history: List<MonitoringHistoryItem>,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 120.dp
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.stress_trend_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(16.dp))

            if (history.isEmpty()) {
                Text(
                    text = stringResource(R.string.stress_trend_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    history.asReversed().forEach { item ->
                        StressTrendBar(
                            item = item,
                            chartHeight = chartHeight,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StressTrendBar(
    item: MonitoringHistoryItem,
    chartHeight: Dp,
    modifier: Modifier = Modifier
) {
    val level = com.mindful.app.domain.model.StressCategory.levelOfScore(item.averageStressScore)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = level.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight * (level / 10f))
                .clip(MaterialTheme.shapes.extraSmall)
                .background(item.stressCategory.accentColor())
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.dateLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
