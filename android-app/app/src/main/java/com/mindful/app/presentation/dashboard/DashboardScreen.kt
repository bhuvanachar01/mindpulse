package com.mindful.app.presentation.dashboard

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.mindful.app.R
import com.mindful.app.domain.model.CurrentMonitoringSnapshot
import com.mindful.app.presentation.components.BiometricStateVisual
import com.mindful.app.presentation.components.DemoDataChip
import com.mindful.app.presentation.components.NO_VALUE
import com.mindful.app.presentation.components.chipResId
import com.mindful.app.presentation.components.Metric
import com.mindful.app.presentation.components.EcgWaveformTrace
import com.mindful.app.presentation.components.LoadingState
import com.mindful.app.presentation.components.VitalTile
import com.mindful.app.presentation.format.formatSkinConductance
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseTheme
import com.mindful.app.presentation.theme.MindpulseSpacing

/**
 * The Mindpulse home screen: current state first, then the vitals behind it,
 * then the monitoring action.
 */
@Composable
fun DashboardScreen(
    onOpenDeviceConnection: () -> Unit,
    onOpenLiveMonitor: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    DashboardScreen(
        uiState = uiState,
        onOpenDeviceConnection = onOpenDeviceConnection,
        onOpenLiveMonitor = onOpenLiveMonitor,
        modifier = modifier
    )
}

@Composable
private fun DashboardScreen(
    uiState: DashboardUiState,
    onOpenDeviceConnection: () -> Unit,
    onOpenLiveMonitor: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (uiState) {
        DashboardUiState.Loading -> LoadingState(modifier = modifier)
        is DashboardUiState.Content -> DashboardContent(
            snapshot = uiState.snapshot,
            onOpenDeviceConnection = onOpenDeviceConnection,
            onOpenLiveMonitor = onOpenLiveMonitor,
            modifier = modifier
        )
    }
}

@Composable
private fun DashboardContent(
    snapshot: CurrentMonitoringSnapshot,
    onOpenDeviceConnection: () -> Unit,
    onOpenLiveMonitor: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.lg))

        DashboardHeader(onOpenDeviceConnection = onOpenDeviceConnection)

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        BiometricStateVisual(assessment = snapshot.stressAssessment, status = snapshot.stressStatus)

        Spacer(Modifier.height(MindpulseSpacing.sm))

        DemoDataChip(
            text = stringResource(snapshot.dataOrigin.chipResId()),
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Text(
            text = stringResource(R.string.dashboard_vitals_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.md))

        Row(horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.md)) {
            VitalTile(
                metric = Metric.HeartRate,
                value = snapshot.biometricSnapshot.heartRateBpm?.toString() ?: NO_VALUE,
                note = stringResource(R.string.vital_heart_rate_note),
                modifier = Modifier.weight(1f)
            )
            VitalTile(
                metric = Metric.SkinConductance,
                value = snapshot.biometricSnapshot.gsrMillivolts?.let { formatSkinConductance(it) } ?: NO_VALUE,
                modifier = Modifier.weight(1f),
                note = stringResource(R.string.vital_gsr_note)
            )
        }

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Button(
            onClick = onOpenLiveMonitor,
            modifier = Modifier
                .fillMaxWidth()
                .height(MindpulseSizes.buttonHeight),
            shape = MaterialTheme.shapes.medium
        ) {
            Text(
                text = stringResource(R.string.dashboard_start_monitoring),
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        EcgPreviewRow(
            samples = snapshot.ecgWaveform.samples,
            onOpenLiveMonitor = onOpenLiveMonitor
        )

        Spacer(Modifier.height(MindpulseSpacing.sectionGap))

        Spacer(Modifier.height(MindpulseSpacing.sm))

        Text(
            text = stringResource(R.string.demonstration_notice_message),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

@Composable
private fun DashboardHeader(
    onOpenDeviceConnection: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = R.drawable.aimh_logo),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(MindpulseSizes.brandMarkSmall)
        )

        Spacer(Modifier.width(MindpulseSpacing.md))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.brand_name),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.dashboard_greeting) + ", " +
                    stringResource(R.string.dashboard_demo_patient),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        IconButton(onClick = onOpenDeviceConnection) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = stringResource(R.string.dashboard_open_device_connection),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EcgPreviewRow(
    samples: List<Float>,
    onOpenLiveMonitor: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onOpenLiveMonitor,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Column(modifier = Modifier.padding(MindpulseSpacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_metric_ecg),
                    contentDescription = null,
                    tint = MindpulseTheme.ecg,
                    modifier = Modifier.size(MindpulseSizes.metricIcon)
                )
                Spacer(Modifier.width(MindpulseSpacing.sm))
                Text(
                    text = stringResource(R.string.dashboard_ecg_heading),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(R.string.dashboard_ecg_open),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(MindpulseSpacing.sm))

            EcgWaveformTrace(
                samples = samples,
                traceColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(MindpulseSizes.ecgPreview)
            )
        }
    }
}
