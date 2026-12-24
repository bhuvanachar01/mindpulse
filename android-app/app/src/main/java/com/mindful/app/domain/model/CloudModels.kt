package com.mindful.app.domain.model

/** What happened when a saved recording was sent to the Firebase project. */
sealed interface CloudUploadResult {
    /** No google-services.json was built into the app, so there is no Firebase project to send to. */
    data object NotConfigured : CloudUploadResult

    /** Firebase confirmed every document. */
    data class Uploaded(val documents: Int) : CloudUploadResult

    /** Written to Firebase's queue on the phone; it is sent when the phone is online. */
    data class Queued(val documents: Int) : CloudUploadResult

    data class Failed(val message: String) : CloudUploadResult
}

/** The result of saving a recording: the checked export, its CSV copies on the phone, and the cloud upload. */
data class SavedRecordingOutcome(
    val recordingId: String,
    val export: EcgExportResult,
    /** Where the CSV files were written, as shown to the user (for example Download/Mindpulse/rec-…_ecg.csv). */
    val csvFiles: List<String>,
    val ecgRows: Int,
    val gsrRows: Int,
    /** Set when the CSV files could not be written; the export and the recording are still saved. */
    val csvError: String?,
    val cloud: CloudUploadResult
)
