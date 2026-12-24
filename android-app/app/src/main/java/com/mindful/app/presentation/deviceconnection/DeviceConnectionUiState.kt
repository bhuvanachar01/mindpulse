package com.mindful.app.presentation.deviceconnection

import com.mindful.app.domain.model.BackgroundProtection
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgExportResult
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.model.StreamStats

/**
 * What the device connection screen can show at any moment.
 */
sealed interface DeviceConnectionUiState {

    /** No device status has arrived yet. */
    data object Loading : DeviceConnectionUiState

    /** The sensor link to the AIMH device or its simulator, ready to render. */
    data class Content(
        val link: SensorLinkUiModel
    ) : DeviceConnectionUiState
}

/** Everything the sensor-link section renders. */
data class SensorLinkUiModel(
    val source: SensorSourceKind = SensorSourceKind.SIMULATED,
    val linkState: DeviceLinkState = DeviceLinkState.Idle,
    val devices: List<SensorDevice> = emptyList(),
    val deviceInfo: SensorDeviceInfo? = null,
    val deviceStatus: SensorDeviceStatus? = null,
    val stats: StreamStats = StreamStats(),
    val qualityFlags: Set<DataQualityFlag> = emptySet(),
    val recording: RecordingSummary = RecordingSummary(),
    val sessionAssembly: SessionAssemblyUi? = null,
    /** Recordings saved on the phone, newest first. */
    val savedRecordings: List<StoredRecording> = emptyList(),
    val archiveNotice: ArchiveNotice? = null,
    /** Whether the running recording survives the screen turning off or the user leaving the app. */
    val backgroundProtection: BackgroundProtection = BackgroundProtection.NOT_NEEDED,
    /** The last device command that could not be written, until the next attempt. */
    val failedCommand: DeviceCommand? = null,
    /** The study profile's participant, given to each new recording; null when none is set. */
    val currentParticipantId: String? = null,
    /** The automatic 6.5-minute session (2 min 10 s per phase), if one is running or has just finished. */
    val autoProtocol: com.mindful.app.domain.model.AutoProtocolState = com.mindful.app.domain.model.AutoProtocolState()
)

/** Outcome of cutting the last recording into ECG sessions. */
data class SessionAssemblyUi(
    val sessions: Int,
    val eligibleForInference: Int,
    val reasons: List<String>
)

/** Outcome of the last action on a saved recording. */
sealed interface ArchiveNotice {
    data class Exported(val result: EcgExportResult) : ArchiveNotice
    data class Failed(val message: String) : ArchiveNotice
    /** Exporting, writing CSV files and uploading [recordingId] after a save or an upload tap. */
    data class Saving(val recordingId: String) : ArchiveNotice
    data class Saved(val outcome: com.mindful.app.domain.model.SavedRecordingOutcome) : ArchiveNotice
    data class Uploaded(val recordingId: String, val result: com.mindful.app.domain.model.CloudUploadResult) : ArchiveNotice
}
