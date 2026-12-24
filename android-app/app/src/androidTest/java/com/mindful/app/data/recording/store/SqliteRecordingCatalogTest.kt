package com.mindful.app.data.recording.store

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.model.StoredRecordingState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** The catalogue in the platform's SQLite, on a device or emulator. */
@RunWith(AndroidJUnit4::class)
class SqliteRecordingCatalogTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "test_catalog_${System.nanoTime()}.db"

    @After
    fun deleteDatabase() {
        context.deleteDatabase(name)
    }

    private fun entry(id: String, started: Long, state: StoredRecordingState = StoredRecordingState.FINALIZED) = StoredRecording(
        recordingId = id,
        state = state,
        recordingStatus = RecordingStatus.STOPPED_CAPACITY,
        startedAtWallMillis = started,
        endedAtWallMillis = started + 1_800_000,
        sources = linkedSetOf(SensorSourceKind.BLE_DEVICE, SensorSourceKind.SIMULATED),
        integrity = RecordingIntegrity(
            ecgSamples = 225_000, gsrSamples = 230_400, ecgInvalidSamples = 3, lostPackets = 4, lostSamples = 40,
            duplicatePackets = 5, malformedValues = 6, transportOverflowEvents = 7, samplesDiscardedAtCapacity = 8,
            linkLosses = 9, segments = 10, interrupted = true, journalDamaged = true, storageWriteFailed = true
        ),
        journalBytes = 8_500_000,
        journalSha256 = "ab".repeat(32),
        detail = "the app stopped before the recording was closed"
    )

    @Test
    fun everyFieldSurvivesClosingAndReopeningTheDatabase() {
        val first = SqliteRecordingCatalog(context, name)
        val a = entry("rec-1", 1_000)
        val b = entry("rec-2", 2_000, StoredRecordingState.RECOVERED)
            .copy(endedAtWallMillis = null, journalBytes = null, journalSha256 = null, detail = null, sources = emptySet())
        first.insert(a)
        first.insert(b)
        first.close()

        val reopened = SqliteRecordingCatalog(context, name)
        assertEquals(listOf(b, a), reopened.list())   // newest first, every field intact
        assertEquals(a, reopened.get("rec-1"))
        assertNull(reopened.get("rec-3"))
        reopened.close()
    }

    @Test
    fun aDuplicateInsertFailsAndChangesNothing() {
        val c = SqliteRecordingCatalog(context, name)
        val a = entry("rec-1", 1_000)
        c.insert(a)
        try {
            c.insert(a.copy(detail = "second"))
            fail("duplicate accepted")
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf(a), c.list())
        c.close()
    }

    @Test
    fun updatingAMissingEntryFailsAndIsRolledBack() {
        val c = SqliteRecordingCatalog(context, name)
        try {
            c.update(entry("rec-9", 1))
            fail("update of a missing entry accepted")
        } catch (_: IllegalStateException) {
        }
        assertEquals(emptyList<StoredRecording>(), c.list())
        c.close()
    }

    @Test
    fun updateReplacesAndDeleteRemoves() {
        val c = SqliteRecordingCatalog(context, name)
        val a = entry("rec-1", 1_000, StoredRecordingState.OPEN)
        c.insert(a)
        val finalized = a.copy(state = StoredRecordingState.FINALIZED, integrity = RecordingIntegrity(ecgSamples = 1))
        c.update(finalized)
        assertEquals(finalized, c.get("rec-1"))
        c.delete("rec-1")
        assertNull(c.get("rec-1"))
        c.close()
    }

    @Test
    fun participantIdSurvivesReopening() {
        val c = SqliteRecordingCatalog(context, name)
        c.insert(entry("rec-p", 3_000).copy(participantId = "AIMH-P001"))
        c.close()
        assertEquals("AIMH-P001", SqliteRecordingCatalog(context, name).get("rec-p")!!.participantId)
    }

    /** A database written by the previous app version (schema 1, no participant column) is upgraded in place. */
    @Test
    fun aVersion1DatabaseIsUpgradedKeepingItsRows() {
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val db = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL(
            "CREATE TABLE recordings (recording_id TEXT PRIMARY KEY NOT NULL, state TEXT NOT NULL, recording_status TEXT NOT NULL, " +
                "started_at_wall_ms INTEGER NOT NULL, ended_at_wall_ms INTEGER, sources TEXT NOT NULL, ecg_samples INTEGER NOT NULL, " +
                "gsr_samples INTEGER NOT NULL, ecg_invalid_samples INTEGER NOT NULL, lost_packets INTEGER NOT NULL, lost_samples INTEGER NOT NULL, " +
                "duplicate_packets INTEGER NOT NULL, malformed_values INTEGER NOT NULL, transport_overflow_events INTEGER NOT NULL, " +
                "samples_discarded_at_capacity INTEGER NOT NULL, link_losses INTEGER NOT NULL, segments INTEGER NOT NULL, " +
                "interrupted INTEGER NOT NULL, journal_damaged INTEGER NOT NULL, storage_write_failed INTEGER NOT NULL, " +
                "journal_bytes INTEGER, journal_sha256 TEXT, detail TEXT)"
        )
        db.execSQL("INSERT INTO recordings VALUES ('rec-old','FINALIZED','STOPPED',1000,2000,'BLE_DEVICE',10,10,0,0,0,0,0,0,0,0,1,0,0,0,123,NULL,NULL)")
        db.version = 1
        db.close()

        val c = SqliteRecordingCatalog(context, name)
        val old = c.get("rec-old")!!
        assertEquals(10L, old.integrity.ecgSamples)
        assertNull("rows from version 1 have no participant", old.participantId)
        c.update(old.copy(participantId = "AIMH-T02"))
        assertEquals("AIMH-T02", c.get("rec-old")!!.participantId)
    }
}
