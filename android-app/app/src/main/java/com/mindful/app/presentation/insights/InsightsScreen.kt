package com.mindful.app.presentation.insights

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mindful.app.R
import com.mindful.app.domain.model.CurrentMonitoringSnapshot
import com.mindful.app.domain.model.MonitoringHistoryItem
import com.mindful.app.domain.model.PersistentStressAlert
import com.mindful.app.domain.model.WellnessRecommendation
import com.mindful.app.presentation.components.BiometricStateVisual
import com.mindful.app.presentation.components.DemoDataChip
import com.mindful.app.presentation.components.chipResId
import com.mindful.app.presentation.components.LoadingState
import com.mindful.app.presentation.components.PersistentStressAlertDialog
import com.mindful.app.presentation.components.StateTimeline
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * Where the current state sits against the days behind it, with the predefined
 * recommendations.
 */
@Composable
fun InsightsScreen(
    modifier: Modifier = Modifier,
    viewModel: InsightsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    InsightsScreen(uiState = uiState, modifier = modifier)
}

@Composable
private fun InsightsScreen(
    uiState: InsightsUiState,
    modifier: Modifier = Modifier
) {
    when (uiState) {
        InsightsUiState.Loading -> LoadingState(modifier = modifier)
        is InsightsUiState.Content -> InsightsContent(
            snapshot = uiState.snapshot,
            history = uiState.history,
            modifier = modifier
        )
    }
}

@Composable
private fun InsightsContent(
    snapshot: CurrentMonitoringSnapshot,
    history: List<MonitoringHistoryItem>,
    modifier: Modifier = Modifier
) {
    val alert = snapshot.persistentStressAlert
    var alertDialogDismissed by rememberSaveable { mutableStateOf(false) }

    if (alert.isActive && !alertDialogDismissed) {
        PersistentStressAlertDialog(
            alert = alert,
            onDismiss = { alertDialogDismissed = true }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.lg))

        Text(
            text = stringResource(R.string.destination_insights),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))

        // 1 + 2. Current state, then the state visualisation.
        Text(
            text = stringResource(R.string.section_current_stress),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.sm))

        BiometricStateVisual(assessment = snapshot.stressAssessment, status = snapshot.stressStatus)

        Spacer(Modifier.height(MindpulseSpacing.sm))

        DemoDataChip(
            text = stringResource(snapshot.dataOrigin.chipResId()),
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        // 3. Progression.
        Text(
            text = stringResource(R.string.section_stress_trend),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(MindpulseSpacing.xs))
        Text(
            text = stringResource(R.string.insights_timeline_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(MindpulseSpacing.lg))

        StateTimeline(history = history)

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        // 4. Key insight.
        if (alert.isActive) {
            PersistentPatternNotice(
                alert = alert,
                onViewDetails = { alertDialogDismissed = false }
            )
            Spacer(Modifier.height(MindpulseSpacing.sectionGap))
        }

        // 5. Recommendations.
        Text(
            text = stringResource(R.string.section_recommendations),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        snapshot.wellnessRecommendations.forEachIndexed { index, recommendation ->
            if (index > 0) Spacer(Modifier.height(MindpulseSpacing.md))
            RecommendationRow(recommendation = recommendation)
        }

        Spacer(Modifier.height(MindpulseSpacing.lg))

        Text(
            text = stringResource(R.string.demonstration_notice_message),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

/**
 * The key insight: the predefined persistent-pattern state, stated plainly.
 */
@Composable
private fun PersistentPatternNotice(
    alert: PersistentStressAlert,
    onViewDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(modifier = Modifier.padding(MindpulseSpacing.lg)) {
            Surface(
                modifier = Modifier
                    .width(3.dp)
                    .height(56.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.error
            ) {}

            Spacer(Modifier.width(MindpulseSpacing.md))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.insights_pattern_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(MindpulseSpacing.xs))
                Text(
                    text = stringResource(
                        R.string.persistent_alert_days,
                        alert.consecutiveHighStressDays
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                TextButton(
                    onClick = onViewDetails,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 0.dp,
                        vertical = MindpulseSpacing.xs
                    )
                ) {
                    Text(
                        text = stringResource(R.string.persistent_alert_view_details),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendationRow(
    recommendation: WellnessRecommendation,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier.fillMaxWidth()) {
        Icon(
            painter = painterResource(id = R.drawable.ic_metric_calm),
            contentDescription = null,
            tint = com.mindful.app.presentation.theme.MindpulseTheme.calm,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(MindpulseSizes.metricIcon)
        )
        Spacer(Modifier.width(MindpulseSpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = recommendation.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(MindpulseSpacing.xs))
            Text(
                text = recommendation.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
