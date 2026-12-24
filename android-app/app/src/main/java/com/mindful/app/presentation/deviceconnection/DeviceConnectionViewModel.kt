package com.mindful.app.presentation.deviceconnection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.core.flow.throttleLatest
import com.mindful.app.domain.model.BackgroundProtection
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.repository.DeviceLinkRepository
import com.mindful.app.domain.repository.RecordingArchiveRepository
import com.mindful.app.domain.repository.RecordingBackgroundStatus
import com.mindful.app.domain.repository.SensorRecordingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Exposes the sensor link, recording and saved recordings to the device
 * connection screen, and forwards the user's link actions.
 *
 * It only reshapes repository data for display: nothing here derives physiology.
 */
@HiltViewModel
class DeviceConnectionViewModel @Inject constructor(
    private val deviceLink: DeviceLinkRepository,
    private val recording: SensorRecordingRepository,
    private val archive: RecordingArchiveRepository,
    private val background: RecordingBackgroundStatus,
    private val study: com.mindful.app.domain.repository.StudyProfileRepository,
    private val publisher: com.mindful.app.domain.repository.SavedRecordingPublisher,
    private val autoProtocol: com.mindful.app.domain.repository.AutoProtocolRepository
) : ViewModel() {

    private val flags = MutableStateFlow(LiveFlags())
    private val assembly = MutableStateFlow<SessionAssemblyUi?>(null)
    private val archiveNotice = MutableStateFlow<ArchiveNotice?>(null)
    private val failedCommand = MutableStateFlow<DeviceCommand?>(null)

    init {
        // Lists saved recordings and recovers any the app could not close last time.
        viewModelScope.launch { archiveAction { archive.refresh() } }
        // The live trace and GSR reading are on the Live screen; diagnostics only need the flags.
        viewModelScope.launch {
            deviceLink.ecgBatches.collect { batch ->
                if (batch.qualityFlags != flags.value.ecg) flags.update { it.copy(ecg = batch.qualityFlags) }
            }
        }
        viewModelScope.launch {
            deviceLink.gsrBatches.collect { batch ->
                if (batch.qualityFlags != flags.value.gsr) flags.update { it.copy(gsr = batch.qualityFlags) }
            }
        }
    }

    // Display state only, throttled to the screen's needs. The recorder is fed
    // separately by the repository and never sees this throttle.
    private val link = combine(
        combine(deviceLink.source, deviceLink.linkState, deviceLink.discoveredDevices, ::Triple),
        combine(deviceLink.deviceInfo, deviceLink.deviceStatus, deviceLink.streamStats, ::Triple),
        flags,
        combine(recording.summary, assembly, archive.recordings, archiveNotice, background.protection, ::RecordingPart),
        combine(failedCommand, study.profile, autoProtocol.state, ::Triple)
    ) { (source, state, devices), (info, status, stats), live, (rec, assembled, saved, notice, protection), (failed, profile, auto) ->
        SensorLinkUiModel(
            source = source,
            linkState = state,
            devices = devices,
            deviceInfo = info,
            deviceStatus = status,
            stats = stats,
            qualityFlags = live.ecg + live.gsr,
            recording = rec,
            sessionAssembly = assembled,
            savedRecordings = saved,
            archiveNotice = notice,
            backgroundProtection = protection,
            failedCommand = failed,
            currentParticipantId = profile.participantId,
            autoProtocol = auto
        )
    }.throttleLatest(UI_REFRESH_MILLIS)

    val uiState: StateFlow<DeviceConnectionUiState> = link
        .map<SensorLinkUiModel, DeviceConnectionUiState> { DeviceConnectionUiState.Content(it) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
            initialValue = DeviceConnectionUiState.Loading
        )

    fun onSelectSource(kind: SensorSourceKind) {
        flags.value = LiveFlags()
        deviceLink.selectSource(kind)
    }

    fun onScan() = deviceLink.startScan()

    fun onStopScan() = deviceLink.stopScan()

    fun onConnect(device: SensorDevice) {
        flags.value = LiveFlags()
        deviceLink.connect(device)
    }

    fun onDisconnect() = deviceLink.disconnect()

    /** Starting creates the recording's journal, so it runs off the main thread. */
    fun onStartRecording() {
        assembly.value = null
        viewModelScope.launch(Dispatchers.IO) { recording.start() }
    }

    /**
     * Stops and saves the recording and cuts it into ECG sessions, then exports it, writes its
     * CSV files to the phone's Download/Mindpulse folder and uploads it to Firebase if set up.
     */
    fun onStopRecording() {
        autoProtocol.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            recording.stop()
            val sessions = recording.assembleEcgSessions()
            assembly.value = SessionAssemblyUi(
                sessions = sessions.size,
                eligibleForInference = sessions.count { it.eligibility.eligibleForInference },
                reasons = sessions.flatMap { it.eligibility.reasons }.distinct()
            )
            val id = recording.snapshot()?.recordingId ?: return@launch
            archiveNotice.value = ArchiveNotice.Saving(id)
            archiveAction { archiveNotice.value = ArchiveNotice.Saved(publisher.publish(id)) }
        }
    }

    /** Starts the automatic session: 2 min 10 s each of Baseline, Stress task ([taskLabel]) and Recovery, then Stop and save. */
    fun onStartAutoProtocol(taskLabel: String) {
        assembly.value = null
        archiveNotice.value = null
        autoProtocol.start(taskLabel)
    }

    fun onCancelAutoProtocol() = autoProtocol.cancel()

    /** Sends a saved recording to Firebase again, for example after it failed without internet. */
    fun onUploadRecording(recordingId: String) {
        viewModelScope.launch {
            archiveNotice.value = ArchiveNotice.Saving(recordingId)
            archiveAction { archiveNotice.value = ArchiveNotice.Uploaded(recordingId, publisher.upload(recordingId)) }
        }
    }

    /** Marks a protocol phase (null ends the current one) in the running recording; writes to storage. */
    fun onMarkPhase(phase: ProtocolPhase?, taskLabel: String) {
        viewModelScope.launch(Dispatchers.IO) { recording.markPhase(phase, taskLabel.ifBlank { null }) }
    }

    fun onExportRecording(recordingId: String) {
        viewModelScope.launch {
            archiveAction { archiveNotice.value = ArchiveNotice.Exported(archive.exportEcgSessions(recordingId)) }
        }
    }

    /** Sets or clears a saved recording's participant ID; an invalid code is reported, never stored. */
    fun onSetParticipant(recordingId: String, participantId: String?) {
        viewModelScope.launch { archiveAction { archive.setParticipantId(recordingId, participantId) } }
    }

    fun onDeleteRecording(recordingId: String) {
        viewModelScope.launch { archiveAction { archive.delete(recordingId) } }
    }

    private suspend fun archiveAction(action: suspend () -> Unit) {
        try {
            action()
        } catch (e: RecordingArchiveException) {
            archiveNotice.value = ArchiveNotice.Failed(e.message ?: "storage error")
        }
    }

    /** Sends commands in order, stopping at the first one that cannot be written, and says which one failed. */
    fun onCommands(vararg commands: DeviceCommand) {
        failedCommand.value = null
        viewModelScope.launch {
            for (command in commands) {
                if (!deviceLink.send(command)) {
                    failedCommand.value = command
                    break
                }
            }
        }
    }

    private data class RecordingPart(
        val summary: RecordingSummary,
        val assembly: SessionAssemblyUi?,
        val saved: List<StoredRecording>,
        val notice: ArchiveNotice?,
        val protection: BackgroundProtection
    )

    private data class LiveFlags(
        val ecg: Set<DataQualityFlag> = emptySet(),
        val gsr: Set<DataQualityFlag> = emptySet()
    )

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L

        /** At most ten screen updates a second; samples are not affected. */
        const val UI_REFRESH_MILLIS = 100L
    }
}
