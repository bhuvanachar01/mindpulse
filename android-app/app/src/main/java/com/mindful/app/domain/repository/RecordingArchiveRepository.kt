package com.mindful.app.domain.repository

import com.mindful.app.domain.model.EcgExportResult
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.StoredRecording
import kotlinx.coroutines.flow.StateFlow

/**
 * Recordings saved on the phone, and their export for the Python pipeline.
 *
 * Saving happens while recording ([SensorRecordingRepository]); this side lists,
 * recovers, loads, exports and deletes. A recording is never described as
 * complete or lossless when its saved copy shows otherwise. All functions do
 * their storage work off the main thread and throw
 * [com.mindful.app.domain.model.RecordingArchiveException] on failure.
 */
interface RecordingArchiveRepository {
    /** Saved recordings, newest first. Updated by [refresh] and by every change made here. */
    val recordings: StateFlow<List<StoredRecording>>

    /** Recovers recordings the app could not close (killed or crashed), then reloads [recordings]. */
    suspend fun refresh()

    /** Reads a saved recording back from storage, with its integrity as found there. */
    suspend fun load(recordingId: String): Recording

    /** Writes the recording's ECG sessions in the documented export format and verifies the file. */
    suspend fun exportEcgSessions(recordingId: String): EcgExportResult

    /** Sets or clears a recording's participant ID (AIMH-P### or AIMH-T##). Throws on an invalid code. */
    suspend fun setParticipantId(recordingId: String, participantId: String?)

    /** Deletes a saved recording. The recording being written cannot be deleted. */
    suspend fun delete(recordingId: String)
}
