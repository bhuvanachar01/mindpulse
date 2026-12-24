package com.mindful.app.presentation.livemonitor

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
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mindful.app.R
import com.mindful.app.presentation.components.stateColor
import com.mindful.app.presentation.components.labelResId
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.presentation.components.LoadingState
import com.mindful.app.presentation.components.SignalTrace
import com.mindful.app.presentation.deviceconnection.linkStateText
import com.mindful.app.presentation.theme.MindpulseSpacing
import com.mindful.app.presentation.theme.MindpulseTheme

/**
 * The live sensor view: the raw ECG trace and the GSR reading from the
 * connected AIMH device, each with its rate, freshness and quality.
 *
 * Nothing here is demonstration data. When the device sends nothing, the
 * panels say so instead of showing a value.
 */
@Composable
fun LiveMonitorScreen(
    onOpenDeviceConnection: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LiveMonitorViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    when (val s = uiState) {
        LiveMonitorUiState.Loading -> LoadingState(modifier = modifier)
        is LiveMonitorUiState.Content -> LiveMonitorContent(s.live, onOpenDeviceConnection, modifier)
    }
}

@Composable
private fun LiveMonitorContent(live: LiveSensorUiModel, onOpenDeviceConnection: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MindpulseSpacing.screenHorizontal)
    ) {
        Spacer(Modifier.height(MindpulseSpacing.lg))
        Text(
            text = stringResource(R.string.destination_live_monitor),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(MindpulseSpacing.md))

        val simulatedData = live.ecg.freshness != SignalFreshness.NoData || live.gsr.freshness != SignalFreshness.NoData
        if (live.simulated && (live.connected || simulatedData)) Banner(stringResource(R.string.live_banner_simulated))
        if (live.ecg.testSignal) Banner(stringResource(R.string.live_banner_test_signal))

        LinkCard(live, onOpenDeviceConnection)
        Spacer(Modifier.height(MindpulseSpacing.sectionGap))
        EcgPanel(live.ecg)
        Spacer(Modifier.height(MindpulseSpacing.sectionGap))
        GsrPanel(live.gsr)
        Spacer(Modifier.height(MindpulseSpacing.sectionGap))
        StressSection(live.analysis)
        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}

@Composable
private fun Banner(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(bottom = MindpulseSpacing.sm)
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(MindpulseSpacing.md))
    }
}

@Composable
private fun LinkCard(live: LiveSensorUiModel, onOpenDeviceConnection: () -> Unit) {
    val rec = live.recording
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Column(Modifier.padding(MindpulseSpacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (live.connected) MindpulseTheme.stateCalm else MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(MindpulseSpacing.sm))
                Text(
                    text = linkStateText(live.linkState),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(MindpulseSpacing.xs))
            Text(
                stringResource(if (live.simulated) R.string.live_source_simulated else R.string.live_source_ble),
                style = MaterialTheme.typography.bodySmall
            )
            live.firmwareVersion?.let {
                Text(stringResource(R.string.live_firmware, it), style = MaterialTheme.typography.bodySmall)
            }
            if (rec.status == RecordingStatus.RECORDING) {
                val phase = rec.currentPhase?.phase
                Text(
                    text = if (phase != null) stringResource(R.string.live_recording_phase, phaseLabel(phase))
                    else stringResource(R.string.live_recording),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (live.linkState !is DeviceLinkState.Connected) {
                Spacer(Modifier.height(MindpulseSpacing.sm))
                Text(stringResource(R.string.live_link_hint), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(MindpulseSpacing.sm))
                OutlinedButton(onClick = onOpenDeviceConnection) {
                    Text(stringResource(R.string.live_open_device_connection))
                }
            }
        }
    }
}

@Composable
private fun EcgPanel(ecg: EcgPanelUi) {
    SectionTitle(stringResource(R.string.live_ecg_title), stringResource(R.string.live_ecg_subtitle, ecg.viewSeconds))
    Text(
        text = when {
            ecg.nominalRateHz == null -> stringResource(R.string.live_ecg_rate_unknown)
            ecg.trace.measuredRateHz == null -> stringResource(R.string.live_ecg_rate_nominal, ecg.nominalRateHz)
            else -> stringResource(R.string.live_ecg_rate, ecg.nominalRateHz, ecg.trace.measuredRateHz)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(MindpulseSpacing.sm))
    TraceBox {
        if (ecg.trace.samples.isEmpty()) {
            EmptyTrace(stringResource(R.string.live_ecg_no_data))
        } else {
            SignalTrace(
                values = ecg.trace.samples.map { it?.toDouble() },
                color = traceColor(MindpulseTheme.ecg, ecg.freshness),
                height = 140.dp,
                slots = (ecg.viewSeconds * (ecg.nominalRateHz ?: LiveMonitorViewModel.DEFAULT_ECG_RATE_HZ)).toInt()
            )
        }
    }
    Spacer(Modifier.height(MindpulseSpacing.sm))
    val stale = ecg.freshness as? SignalFreshness.Stale
    if (stale != null) Note(stringResource(R.string.live_ecg_stale, stale.ageMillis / 1000.0), warn = true)
    val issues = ecg.issues.filterNot { it == EcgIssue.STALE }
    issues.forEach { issue ->
        Note(
            text = when (issue) {
                EcgIssue.STALE -> ""
                EcgIssue.NO_DATA_READY -> stringResource(R.string.sensor_device_drdy_timeout)
                EcgIssue.TEST_SIGNAL -> stringResource(R.string.sensor_flag_test_signal)
                EcgIssue.SAMPLES_LOST_IN_VIEW -> stringResource(R.string.live_issue_lost, ecg.trace.lostInView)
                EcgIssue.INVALID_IN_VIEW -> stringResource(R.string.live_issue_invalid, ecg.trace.invalidInView)
                EcgIssue.DEVICE_BAD_FRAMES -> stringResource(R.string.live_issue_bad_frames, ecg.deviceBadFrames ?: 0L)
            },
            warn = true
        )
    }
    if (ecg.freshness == SignalFreshness.Live && issues.isEmpty()) Note(stringResource(R.string.live_ecg_ok))
    if (ecg.freshness != SignalFreshness.NoData) {
        Note(stringResource(R.string.live_ecg_totals, ecg.lostSamplesTotal, ecg.invalidSamplesTotal))
    }
    Note(stringResource(R.string.sensor_flag_lead_off))
}

@Composable
private fun GsrPanel(gsr: GsrPanelUi) {
    SectionTitle(stringResource(R.string.live_gsr_title), stringResource(R.string.live_gsr_subtitle))
    Spacer(Modifier.height(MindpulseSpacing.sm))
    val raw = gsr.latestRawCounts
    if (raw == null) {
        Text(stringResource(R.string.live_gsr_no_data), style = MaterialTheme.typography.bodyMedium)
    } else {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = gsr.latestMillivolts?.let { stringResource(R.string.live_gsr_value_mv, it) }
                    ?: stringResource(R.string.live_gsr_value_raw, raw),
                style = MaterialTheme.typography.headlineSmall,
                color = traceColor(MaterialTheme.colorScheme.onSurface, gsr.freshness)
            )
            Spacer(Modifier.width(MindpulseSpacing.sm))
            if (gsr.latestMillivolts != null) {
                Text(
                    stringResource(R.string.live_gsr_value_caption, raw),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
        }
    }
    Spacer(Modifier.height(MindpulseSpacing.sm))
    TraceBox {
        if (gsr.trend.isEmpty()) {
            EmptyTrace(stringResource(R.string.live_gsr_trend_empty))
        } else {
            SignalTrace(
                values = gsr.trend,
                color = traceColor(MindpulseTheme.skinConductance, gsr.freshness),
                height = 72.dp,
                slots = LiveMonitorViewModel.GSR_TREND_POINTS
            )
        }
    }
    Spacer(Modifier.height(MindpulseSpacing.sm))
    Note(stringResource(if (gsr.trendInMillivolts) R.string.live_gsr_trend_mv else R.string.live_gsr_trend_raw))
    val stale = gsr.freshness as? SignalFreshness.Stale
    if (stale != null) Note(stringResource(R.string.live_gsr_stale, stale.ageMillis / 1000.0), warn = true)
    gsr.nominalRateHz?.let { Note(stringResource(R.string.live_gsr_rate, it)) }
    if (gsr.freshness != SignalFreshness.NoData) {
        Note(stringResource(R.string.live_gsr_totals, gsr.lostSamplesTotal, gsr.deviceTimeouts ?: 0L),
            warn = gsr.lostSamplesTotal > 0 || (gsr.deviceTimeouts ?: 0L) > 0)
    }
    Note(stringResource(R.string.live_gsr_units_note))
}

@Composable
private fun StressSection(a: com.mindful.app.domain.model.LiveAnalysisState) {
    SectionTitle(stringResource(R.string.live_stress_title), stringResource(R.string.live_stress_note))
    Spacer(Modifier.height(MindpulseSpacing.sm))
    val est = a.latestStress
    val model = a.model
    if (est != null && model != null && a.unavailable != com.mindful.app.domain.model.LiveAnalysisUnavailable.TEST_SIGNAL) {
        val category = com.mindful.app.domain.model.StressCategory.of(est.probability, model.threshold)
        Text(
            stringResource(R.string.live_stress_value, stringResource(category.labelResId()),
                com.mindful.app.domain.model.StressCategory.levelOfScore(est.score)),
            style = MaterialTheme.typography.titleLarge,
            color = category.stateColor
        )
        Note(stringResource(R.string.live_stress_window,
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(est.windowEndWallMillis))))
        if (est.source == com.mindful.app.domain.model.SensorSourceKind.SIMULATED) Note(stringResource(R.string.live_stress_simulated), warn = true)
    }
    when (a.unavailable) {
        com.mindful.app.domain.model.LiveAnalysisUnavailable.NO_ECG_STREAM -> Note(stringResource(R.string.live_stress_no_stream))
        com.mindful.app.domain.model.LiveAnalysisUnavailable.WARMING_UP ->
            Note(stringResource(R.string.live_stress_warming, a.contiguousSeconds.toInt().coerceAtMost(60)))
        com.mindful.app.domain.model.LiveAnalysisUnavailable.TEST_SIGNAL -> Note(stringResource(R.string.live_stress_test_signal), warn = true)
        com.mindful.app.domain.model.LiveAnalysisUnavailable.UNSUPPORTED_RATE -> Note(stringResource(R.string.live_stress_rate), warn = true)
        com.mindful.app.domain.model.LiveAnalysisUnavailable.MODEL_UNAVAILABLE ->
            Note(stringResource(R.string.live_stress_model_error) + (a.modelError?.let { " ($it)" } ?: ""), warn = true)
        null -> Unit
    }
    val hr = a.latestHeartRate
    if (hr != null && a.unavailable != com.mindful.app.domain.model.LiveAnalysisUnavailable.TEST_SIGNAL) {
        Note(stringResource(R.string.live_heart_rate, kotlin.math.round(hr.bpm).toInt()))
    } else {
        a.heartRateRejection?.let { Note(stringResource(R.string.live_heart_rate_none, it)) }
    }
}

@Composable
private fun SectionTitle(title: String, subtitle: String?) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
    subtitle?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TraceBox(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Column(Modifier.padding(MindpulseSpacing.sm)) { content() }
    }
}

@Composable
private fun EmptyTrace(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = MindpulseSpacing.xl, horizontal = MindpulseSpacing.sm)
    )
}

@Composable
private fun Note(text: String, warn: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 1.dp)
    )
}

@Composable
private fun Dot(color: Color) {
    Spacer(Modifier.size(8.dp).clip(CircleShape).background(color))
}

/** Stale data stays visible but faded, so it is never mistaken for a live signal. */
private fun traceColor(base: Color, freshness: SignalFreshness): Color =
    if (freshness is SignalFreshness.Stale) base.copy(alpha = 0.35f) else base

@Composable
private fun phaseLabel(phase: ProtocolPhase): String = stringResource(
    when (phase) {
        ProtocolPhase.BASELINE -> R.string.phase_baseline
        ProtocolPhase.STRESS_TASK -> R.string.phase_stress_task
        ProtocolPhase.RECOVERY -> R.string.phase_recovery
    }
)
