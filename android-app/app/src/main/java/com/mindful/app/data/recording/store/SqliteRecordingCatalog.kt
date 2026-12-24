package com.mindful.app.data.recording.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.model.StoredRecordingState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [RecordingCatalog] in the platform's SQLite database: one row per recording,
 * every write in its own transaction. Enum values are stored by name.
 * [databaseName] null keeps the database in memory (instrumented tests).
 */
@Singleton
class SqliteRecordingCatalog(context: Context, databaseName: String?) : RecordingCatalog {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context, DATABASE_NAME)

    private val helper = Helper(context.applicationContext, databaseName)

    override fun insert(entry: StoredRecording) {
        transaction { db ->
            try {
                db.insertOrThrow(TABLE, null, values(entry))
            } catch (e: SQLiteConstraintException) {
                throw IllegalStateException("recording ${entry.recordingId} is already catalogued", e)
            }
        }
    }

    override fun update(entry: StoredRecording) {
        transaction { db ->
            val n = db.update(TABLE, values(entry), "$C_ID = ?", arrayOf(entry.recordingId))
            check(n == 1) { "no catalogue entry for ${entry.recordingId}" }
        }
    }

    override fun get(recordingId: String): StoredRecording? =
        helper.readableDatabase.query(TABLE, null, "$C_ID = ?", arrayOf(recordingId), null, null, null)
            .use { c -> if (c.moveToFirst()) read(c) else null }

    override fun list(): List<StoredRecording> =
        helper.readableDatabase.query(TABLE, null, null, null, null, null, "$C_STARTED DESC, $C_ID DESC")
            .use { c -> buildList { while (c.moveToNext()) add(read(c)) } }

    override fun delete(recordingId: String) {
        transaction { db -> db.delete(TABLE, "$C_ID = ?", arrayOf(recordingId)) }
    }

    fun close() = helper.close()

    private inline fun transaction(block: (SQLiteDatabase) -> Unit) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun values(e: StoredRecording) = ContentValues().apply {
        val i = e.integrity
        put(C_ID, e.recordingId)
        put(C_STATE, e.state.name)
        put(C_STATUS, e.recordingStatus.name)
        put(C_STARTED, e.startedAtWallMillis)
        put(C_ENDED, e.endedAtWallMillis)
        put(C_SOURCES, e.sources.joinToString(",") { it.name })
        put(C_ECG, i.ecgSamples)
        put(C_GSR, i.gsrSamples)
        put(C_ECG_INVALID, i.ecgInvalidSamples)
        put(C_LOST_PACKETS, i.lostPackets)
        put(C_LOST_SAMPLES, i.lostSamples)
        put(C_DUPLICATES, i.duplicatePackets)
        put(C_MALFORMED, i.malformedValues)
        put(C_OVERFLOW, i.transportOverflowEvents)
        put(C_DISCARDED, i.samplesDiscardedAtCapacity)
        put(C_LINK_LOSSES, i.linkLosses)
        put(C_SEGMENTS, i.segments)
        put(C_INTERRUPTED, i.interrupted)
        put(C_DAMAGED, i.journalDamaged)
        put(C_WRITE_FAILED, i.storageWriteFailed)
        put(C_BYTES, e.journalBytes)
        put(C_SHA, e.journalSha256)
        put(C_DETAIL, e.detail)
        put(C_PARTICIPANT, e.participantId)
    }

    private fun read(c: Cursor): StoredRecording {
        fun long(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
        fun longOrNull(col: String) = c.getColumnIndexOrThrow(col).let { if (c.isNull(it)) null else c.getLong(it) }
        fun str(col: String): String? = c.getColumnIndexOrThrow(col).let { if (c.isNull(it)) null else c.getString(it) }
        fun bool(col: String) = long(col) != 0L
        return StoredRecording(
            recordingId = str(C_ID)!!,
            state = StoredRecordingState.valueOf(str(C_STATE)!!),
            recordingStatus = RecordingStatus.valueOf(str(C_STATUS)!!),
            startedAtWallMillis = long(C_STARTED),
            endedAtWallMillis = longOrNull(C_ENDED),
            sources = str(C_SOURCES)!!.split(',').filter { it.isNotEmpty() }.mapTo(LinkedHashSet()) { SensorSourceKind.valueOf(it) },
            integrity = RecordingIntegrity(
                ecgSamples = long(C_ECG),
                gsrSamples = long(C_GSR),
                ecgInvalidSamples = long(C_ECG_INVALID),
                lostPackets = long(C_LOST_PACKETS),
                lostSamples = long(C_LOST_SAMPLES),
                duplicatePackets = long(C_DUPLICATES),
                malformedValues = long(C_MALFORMED),
                transportOverflowEvents = long(C_OVERFLOW),
                samplesDiscardedAtCapacity = long(C_DISCARDED),
                linkLosses = long(C_LINK_LOSSES).toInt(),
                segments = long(C_SEGMENTS).toInt(),
                interrupted = bool(C_INTERRUPTED),
                journalDamaged = bool(C_DAMAGED),
                storageWriteFailed = bool(C_WRITE_FAILED)
            ),
            journalBytes = longOrNull(C_BYTES),
            journalSha256 = str(C_SHA),
            detail = str(C_DETAIL),
            participantId = str(C_PARTICIPANT)
        )
    }

    private class Helper(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, SCHEMA_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE (
                    $C_ID TEXT PRIMARY KEY NOT NULL,
                    $C_STATE TEXT NOT NULL,
                    $C_STATUS TEXT NOT NULL,
                    $C_STARTED INTEGER NOT NULL,
                    $C_ENDED INTEGER,
                    $C_SOURCES TEXT NOT NULL,
                    $C_ECG INTEGER NOT NULL,
                    $C_GSR INTEGER NOT NULL,
                    $C_ECG_INVALID INTEGER NOT NULL,
                    $C_LOST_PACKETS INTEGER NOT NULL,
                    $C_LOST_SAMPLES INTEGER NOT NULL,
                    $C_DUPLICATES INTEGER NOT NULL,
                    $C_MALFORMED INTEGER NOT NULL,
                    $C_OVERFLOW INTEGER NOT NULL,
                    $C_DISCARDED INTEGER NOT NULL,
                    $C_LINK_LOSSES INTEGER NOT NULL,
                    $C_SEGMENTS INTEGER NOT NULL,
                    $C_INTERRUPTED INTEGER NOT NULL,
                    $C_DAMAGED INTEGER NOT NULL,
                    $C_WRITE_FAILED INTEGER NOT NULL,
                    $C_BYTES INTEGER,
                    $C_SHA TEXT,
                    $C_DETAIL TEXT,
                    $C_PARTICIPANT TEXT
                )
                """.trimIndent()
            )
        }

        // Version 2 adds the participant ID; rows from version 1 keep null (not collected).
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) db.execSQL("ALTER TABLE $TABLE ADD COLUMN $C_PARTICIPANT TEXT")
        }
    }

    private companion object {
        const val DATABASE_NAME = "aimh_recordings.db"
        const val SCHEMA_VERSION = 2
        const val TABLE = "recordings"
        const val C_ID = "recording_id"
        const val C_STATE = "state"
        const val C_STATUS = "recording_status"
        const val C_STARTED = "started_at_wall_ms"
        const val C_ENDED = "ended_at_wall_ms"
        const val C_SOURCES = "sources"
        const val C_ECG = "ecg_samples"
        const val C_GSR = "gsr_samples"
        const val C_ECG_INVALID = "ecg_invalid_samples"
        const val C_LOST_PACKETS = "lost_packets"
        const val C_LOST_SAMPLES = "lost_samples"
        const val C_DUPLICATES = "duplicate_packets"
        const val C_MALFORMED = "malformed_values"
        const val C_OVERFLOW = "transport_overflow_events"
        const val C_DISCARDED = "samples_discarded_at_capacity"
        const val C_LINK_LOSSES = "link_losses"
        const val C_SEGMENTS = "segments"
        const val C_INTERRUPTED = "interrupted"
        const val C_DAMAGED = "journal_damaged"
        const val C_WRITE_FAILED = "storage_write_failed"
        const val C_BYTES = "journal_bytes"
        const val C_SHA = "journal_sha256"
        const val C_DETAIL = "detail"
        const val C_PARTICIPANT = "participant_id"
    }
}
