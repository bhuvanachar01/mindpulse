package com.mindful.app.domain.repository

import com.mindful.app.domain.model.CloudUploadResult
import com.mindful.app.domain.model.SavedRecordingOutcome

/** What happens to a recording once it is saved: export, CSV copies on the phone, and the cloud upload. */
interface SavedRecordingPublisher {
    /** Exports [recordingId], writes its CSV files to the phone's Downloads, and uploads it to Firebase if set up. */
    suspend fun publish(recordingId: String): SavedRecordingOutcome

    /** Uploads an already saved recording again, for example after it failed offline. */
    suspend fun upload(recordingId: String): CloudUploadResult
}
