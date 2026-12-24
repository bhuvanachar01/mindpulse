package com.mindful.app.data.recording.store

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.data.recording.export.EcgExportReader
import com.mindful.app.data.recording.export.ExportProvenance
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.PersistenceStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecordingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The whole save path on a device or emulator: platform SQLite, app storage,
 * file sync and rename. Batches are scripted test values, not physiology.
 */
@RunWith(AndroidJUnit4::class)
class RecordingStoreOnDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "test_store_${System.nanoTime()}.db"
    private val root = File(context.cacheDir, "store-test-${System.nanoTime()}")
    private var now = 1_700_000_000_000L
    private val clock = WallClock { now++ }
    private val sinks = ArrayList<JournalSink>()
    private val catalogs = ArrayList<SqliteRecordingCatalog>()

    @After
    fun cleanUp() {
        catalogs.forEach { it.close() }
        context.deleteDatabase(dbName)
        root.deleteRecursively()
    }

    /** A fresh catalogue and store over the same database and directory: what an app restart sees. */
    private fun store(): RecordingStore {
        val catalog = SqliteRecordingCatalog(context, dbName).also { catalogs += it }
        return RecordingStore(
            RecordingStorageLocations(File(root, "journals"), File(root, "exports")), catalog, clock,
            ExportProvenance("com.mindful.app", "test"), Dispatchers.Unconfined,
            openSink = { f -> FileJournalSink(f).also { sinks += it } }
        )
    }

    private val device = SensorDevice("AA:BB:CC:DD:EE:FF", "AIMH-0C6C", SensorSourceKind.BLE_DEVICE)
    private val info = SensorDeviceInfo("test-fw", 125.0, 12, 4, 2_420, 4_096, 128, listOf(0, 160, 64))

    private fun batch(first: Long) = EcgSampleBatch(
        SensorSourceKind.BLE_DEVICE, 1, first, List(10) { (first + it).toInt() * 3 }, List(10) { 0 }, 0,
        1_000_000L + (first - 1) * 8_021, 9 * 8_021L, 0L, setOf(DataQualityFlag.LEAD_OFF_NOT_MONITORED)
    )

    private fun SensorRecorder.recordPackets(packets: Int, gapAfter: Int = -1) {
        start()
        onLinkStarting(device, SensorSourceKind.BLE_DEVICE)
        onDeviceInfo(info)
        repeat(packets) { k ->
            val gap = k == gapAfter + 1 && gapAfter >= 0
            onEcg(batch(1L + 10 * k + if (gapAfter in 0 until k) 20 else 0), if (gap) 2 else 0, if (gap) 20 else 0)
        }
    }

    @Test
    fun aSavedRecordingReadsBackAfterTheAppRestarts() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store())
        rec.recordPackets(300, gapAfter = 99)
        rec.onLinkEnded(SegmentEndReason.LINK_LOST, "GATT status 8")
        rec.stop()
        assertEquals(PersistenceStatus.SAVED, rec.summary.value.persistence)
        val live = rec.snapshot()!!

        val restarted = store()
        runBlocking { restarted.refresh() }
        val entry = restarted.recordings.value.single()
        assertEquals(StoredRecordingState.FINALIZED, entry.state)
        assertEquals(live.integrity, entry.integrity)
        val loaded = runBlocking { restarted.load(live.recordingId) }
        assertEquals(live.integrity, loaded.integrity)
        val a = live.segments.single().ecgRuns.single()
        val b = loaded.segments.single().ecgRuns.single()
        assertArrayEquals(a.sampleIndex, b.sampleIndex)
        assertArrayEquals(a.ecgCounts, b.ecgCounts)
        assertArrayEquals(a.deviceTimeUs, b.deviceTimeUs)
        assertEquals(a.gaps, b.gaps)
        assertEquals(SegmentEndReason.LINK_LOST, loaded.segments.single().endReason)

        val export = runBlocking { restarted.exportEcgSessions(live.recordingId) }
        assertTrue(export.verified)
        assertEquals(2, export.sessionsExported)   // split at the gap
        val file = EcgExportReader.read(File(export.filePath))
        assertEquals(3_000, file.sessions.sumOf { it.ecgCounts.size })
        assertTrue(file.sessions.none { it.eligibleForInference })
    }

    @Test
    fun aRecordingCutOffByTheAppDyingIsRecoveredAsInterrupted() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store())
        rec.recordPackets(120)
        sinks.last().close()   // the process dies here

        val restarted = store()
        runBlocking { restarted.refresh() }
        val entry = restarted.recordings.value.single()
        assertEquals(StoredRecordingState.RECOVERED, entry.state)
        assertTrue(entry.integrity.interrupted)
        assertFalse(entry.integrity.appLossless)
        assertEquals(1_200L, entry.integrity.ecgSamples)
        val loaded = runBlocking { restarted.load(entry.recordingId) }
        assertEquals(SegmentEndReason.INTERRUPTED, loaded.segments.single().endReason)
    }
}
