package com.mindful.app.data.recording.store

import com.mindful.app.domain.model.StoredRecording

/**
 * The transactional index of saved recordings: which recordings exist, their
 * state, integrity and journal checksum. The journals hold the recorded data.
 * Every call is atomic; a failed call leaves the catalogue unchanged.
 */
interface RecordingCatalog {
    /** Adds an entry. Throws [IllegalStateException] if the id is already catalogued. */
    fun insert(entry: StoredRecording)

    /** Replaces an existing entry. Throws [IllegalStateException] if there is none. */
    fun update(entry: StoredRecording)

    fun get(recordingId: String): StoredRecording?

    /** Newest first. */
    fun list(): List<StoredRecording>

    fun delete(recordingId: String)
}
