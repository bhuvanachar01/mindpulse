package com.mindful.app.domain.model

/** Where a saved recording stands in local storage. */
enum class StoredRecordingState {
    /** Being written by the recorder now. */
    OPEN,
    /** Closed by the app; its journal ends with an end marker and matches the stored checksum. */
    FINALIZED,
    /** The app stopped before closing it; recovered from the journal up to the last intact record. */
    RECOVERED,
    /** A write failed while recording; the saved copy ends at the failure. */
    WRITE_FAILED,
    /** The journal is missing, unreadable, or no longer matches its checksum. */
    DAMAGED
}

/** One saved recording as listed in the local catalogue. */
data class StoredRecording(
    val recordingId: String,
    val state: StoredRecordingState,
    val recordingStatus: RecordingStatus,
    val startedAtWallMillis: Long,
    val endedAtWallMillis: Long?,
    val sources: Set<SensorSourceKind>,
    val integrity: RecordingIntegrity,
    val journalBytes: Long?,
    val journalSha256: String?,
    /** Why the recording is in its state, when that is not obvious (recovery, damage, write error). */
    val detail: String?,
    /** Pseudonymous study code (AIMH-P### / AIMH-T##) or null; written into exports. */
    val participantId: String? = null
)

/** What an ECG session export wrote, and whether it read back valid. */
data class EcgExportResult(
    val recordingId: String,
    val filePath: String,
    val checksumFilePath: String,
    val bytes: Long,
    val sessionsExported: Int,
    /** Sessions left out because the export contract cannot describe them (for example, unknown rate). */
    val sessionsExcluded: Int,
    val sessionsEligibleForInference: Int,
    /** The written file was read back, validated against the contract and matched the source data. */
    val verified: Boolean,
    /** Gap-free GSR series written, and the raw GSR samples they hold (every stored GSR sample). */
    val gsrSeriesExported: Int = 0,
    val gsrSamplesExported: Long = 0
)

/** A saved recording could not be read, written, exported or deleted. */
class RecordingArchiveException(message: String, cause: Throwable? = null) : Exception(message, cause)
