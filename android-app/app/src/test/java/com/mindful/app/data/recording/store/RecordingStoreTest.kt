package com.mindful.app.data.recording.store

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingAssertions.assertSameRecording
import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.SIM
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.gsr
import com.mindful.app.data.recording.RecordingFixtures.info
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.data.recording.export.EcgExportReader
import com.mindful.app.data.recording.export.ExportProvenance
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.IntegrityIssue
import com.mindful.app.domain.model.PersistenceStatus
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecordingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class RecordingStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private val clock = WallClock { now++ }
    private val catalog = InMemoryRecordingCatalog()
    private val sinks = ArrayList<JournalSink>()

    private fun store(
        limits: StorageLimits = StorageLimits(),
        freeBytes: (File) -> Long = { Long.MAX_VALUE },
        openSink: (File) -> JournalSink = { FileJournalSink(it) }
    ) = RecordingStore(
        RecordingStorageLocations(File(tmp.root, "journals"), File(tmp.root, "exports")),
        catalog, clock, ExportProvenance("com.mindful.app.test", "test"), Dispatchers.Unconfined,
        limits, freeBytes, { f -> openSink(f).also { sinks += it } }
    )

    /** A recording that exercises every kind of event: gaps, invalid samples, test signal, GSR, status, link loss. */
    private fun SensorRecorder.recordEverything() {
        start()
        onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        onDeviceInfo(info())
        repeat(10) { k -> onEcg(ecg(1L + 10 * k), 0, 0) }
        check(markPhase(ProtocolPhase.BASELINE, "seated rest"))
        repeat(10) { k -> onEcg(ecg(101L + 10 * k), 0, 0) }
        check(markPhase(ProtocolPhase.STRESS_TASK, "Stroop"))
        onEcg(ecg(231), lostPackets = 2, lostSamples = 20)                       // gap
        onEcg(ecg(241, invalidMask = 0b100), 0, 0)                              // invalid sample
        onEcg(ecg(251, flags = setOf(DataQualityFlag.TEST_SIGNAL)), 0, 0)        // test signal
        repeat(5) { k -> onGsr(gsr(10L * k), 0, 0) }
        onDeviceStatus(status(ecgFrames = 260))
        onDuplicatePacket()
        onMalformedValue()
        onLinkEnded(SegmentEndReason.LINK_LOST, "GATT status 8")
        onLinkStarting(SIM, SensorSourceKind.SIMULATED)
        onDeviceInfo(info().copy(firmwareVersion = "simulated (in-app)"))
        repeat(10) { k -> onEcg(ecg(1L + 10 * k, source = SensorSourceKind.SIMULATED, segment = 3), 0, 0) }
        check(markPhase(ProtocolPhase.RECOVERY, null))
        onEcg(ecg(1, source = SensorSourceKind.SIMULATED, segment = 4, firstTimeUs = 90_000_000), 0, 0)   // new run
    }

    @Test
    fun `a finished recording reads back identically after the store is recreated`() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store())
        rec.recordEverything()
        rec.stop()
        assertEquals(PersistenceStatus.SAVED, rec.summary.value.persistence)
        val live = rec.snapshot()!!

        val reopened = store()   // a new process: same files, same catalogue
        runBlocking { reopened.refresh() }
        val entry = reopened.recordings.value.single()
        assertEquals(StoredRecordingState.FINALIZED, entry.state)
        assertEquals(live.integrity, entry.integrity)
        assertEquals(setOf(SensorSourceKind.BLE_DEVICE, SensorSourceKind.SIMULATED), entry.sources)
        assertEquals(reopened.journalFile(live.recordingId).length(), entry.journalBytes)
        assertNotNull(entry.journalSha256)

        val loaded = runBlocking { reopened.load(live.recordingId) }
        assertSameRecording(live, loaded)
        assertEquals(listOf(IntegrityIssue.STREAM_GAPS, IntegrityIssue.LINK_LOST, IntegrityIssue.MALFORMED_VALUES), loaded.integrity.issues)
        assertEquals(1L, loaded.integrity.duplicatePackets)
        assertEquals(1, loaded.segments[0].statusReports.size)
        assertEquals("GATT status 8", loaded.segments[0].endDetail)
        assertEquals(2, loaded.segments[1].ecgRuns.size)
        assertEquals(listOf(ProtocolPhase.BASELINE, ProtocolPhase.STRESS_TASK, ProtocolPhase.RECOVERY),
            loaded.phaseMarkers.map { it.phase })
        assertEquals(listOf(0, 0, 1), loaded.phaseMarkers.map { it.segmentIndex })
    }

    @Test
    fun `a recording interrupted by the app being killed is recovered and marked interrupted`() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store())
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(50) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        val live = rec.snapshot()!!
        sinks.last().close()   // the process dies: the file is closed, nothing more is written

        val reopened = store()
        runBlocking { reopened.refresh() }
        val entry = reopened.recordings.value.single()
        assertEquals(StoredRecordingState.RECOVERED, entry.state)
        assertEquals(RecordingStatus.RECORDING, entry.recordingStatus)
        assertNull(entry.endedAtWallMillis)
        assertTrue(entry.integrity.interrupted)
        assertFalse(entry.integrity.appLossless)
        assertFalse(entry.integrity.streamComplete)
        assertEquals(listOf(IntegrityIssue.INTERRUPTED), entry.integrity.issues)
        assertEquals(500L, entry.integrity.ecgSamples)   // every record was written as it arrived

        val loaded = runBlocking { reopened.load(live.recordingId) }
        assertEquals(SegmentEndReason.INTERRUPTED, loaded.segments.single().endReason)
        assertArrayEquals(live.segments.single().ecgRuns.single().ecgCounts, loaded.segments.single().ecgRuns.single().ecgCounts)
        assertTrue(loaded.integrity.interrupted)
    }

    @Test
    fun `a torn last record is dropped and the recording marked damaged as well as interrupted`() {
        val s = store()
        val rec = SensorRecorder(RecorderCapacity(), clock, s)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(50) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        sinks.last().close()
        val file = s.journalFile(rec.snapshot()!!.recordingId)
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 7) }   // the last write was cut short

        val reopened = store()
        reopened.recover()
        val entry = reopened.recordings.value.single()
        assertEquals(StoredRecordingState.RECOVERED, entry.state)
        assertEquals(490L, entry.integrity.ecgSamples)
        assertTrue(entry.integrity.interrupted && entry.integrity.journalDamaged)
        assertTrue(entry.detail!!, entry.detail!!.contains("incomplete record"))
        assertEquals(490, reopened.loadRecording(entry.recordingId).segments.single().ecgRuns.single().size)
    }

    @Test
    fun `a capacity overflow is saved with every discarded sample counted`() {
        val rec = SensorRecorder(RecorderCapacity(maxEcgSamples = 1_005), clock, store())
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(153) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }   // 1,530 offered
        rec.stop()
        rec.onEcg(ecg(2_000), 0, 0)   // after stop: not counted anywhere
        val live = rec.snapshot()!!
        assertEquals(525L, live.integrity.samplesDiscardedAtCapacity)

        val reopened = store()
        reopened.recover()
        val entry = reopened.recordings.value.single()
        assertEquals(StoredRecordingState.FINALIZED, entry.state)
        assertEquals(RecordingStatus.STOPPED_CAPACITY, entry.recordingStatus)
        val loaded = reopened.loadRecording(entry.recordingId)
        assertSameRecording(live, loaded)
        assertEquals(525L, loaded.integrity.samplesDiscardedAtCapacity)
        assertEquals(listOf(IntegrityIssue.CAPACITY_DISCARD), loaded.integrity.issues)
        assertFalse(loaded.integrity.appLossless)
    }

    @Test
    fun `a write failure keeps the saved prefix and the recording is never called lossless`() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store(openSink = { FailingSink(FileJournalSink(it), failAfterBytes = 4_000) }))
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(100) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        val summary = rec.summary.value
        assertEquals(PersistenceStatus.FAILED, summary.persistence)
        assertTrue(summary.persistenceError!!, summary.persistenceError!!.startsWith("saving stopped"))
        assertEquals(1_000L, summary.integrity.ecgSamples)   // recording carried on in memory
        assertTrue(summary.integrity.storageWriteFailed)
        assertFalse(summary.integrity.appLossless)
        rec.stop()
        assertEquals(PersistenceStatus.FAILED, rec.summary.value.persistence)

        val reopened = store()
        reopened.recover()
        val entry = reopened.recordings.value.single()
        assertEquals(StoredRecordingState.WRITE_FAILED, entry.state)
        assertNotNull(entry.journalSha256)   // sealed on recovery
        val loaded = reopened.loadRecording(entry.recordingId)
        assertTrue(loaded.integrity.storageWriteFailed)
        assertFalse(loaded.integrity.interrupted)
        assertFalse(loaded.integrity.appLossless)
        assertTrue(loaded.integrity.ecgSamples in 1L until 1_000L)
        assertEquals(SegmentEndReason.INTERRUPTED, loaded.segments.single().endReason)
    }

    @Test
    fun `without enough space the recording is not saved and says so`() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store(freeBytes = { 10L shl 20 }))
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onEcg(ecg(1), 0, 0)
        val s = rec.summary.value
        assertEquals(PersistenceStatus.FAILED, s.persistence)
        assertTrue(s.persistenceError!!, s.persistenceError!!.contains("free"))
        assertTrue(s.integrity.storageWriteFailed)
        assertFalse(s.integrity.appLossless)
        assertEquals(10L, s.integrity.ecgSamples)
        assertTrue(catalog.list().isEmpty())

        val full = SensorRecorder(RecorderCapacity(), clock, store(limits = StorageLimits(maxArchiveBytes = 1_000)))
        full.start()
        assertTrue(full.summary.value.persistenceError!!.contains("delete some first"))
    }

    @Test
    fun `a journal closed normally but not yet catalogued is recovered as finalized`() {
        val s = store()
        val rec = SensorRecorder(RecorderCapacity(), clock, s)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onEcg(ecg(1), 0, 0)
        rec.stop()
        val id = rec.snapshot()!!.recordingId
        catalog.update(catalog.get(id)!!.copy(state = StoredRecordingState.OPEN, journalSha256 = null, journalBytes = null))   // crash before the catalogue update

        val reopened = store()
        reopened.recover()
        val entry = catalog.get(id)!!
        assertEquals(StoredRecordingState.FINALIZED, entry.state)
        assertFalse(entry.integrity.interrupted)
        assertTrue(entry.integrity.streamComplete)
    }

    @Test
    fun `a journal changed after saving is detected on load and the recording marked damaged`() {
        val s = store()
        val rec = SensorRecorder(RecorderCapacity(), clock, s)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        repeat(30) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        rec.stop()
        val id = rec.snapshot()!!.recordingId
        val file = s.journalFile(id)
        RandomAccessFile(file, "rw").use { f ->
            f.seek(file.length() / 2)
            val b = f.read()
            f.seek(file.length() / 2)
            f.write(b xor 0x40)
        }
        val loaded = s.loadRecording(id)
        assertTrue(loaded.integrity.journalDamaged)
        assertFalse(loaded.integrity.appLossless)
        assertTrue(loaded.integrity.ecgSamples < 300)   // replay stopped at the damaged record
        assertEquals(StoredRecordingState.DAMAGED, catalog.get(id)!!.state)
        assertTrue(catalog.get(id)!!.detail!!.contains("checksum"))
    }

    @Test
    fun `journals without a catalogue entry are adopted, never ignored`() {
        val s = store()
        val rec = SensorRecorder(RecorderCapacity(), clock, s)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onEcg(ecg(1), 0, 0)
        rec.stop()
        val finished = rec.snapshot()!!.recordingId
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onEcg(ecg(1), 0, 0)
        val unfinished = rec.snapshot()!!.recordingId
        sinks.last().close()
        catalog.delete(finished)
        catalog.delete(unfinished)

        store().recover()
        assertEquals(StoredRecordingState.FINALIZED, catalog.get(finished)!!.state)
        assertEquals(StoredRecordingState.RECOVERED, catalog.get(unfinished)!!.state)
        assertTrue(catalog.get(unfinished)!!.detail!!.contains("without a catalogue entry"))
    }

    @Test
    fun `delete removes journal and entry, and the recording being written cannot be deleted`() {
        val s = store()
        val rec = SensorRecorder(RecorderCapacity(), clock, s)
        rec.start()
        val id = rec.snapshot()!!.recordingId
        try {
            s.deleteRecording(id)
            fail("deleted the active recording")
        } catch (_: RecordingArchiveException) {
        }
        rec.stop()
        s.deleteRecording(id)
        assertNull(catalog.get(id))
        assertFalse(s.journalFile(id).exists())
        assertTrue(s.recordings.value.isEmpty())
    }

    @Test
    fun `segment and status report limits stop the recording like any other bound`() {
        val rec = SensorRecorder(RecorderCapacity(maxSegments = 2, maxStatusReports = 3), clock, store())
        rec.start()
        repeat(3) { k ->
            rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
            rec.onEcg(ecg(1L + 10 * k), 0, 0)
            rec.onLinkEnded(SegmentEndReason.USER_DISCONNECTED, null)
        }
        assertEquals(RecordingStatus.STOPPED_CAPACITY, rec.summary.value.status)
        assertEquals(10L, rec.summary.value.integrity.samplesDiscardedAtCapacity)
        assertEquals(2, rec.snapshot()!!.segments.size)

        val rec2 = SensorRecorder(RecorderCapacity(maxStatusReports = 3), clock, store())
        rec2.start()
        rec2.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec2.onEcg(ecg(1), 0, 0)
        repeat(4) { rec2.onDeviceStatus(status(it.toLong())) }
        assertEquals(RecordingStatus.STOPPED_CAPACITY, rec2.summary.value.status)
        assertEquals("status report limit reached", rec2.snapshot()!!.segments.single().endDetail)
        assertEquals(3, rec2.snapshot()!!.segments.single().statusReports.size)
    }

    @Test
    fun `a full 30 minute recording round-trips through the journal and the export`() {
        val s = store()
        val capacity = RecorderCapacity()
        val rec = SensorRecorder(capacity, clock, s)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(capacity.maxEcgSamples / 10) { k ->
            rec.onEcg(ecg(1L + 10 * k), 0, 0)
            rec.onGsr(gsr(10L * k), 0, 0)
            if (k % 125 == 0) rec.onDeviceStatus(status(10L * k))
        }
        rec.stop()
        val live = rec.snapshot()!!
        assertEquals(225_000L, live.integrity.ecgSamples)
        assertEquals(RecordingStatus.STOPPED, live.status)
        val journal = s.journalFile(live.recordingId)
        assertTrue("journal ${journal.length()} bytes", journal.length() < JournalFormat.maxJournalBytes(capacity))
        assertTrue("journal ${journal.length()} bytes", journal.length() < 10L shl 20)   // about 8.5 MB: 30 min of ECG and GSR

        val reopened = store()
        assertSameRecording(live, reopened.loadRecording(live.recordingId))

        val result = runBlocking { reopened.exportEcgSessions(live.recordingId) }
        assertTrue(result.verified)
        assertEquals(1, result.sessionsExported)
        assertEquals(0, result.sessionsEligibleForInference)
        val exported = EcgExportReader.read(File(result.filePath)).sessions.single()
        val run = live.segments.single().ecgRuns.single()
        assertArrayEquals(run.ecgCounts, exported.ecgCounts)
        assertArrayEquals(run.deviceTimeUs, exported.deviceTimeUs)
        assertEquals(1L, exported.firstSampleIndex)
        assertEquals(125.0, exported.nominalSamplingRateHz, 0.0)
    }

    @Test
    fun `an interrupted recording exports with its interrupted integrity`() {
        val rec = SensorRecorder(RecorderCapacity(), clock, store())
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(20) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        sinks.last().close()

        val reopened = store()
        runBlocking { reopened.refresh() }
        val id = reopened.recordings.value.single().recordingId
        val result = runBlocking { reopened.exportEcgSessions(id) }
        val file = EcgExportReader.read(File(result.filePath))
        assertEquals("RECOVERED", file.storageState)
        assertEquals("RECORDING", file.recordingStatus)
        assertTrue(file.integrity.interrupted)
        assertFalse(file.integrity.appLossless)
        assertEquals(200, file.sessions.single().ecgCounts.size)
    }

    @Test
    fun `exporting a recording that was never closed recovers it first, and failures arrive as archive errors`() {
        val s = store()
        val rec = SensorRecorder(RecorderCapacity(), clock, s)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(5) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        val id = rec.snapshot()!!.recordingId
        sinks.last().close()

        val reopened = store()   // no refresh yet: the entry is still OPEN
        val result = runBlocking { reopened.exportEcgSessions(id) }
        assertEquals(StoredRecordingState.RECOVERED, catalog.get(id)!!.state)
        assertEquals("RECOVERED", EcgExportReader.read(File(result.filePath)).storageState)

        try {
            runBlocking { reopened.load("../escape") }
            fail("loaded a recording that does not exist")
        } catch (_: RecordingArchiveException) {
        }
    }

    private fun status(ecgFrames: Long) = SensorDeviceStatus(
        true, true, false, true, true, false, true, true, true, false,
        ecgFrames, 0, 0, 0, 0, 0, 185, 0, 1_000_000L + ecgFrames
    )

    /** Writes through to [inner] until [failAfterBytes], then writes what fits and fails, like a full disk. */
    private class FailingSink(private val inner: JournalSink, private val failAfterBytes: Long) : JournalSink {
        private var written = 0L

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val room = (failAfterBytes - written).coerceIn(0L, length.toLong()).toInt()
            inner.write(bytes, offset, room)
            written += room
            if (room < length) throw IOException("No space left on device")
        }

        override fun sync() = inner.sync()

        override fun close() = inner.close()
    }
}
