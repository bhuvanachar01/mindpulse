package com.mindful.app.presentation.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mindful.app.R
import com.mindful.app.domain.model.MonitoringHistoryItem
import com.mindful.app.presentation.components.LoadingState
import com.mindful.app.presentation.components.Metric
import com.mindful.app.presentation.components.VitalInline
import com.mindful.app.presentation.components.labelResId
import com.mindful.app.presentation.components.stateColor
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * Past monitoring days as a chronological record: a range to view, the details
 * of the selected day, and the days themselves as timeline entries.
 */
@Composable
fun HistoryScreen(
    modifier: Modifier = Modifier,
    viewModel: HistoryViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    HistoryScreen(
        uiState = uiState,
        onRangeSelected = viewModel::onRangeSelected,
        onItemSelected = viewModel::onItemSelected,
        modifier = modifier
    )
}

@Composable
private fun HistoryScreen(
    uiState: HistoryUiState,
    onRangeSelected: (HistoryRange) -> Unit,
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    when (uiState) {
        HistoryUiState.Loading -> LoadingState(modifier = modifier)
        is HistoryUiState.Content -> HistoryContent(
            content = uiState,
            onRangeSelected = onRangeSelected,
            onItemSelected = onItemSelected,
            modifier = modifier
        )
    }
}

@Composable
private fun HistoryContent(
    content: HistoryUiState.Content,
    onRangeSelected: (HistoryRange) -> Unit,
    onItemSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.lg))

        Text(
            text = stringResource(R.string.destination_history),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.lg))

        HistoryRangeSelector(
            selectedRange = content.range,
            onRangeSelected = onRangeSelected
        )

        val selectedItem = content.selectedItem
        if (selectedItem != null) {
            Spacer(Modifier.height(MindpulseSpacing.sectionGap))
            HistoryDetail(item = selectedItem)
        }

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.section_daily_summaries),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.sm))

        if (content.items.isEmpty()) {
            Text(
                text = stringResource(R.string.history_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            content.items.forEachIndexed { index, item ->
                HistoryTimelineEntry(
                    item = item,
                    isSelected = item.id == selectedItem?.id,
                    isFirst = index == 0,
                    isLast = index == content.items.lastIndex,
                    onClick = { onItemSelected(item.id) }
                )
            }
        }

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryRangeSelector(
    selectedRange: HistoryRange,
    onRangeSelected: (HistoryRange) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.sm)
    ) {
        HistoryRange.entries.forEach { range ->
            FilterChip(
                selected = range == selectedRange,
                onClick = { onRangeSelected(range) },
                label = { Text(text = stringResource(range.labelResId)) }
            )
        }
    }
}

/**
 * One day on the timeline: a state marker on a connecting rail, then the date,
 * category and the readings for that day.
 */
@Composable
private fun HistoryTimelineEntry(
    item: MonitoringHistoryItem,
    isSelected: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val railColor = MaterialTheme.colorScheme.surfaceVariant

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        // Timeline rail with the day's state marker.
        Column(
            modifier = Modifier.width(RAIL_WIDTH),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(
                modifier = Modifier
                    .width(2.dp)
                    .height(MindpulseSpacing.md)
                    .background(if (isFirst) androidx.compose.ui.graphics.Color.Transparent else railColor)
            )
            Box(
                modifier = Modifier
                    .size(if (isSelected) 16.dp else 12.dp)
                    .clip(CircleShape)
                    .background(item.stressCategory.stateColor)
            )
            Spacer(
                modifier = Modifier
                    .width(2.dp)
                    .height(if (isLast) 0.dp else ENTRY_TAIL_HEIGHT)
                    .background(railColor)
            )
        }

        Spacer(Modifier.width(MindpulseSpacing.md))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = MindpulseSpacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.dateLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(item.stressCategory.labelResId()),
                    style = MaterialTheme.typography.labelMedium,
                    color = item.stressCategory.stateColor
                )
            }

            Spacer(Modifier.height(MindpulseSpacing.xs))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.history_score_short, com.mindful.app.domain.model.StressCategory.levelOfScore(item.averageStressScore)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(MindpulseSpacing.md))
                VitalInline(
                    metric = Metric.HeartRate,
                    value = item.averageHeartRateBpm?.let { stringResource(R.string.history_heart_rate_summary, it) }
                        ?: stringResource(R.string.history_heart_rate_none)
                )
            }

            if (!isLast) {
                Spacer(Modifier.height(MindpulseSpacing.sm))
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
    }
}

/**
 * The selected day, presented as a record rather than a dashboard card.
 */
@Composable
private fun HistoryDetail(
    item: MonitoringHistoryItem,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.section_selected_day),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(item.stressCategory.stateColor)
            )
            Spacer(Modifier.width(MindpulseSpacing.sm))
            Text(
                text = item.dateLabel,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = stringResource(item.stressCategory.labelResId()),
                    style = MaterialTheme.typography.labelMedium,
                    color = item.stressCategory.stateColor,
                    modifier = Modifier.padding(
                        horizontal = MindpulseSpacing.md,
                        vertical = MindpulseSpacing.sm
                    )
                )
            }
        }

        Spacer(Modifier.height(MindpulseSpacing.lg))

        DetailRow(
            label = stringResource(R.string.history_average_stress),
            value = stringResource(R.string.stress_score_value, com.mindful.app.domain.model.StressCategory.levelOfScore(item.averageStressScore))
        )
        Spacer(Modifier.height(MindpulseSpacing.md))
        DetailRow(
            label = stringResource(R.string.history_average_heart_rate),
            value = item.averageHeartRateBpm?.let { stringResource(R.string.history_heart_rate_summary, it) }
                ?: stringResource(R.string.history_heart_rate_none),
            metric = Metric.HeartRate
        )

        Spacer(Modifier.height(MindpulseSpacing.lg))

        Text(
            text = stringResource(R.string.history_detail_note),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (item.dataOrigin == com.mindful.app.domain.model.MonitoringDataOrigin.SIMULATOR) {
            Text(
                text = stringResource(R.string.history_simulated_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    metric: Metric? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (metric != null) {
            androidx.compose.material3.Icon(
                painter = androidx.compose.ui.res.painterResource(id = metric.iconResId),
                contentDescription = null,
                tint = metric.color,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(MindpulseSpacing.sm))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private val RAIL_WIDTH = 24.dp
private val ENTRY_TAIL_HEIGHT = 52.dp
