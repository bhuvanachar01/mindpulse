package com.mindful.app.presentation.deviceconnection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.AutoProtocolState
import com.mindful.app.domain.model.AutoProtocolStep
import com.mindful.app.domain.model.BackgroundProtection
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.LinkEndReason
import com.mindful.app.domain.model.LinkUnavailableReason
import com.mindful.app.domain.model.PersistenceStatus
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.model.StoredRecordingState
import com.mindful.app.presentation.theme.MindpulseSpacing

/** User actions of the sensor-link section. */
data class SensorLinkActions(
    val onSelectSource: (SensorSourceKind) -> Unit,
    val onScan: () -> Unit,
    val onStopScan: () -> Unit,
    val onConnect: (SensorDevice) -> Unit,
    val onDisconnect: () -> Unit,
    val onCommands: (Array<DeviceCommand>) -> Unit,
    val onStartRecording: () -> Unit,
    val onStopRecording: () -> Unit,
    val onMarkPhase: (ProtocolPhase?, String) -> Unit,
    val onExportRecording: (String) -> Unit,
    val onDeleteRecording: (String) -> Unit,
    val onSetParticipant: (String, String?) -> Unit = { _, _ -> },
    val onUploadRecording: (String) -> Unit = {},
    val onStartAutoProtocol: (String) -> Unit = {},
    val onCancelAutoProtocol: () -> Unit = {},
    val onOpenLive: () -> Unit = {}
)

/**
 * The link to the AIMH acquisition device or its simulator: source, link
 * state, devices, stream controls, recording and saved recordings, with the
 * counters and flags folded into a diagnostics block. The live ECG trace and
 * GSR reading are on the Live screen.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SensorLinkSection(
    link: SensorLinkUiModel,
    actions: SensorLinkActions,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.sensor_link_section),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(MindpulseSpacing.sm))
        Text(
            text = stringResource(R.string.sensor_link_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(MindpulseSpacing.md))

        Row(horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.sm)) {
            FilterChip(
                selected = link.source == SensorSourceKind.SIMULATED,
                onClick = { actions.onSelectSource(SensorSourceKind.SIMULATED) },
                label = { Text(stringResource(R.string.sensor_source_simulated)) }
            )
            FilterChip(
                selected = link.source == SensorSourceKind.BLE_DEVICE,
                onClick = { actions.onSelectSource(SensorSourceKind.BLE_DEVICE) },
                label = { Text(stringResource(R.string.sensor_source_ble)) }
            )
        }

        Spacer(Modifier.height(MindpulseSpacing.md))
        Text(
            text = linkStateText(link.linkState),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )

        val state = link.linkState
        val active = state is DeviceLinkState.Connecting || state is DeviceLinkState.Connected ||
            state is DeviceLinkState.Reconnecting
        Row(horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.sm)) {
            when {
                active -> OutlinedButton(onClick = actions.onDisconnect) {
                    Text(stringResource(R.string.sensor_link_disconnect))
                }
                state == DeviceLinkState.Scanning -> OutlinedButton(onClick = actions.onStopScan) {
                    Text(stringResource(R.string.sensor_link_stop_scan))
                }
                else -> OutlinedButton(onClick = actions.onScan) {
                    Text(stringResource(R.string.sensor_link_scan))
                }
            }
        }

        if (!active && link.devices.isNotEmpty()) {
            Spacer(Modifier.height(MindpulseSpacing.sm))
            link.devices.forEach { device ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(device.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = listOfNotNull(device.id, device.rssi?.let { "$it dBm" }).joinToString("  "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { actions.onConnect(device) }) {
                        Text(stringResource(R.string.sensor_link_connect))
                    }
                }
            }
        }

        if (state is DeviceLinkState.Connected) {
            Spacer(Modifier.height(MindpulseSpacing.md))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.sm)) {
                OutlinedButton(onClick = {
                    actions.onCommands(arrayOf(DeviceCommand.START_ECG, DeviceCommand.START_GSR))
                }) { Text(stringResource(R.string.sensor_cmd_start)) }
                OutlinedButton(onClick = { actions.onCommands(arrayOf(DeviceCommand.STOP_ALL)) }) {
                    Text(stringResource(R.string.sensor_cmd_stop))
                }
                OutlinedButton(onClick = { actions.onCommands(arrayOf(DeviceCommand.TEST_SIGNAL_ON)) }) {
                    Text(stringResource(R.string.sensor_cmd_test_on))
                }
                OutlinedButton(onClick = { actions.onCommands(arrayOf(DeviceCommand.TEST_SIGNAL_OFF)) }) {
                    Text(stringResource(R.string.sensor_cmd_test_off))
                }
            }
            Text(
                text = stringResource(R.string.sensor_cmd_test_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            link.failedCommand?.let { command ->
                SmallNote(stringResource(R.string.sensor_command_failed, commandLabel(command)), MaterialTheme.colorScheme.error)
            }
        }

        link.deviceInfo?.let { i ->
            SmallNote(stringResource(R.string.sensor_device_info, i.firmwareVersion, i.ecgNominalRateHz, i.ecgCh2Gain,
                i.gsrFullScaleMillivolts))
        }
        if (state is DeviceLinkState.Connected) {
            Spacer(Modifier.height(MindpulseSpacing.sm))
            OutlinedButton(onClick = actions.onOpenLive) { Text(stringResource(R.string.sensor_open_live)) }
            SmallNote(stringResource(R.string.sensor_open_live_hint))
        }

        Spacer(Modifier.height(MindpulseSpacing.md))
        SmallNote(
            link.currentParticipantId?.let { stringResource(R.string.recording_participant_current, it) }
                ?: stringResource(R.string.recording_participant_none),
            if (link.currentParticipantId == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
        RecordingBlock(link, actions)

        Spacer(Modifier.height(MindpulseSpacing.md))
        DiagnosticsBlock(link)
    }
}

/** Counters, data flags and the device's own status: folded away until needed. */
@Composable
private fun DiagnosticsBlock(link: SensorLinkUiModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    val s = link.stats
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.sensor_diagnostics_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = { open = !open }) {
            Text(stringResource(if (open) R.string.sensor_diagnostics_hide else R.string.sensor_diagnostics_show))
        }
    }
    SmallNote(stringResource(R.string.sensor_diagnostics_summary, s.ecgSamples, s.gsrSamples,
        s.ecgLostSamples + s.gsrLostSamples, s.ecgInvalidSamples, link.deviceStatus?.ecgBadStatus ?: 0L))
    if (!open) return
    val flags = link.qualityFlags.filterNot { it == DataQualityFlag.GAP_BEFORE }
    flags.sortedBy { it.ordinal }.forEach { flag ->
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.padding(vertical = 2.dp)
        ) {
            Text(
                text = stringResource(flagText(flag)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = MindpulseSpacing.sm, vertical = MindpulseSpacing.xs)
            )
        }
    }
    Spacer(Modifier.height(MindpulseSpacing.sm))
    StatsBlock(link)
}

@Composable
private fun RecordingBlock(link: SensorLinkUiModel, actions: SensorLinkActions) {
    val rec = link.recording
    val i = rec.integrity
    val running = rec.status == RecordingStatus.RECORDING
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(
                when (rec.status) {
                    RecordingStatus.IDLE -> R.string.recording_status_idle
                    RecordingStatus.RECORDING -> R.string.recording_status_recording
                    RecordingStatus.STOPPED -> R.string.recording_status_stopped
                    RecordingStatus.STOPPED_CAPACITY -> R.string.recording_status_capacity
                }
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        if (running || rec.status == RecordingStatus.STOPPED_CAPACITY) {
            OutlinedButton(onClick = actions.onStopRecording) { Text(stringResource(R.string.recording_stop)) }
        } else {
            OutlinedButton(onClick = actions.onStartRecording) { Text(stringResource(R.string.recording_start)) }
        }
    }
    AutoProtocolBlock(link.autoProtocol, actions)
    if (running) PhaseControls(rec, actions.onMarkPhase, enabled = !link.autoProtocol.running)
    if (rec.recordingId != null) {
        val lines = buildList {
            add(stringResource(R.string.recording_counts, i.ecgSamples, i.gsrSamples, i.segments, i.linkLosses))
            add(stringResource(R.string.recording_losses, i.lostPackets, i.lostSamples, i.malformedValues,
                i.transportOverflowEvents, i.samplesDiscardedAtCapacity))
            add(stringResource(if (i.appLossless) R.string.recording_app_lossless else R.string.recording_app_lossy))
            add(stringResource(if (i.streamComplete) R.string.recording_stream_complete else R.string.recording_stream_incomplete))
            if (SensorSourceKind.SIMULATED in rec.sources) add(stringResource(R.string.recording_simulated))
            link.sessionAssembly?.let { a ->
                add(stringResource(R.string.recording_sessions, a.sessions, a.eligibleForInference))
                a.reasons.take(3).forEach { add("• $it") }
            }
        }
        lines.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    when (link.backgroundProtection) {
        BackgroundProtection.NOT_NEEDED -> Unit
        BackgroundProtection.PROTECTED -> SmallNote(stringResource(R.string.recording_background_protected))
        BackgroundProtection.UNPROTECTED ->
            SmallNote(stringResource(R.string.recording_background_unprotected), MaterialTheme.colorScheme.error)
    }
    when (rec.persistence) {
        PersistenceStatus.MEMORY_ONLY -> Unit
        PersistenceStatus.SAVING -> SmallNote(stringResource(R.string.recording_saving))
        PersistenceStatus.SAVED -> SmallNote(stringResource(R.string.recording_saved))
        PersistenceStatus.FAILED ->
            SmallNote(stringResource(R.string.recording_save_failed, rec.persistenceError ?: ""), MaterialTheme.colorScheme.error)
    }
    SavedRecordingsBlock(link, actions)
}

/**
 * Protocol-phase marks for the running recording: the labels a data-collection
 * session carries. Enabled only while ECG is arriving, so each mark has a
 * device-time anchor.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhaseControls(rec: RecordingSummary, onMark: (ProtocolPhase?, String) -> Unit, enabled: Boolean = true) {
    var task by remember { mutableStateOf("") }
    val marker = rec.currentPhase
    val current = marker?.phase
    SmallNote(
        if (marker != null && current != null) {
            stringResource(R.string.phase_current, phaseLabel(current), marker.taskLabel.orEmpty())
        } else {
            stringResource(R.string.phase_none)
        }
    )
    if (!rec.phaseMarkingAvailable) SmallNote(stringResource(R.string.phase_waiting_for_ecg))
    if (!enabled) SmallNote(stringResource(R.string.auto_manual_disabled))
    OutlinedTextField(
        value = task,
        onValueChange = { if (it.length <= PHASE_TASK_LABEL_MAX) task = it },
        label = { Text(stringResource(R.string.phase_task_label)) },
        singleLine = true,
        enabled = enabled && rec.phaseMarkingAvailable,
        modifier = Modifier.fillMaxWidth()
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.sm)) {
        ProtocolPhase.entries.forEach { phase ->
            OutlinedButton(onClick = { onMark(phase, task) }, enabled = enabled && rec.phaseMarkingAvailable) { Text(phaseLabel(phase)) }
        }
        OutlinedButton(onClick = { onMark(null, "") }, enabled = enabled && rec.phaseMarkingAvailable && current != null) {
            Text(stringResource(R.string.phase_end))
        }
    }
}

@Composable
private fun phaseLabel(phase: ProtocolPhase): String = stringResource(
    when (phase) {
        ProtocolPhase.BASELINE -> R.string.phase_baseline
        ProtocolPhase.STRESS_TASK -> R.string.phase_stress_task
        ProtocolPhase.RECOVERY -> R.string.phase_recovery
    }
)

/**
 * The automatic session: one tap marks Baseline, Stress task and Recovery for 2 min 10 s each,
 * then stops and saves. Shows the phase, the time left and what comes next.
 */
@Composable
private fun AutoProtocolBlock(auto: AutoProtocolState, actions: SensorLinkActions) {
    var task by rememberSaveable { mutableStateOf("") }
    Spacer(Modifier.height(MindpulseSpacing.sm))
    Text(stringResource(R.string.auto_title), style = MaterialTheme.typography.titleSmall)
    if (auto.running) {
        val step = auto.step
        val index = when (step) {
            AutoProtocolStep.BASELINE -> 0
            AutoProtocolStep.STRESS_TASK -> 1
            AutoProtocolStep.RECOVERY -> 2
            else -> 3
        }
        if (step == AutoProtocolStep.SAVING) {
            SmallNote(stringResource(R.string.auto_saving))
        } else {
            val name = autoStepLabel(step)
            if (auto.waitingForEcg) {
                SmallNote(stringResource(R.string.auto_waiting, name), MaterialTheme.colorScheme.error)
            } else {
                Text(
                    stringResource(R.string.auto_countdown, name, auto.remainingSeconds / 60, auto.remainingSeconds % 60),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            SmallNote(stringResource(when (step) {
                AutoProtocolStep.BASELINE -> R.string.auto_next_after_baseline
                AutoProtocolStep.STRESS_TASK -> R.string.auto_next_after_stress
                else -> R.string.auto_next_after_recovery
            }))
        }
        val total = 3f * auto.phaseSeconds.coerceAtLeast(1)
        val done = (index * auto.phaseSeconds + (auto.phaseSeconds - auto.remainingSeconds).coerceAtLeast(0)).coerceAtMost(total.toInt())
        LinearProgressIndicator(progress = { done / total }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = actions.onCancelAutoProtocol) { Text(stringResource(R.string.auto_cancel)) }
    } else {
        SmallNote(stringResource(R.string.auto_intro))
        OutlinedTextField(
            value = task,
            onValueChange = { if (it.length <= PHASE_TASK_LABEL_MAX) task = it },
            label = { Text(stringResource(R.string.auto_task_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = { actions.onStartAutoProtocol(task) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.auto_start))
        }
        when (auto.step) {
            AutoProtocolStep.DONE -> auto.outcome?.let { o ->
                SmallNote(stringResource(R.string.auto_done, o.recordingId), MaterialTheme.colorScheme.primary)
                SmallNote(
                    if (o.csvError == null) stringResource(R.string.recording_csv_saved, o.ecgRows, o.gsrRows, o.csvFiles.joinToString())
                    else stringResource(R.string.recording_csv_failed, o.csvError),
                    if (o.csvError == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                )
                CloudNote(o.cloud)
            }
            AutoProtocolStep.STOPPED -> auto.stopReason?.let { SmallNote(it, MaterialTheme.colorScheme.error) }
            else -> Unit
        }
    }
    Spacer(Modifier.height(MindpulseSpacing.sm))
}

@Composable
private fun autoStepLabel(step: AutoProtocolStep?): String = stringResource(
    when (step) {
        AutoProtocolStep.STRESS_TASK -> R.string.phase_stress_task
        AutoProtocolStep.RECOVERY -> R.string.phase_recovery
        else -> R.string.phase_baseline
    }
)

/** Same limit as ProtocolPhases.MAX_TASK_LABEL_CHARS in the recorder. */
private const val PHASE_TASK_LABEL_MAX = 64

/** Saved recordings with export and delete; the one being written offers neither. */
@Composable
private fun SavedRecordingsBlock(link: SensorLinkUiModel, actions: SensorLinkActions) {
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    val saved = link.savedRecordings
    if (saved.isNotEmpty()) {
        Text(
            stringResource(R.string.recording_saved_title, saved.size),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = MindpulseSpacing.sm)
        )
    }
    var pendingParticipant by remember { mutableStateOf<StoredRecording?>(null) }
    saved.forEach { r -> SavedRecordingRow(r, actions.onExportRecording, { pendingDelete = it }, { pendingParticipant = r }, actions.onUploadRecording) }
    pendingParticipant?.let { r ->
        ParticipantDialog(r, onDismiss = { pendingParticipant = null }) { id ->
            pendingParticipant = null
            actions.onSetParticipant(r.recordingId, id)
        }
    }
    when (val notice = link.archiveNotice) {
        is ArchiveNotice.Exported -> notice.result.let { e ->
            SmallNote(stringResource(R.string.recording_exported, e.sessionsExported, e.sessionsExcluded,
                e.sessionsEligibleForInference, e.gsrSamplesExported, e.gsrSeriesExported, e.filePath))
        }
        is ArchiveNotice.Failed -> SmallNote(notice.message, MaterialTheme.colorScheme.error)
        is ArchiveNotice.Saving -> SmallNote(stringResource(R.string.recording_publishing, notice.recordingId))
        is ArchiveNotice.Saved -> notice.outcome.let { o ->
            SmallNote(
                if (o.csvError == null) {
                    stringResource(R.string.recording_csv_saved, o.ecgRows, o.gsrRows, o.csvFiles.joinToString())
                } else {
                    stringResource(R.string.recording_csv_failed, o.csvError)
                },
                if (o.csvError == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
            )
            CloudNote(o.cloud)
        }
        is ArchiveNotice.Uploaded -> CloudNote(notice.result)
        null -> Unit
    }
    pendingDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.recording_delete_confirm_title)) },
            text = { Text(stringResource(R.string.recording_delete_confirm_text, id)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    actions.onDeleteRecording(id)
                }) { Text(stringResource(R.string.recording_delete)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.recording_cancel)) } }
        )
    }
}

@Composable
private fun SavedRecordingRow(
    r: StoredRecording,
    onExport: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSetParticipant: () -> Unit,
    onUpload: (String) -> Unit
) {
    val state = stringResource(
        when (r.state) {
            StoredRecordingState.OPEN -> R.string.recording_state_open
            StoredRecordingState.FINALIZED -> R.string.recording_state_finalized
            StoredRecordingState.RECOVERED -> R.string.recording_state_recovered
            StoredRecordingState.WRITE_FAILED -> R.string.recording_state_write_failed
            StoredRecordingState.DAMAGED -> R.string.recording_state_damaged
        }
    )
    val i = r.integrity
    SmallNote(stringResource(R.string.recording_saved_item, r.recordingId, state, i.ecgSamples, i.gsrSamples))
    SmallNote(
        if (i.streamComplete && r.recordingStatus == RecordingStatus.STOPPED) {
            stringResource(R.string.recording_verdict_complete)
        } else {
            stringResource(R.string.recording_verdict_issues, i.issues.joinToString { it.name }.ifEmpty { r.recordingStatus.name })
        }
    )
    if (SensorSourceKind.SIMULATED in r.sources) SmallNote(stringResource(R.string.recording_simulated))
    SmallNote(r.participantId?.let { stringResource(R.string.recording_participant_saved, it) }
        ?: stringResource(R.string.recording_participant_saved_none))
    if (r.state != StoredRecordingState.OPEN) {
        Row(horizontalArrangement = Arrangement.spacedBy(MindpulseSpacing.sm)) {
            TextButton(onClick = { onExport(r.recordingId) }) { Text(stringResource(R.string.recording_export)) }
            TextButton(onClick = onSetParticipant) { Text(stringResource(R.string.recording_participant_set)) }
            TextButton(onClick = { onDelete(r.recordingId) }) { Text(stringResource(R.string.recording_delete)) }
        }
        TextButton(onClick = { onUpload(r.recordingId) }) { Text(stringResource(R.string.recording_upload)) }
    }
}

@Composable
private fun CloudNote(result: com.mindful.app.domain.model.CloudUploadResult) {
    when (result) {
        com.mindful.app.domain.model.CloudUploadResult.NotConfigured ->
            SmallNote(stringResource(R.string.cloud_not_configured))
        is com.mindful.app.domain.model.CloudUploadResult.Uploaded ->
            SmallNote(stringResource(R.string.cloud_uploaded, result.documents))
        is com.mindful.app.domain.model.CloudUploadResult.Queued ->
            SmallNote(stringResource(R.string.cloud_queued, result.documents))
        is com.mindful.app.domain.model.CloudUploadResult.Failed ->
            SmallNote(stringResource(R.string.cloud_failed, result.message), MaterialTheme.colorScheme.error)
    }
}

/** Edits a recording's participant ID; only AIMH-P### or AIMH-T## (never a name) can be saved. */
@Composable
private fun ParticipantDialog(r: StoredRecording, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var text by rememberSaveable(r.recordingId) { mutableStateOf(r.participantId ?: "") }
    val normalised = com.mindful.app.domain.model.StudyIds.normalise(text)
    val valid = normalised.isEmpty() || com.mindful.app.domain.model.StudyIds.isParticipantId(normalised)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recording_participant_dialog_title, r.recordingId)) },
        text = {
            Column {
                OutlinedTextField(value = text, onValueChange = { text = it.take(12) }, singleLine = true,
                    label = { Text(stringResource(R.string.study_participant_label)) }, isError = !valid)
                Text(stringResource(if (valid) R.string.study_participant_hint else R.string.study_participant_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(normalised.ifEmpty { null }) }) { Text(stringResource(R.string.study_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.recording_cancel)) } }
    )
}

@Composable
private fun SmallNote(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}


/** The button text that sends [command], so a failure names what the user pressed. */
@Composable
private fun commandLabel(command: DeviceCommand): String = when (command) {
    DeviceCommand.START_ECG, DeviceCommand.START_GSR -> stringResource(R.string.sensor_cmd_start)
    DeviceCommand.STOP_ALL -> stringResource(R.string.sensor_cmd_stop)
    DeviceCommand.TEST_SIGNAL_ON -> stringResource(R.string.sensor_cmd_test_on)
    DeviceCommand.TEST_SIGNAL_OFF -> stringResource(R.string.sensor_cmd_test_off)
    DeviceCommand.INIT_ADS1292R -> command.name
}

@Composable
private fun StatsBlock(link: SensorLinkUiModel) {
    val s = link.stats
    val lines = buildList {
        add(stringResource(R.string.sensor_stats_ecg, s.ecgPackets, s.ecgSamples, s.ecgLostPackets, s.ecgLostSamples, s.ecgInvalidSamples))
        add(stringResource(R.string.sensor_stats_gsr, s.gsrPackets, s.gsrSamples, s.gsrLostPackets, s.gsrLostSamples))
        add(stringResource(R.string.sensor_stats_errors, s.decodeErrors, s.duplicatePackets, s.segments))
        s.lastDecodeError?.let { add(stringResource(R.string.sensor_stats_last_error, it)) }
        link.deviceStatus?.let { d ->
            add(stringResource(R.string.sensor_device_counters, d.ecgMissed, d.ecgBadStatus, d.gsrTimeouts, d.blePacketsDropped, d.attMtu))
            if (d.drdyTimeout) add(stringResource(R.string.sensor_device_drdy_timeout))
            if (d.mtuTooSmall) add(stringResource(R.string.sensor_device_mtu_too_small))
        }
    }
    lines.forEach {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The link state in words; also used by the Live screen. */
@Composable
internal fun linkStateText(state: DeviceLinkState): String = when (state) {
    DeviceLinkState.Idle -> stringResource(R.string.sensor_state_idle)
    DeviceLinkState.Scanning -> stringResource(R.string.sensor_state_scanning)
    is DeviceLinkState.Unavailable -> stringResource(
        when (state.reason) {
            LinkUnavailableReason.BLUETOOTH_NOT_SUPPORTED -> R.string.sensor_state_no_ble
            LinkUnavailableReason.BLUETOOTH_OFF -> R.string.sensor_state_bluetooth_off
            LinkUnavailableReason.PERMISSION_MISSING -> R.string.sensor_state_permission
        }
    )
    is DeviceLinkState.Connecting -> stringResource(R.string.sensor_state_connecting, state.device.name, state.attempt)
    is DeviceLinkState.Connected -> if (state.mtuTooSmall) {
        stringResource(R.string.sensor_state_connected_mtu_small, state.device.name, state.attMtu)
    } else {
        stringResource(R.string.sensor_state_connected, state.device.name, state.attMtu)
    }
    is DeviceLinkState.Reconnecting -> stringResource(
        R.string.sensor_state_reconnecting,
        state.delayMillis / 1000.0, state.attempt, state.maxAttempts, state.lastError
    )
    is DeviceLinkState.Disconnected -> stringResource(
        when (state.reason) {
            LinkEndReason.USER_DISCONNECTED -> R.string.sensor_state_disconnected_user
            LinkEndReason.RECONNECT_ATTEMPTS_EXHAUSTED -> R.string.sensor_state_disconnected_gave_up
            LinkEndReason.SOURCE_CHANGED -> R.string.sensor_state_disconnected_source
        }
    ) + (state.detail?.let { " ($it)" } ?: "")
}

private fun flagText(flag: DataQualityFlag): Int = when (flag) {
    DataQualityFlag.SIMULATED -> R.string.sensor_flag_simulated
    DataQualityFlag.TEST_SIGNAL -> R.string.sensor_flag_test_signal
    DataQualityFlag.RESPIRATION_UNVERIFIED -> R.string.sensor_flag_respiration
    DataQualityFlag.LEAD_OFF_NOT_MONITORED -> R.string.sensor_flag_lead_off
    DataQualityFlag.GAP_BEFORE -> R.string.sensor_flag_gap
    DataQualityFlag.GSR_UNVALIDATED -> R.string.sensor_flag_gsr
}
