package com.mindful.app.data.recording.store

import com.mindful.app.domain.model.StoredRecording

/**
 * JVM stand-in for [SqliteRecordingCatalog] (the platform database needs a
 * device; it is covered by the instrumented tests). Sharing one instance between
 * two stores plays the part of the database surviving an app restart.
 */
class InMemoryRecordingCatalog : RecordingCatalog {
    private val rows = LinkedHashMap<String, StoredRecording>()

    @Synchronized
    override fun insert(entry: StoredRecording) {
        check(entry.recordingId !in rows) { "recording ${entry.recordingId} is already catalogued" }
        rows[entry.recordingId] = entry
    }

    @Synchronized
    override fun update(entry: StoredRecording) {
        check(entry.recordingId in rows) { "no catalogue entry for ${entry.recordingId}" }
        rows[entry.recordingId] = entry
    }

    @Synchronized
    override fun get(recordingId: String): StoredRecording? = rows[recordingId]

    @Synchronized
    override fun list(): List<StoredRecording> =
        rows.values.sortedWith(compareByDescending<StoredRecording> { it.startedAtWallMillis }.thenByDescending { it.recordingId })

    @Synchronized
    override fun delete(recordingId: String) {
        rows.remove(recordingId)
    }
}
