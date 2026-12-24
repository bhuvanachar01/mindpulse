package com.mindful.app.data.recording.store

import com.mindful.app.data.recording.EcgChunk
import com.mindful.app.data.recording.GsrChunk
import com.mindful.app.data.recording.IntegrityDelta
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingAssertions.assertSameRecording
import com.mindful.app.data.recording.RecordingEvents
import com.mindful.app.data.recording.RecordingFixtures.info
import com.mindful.app.data.recording.RecordingModel
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32

class RecordingJournalTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val capacity = RecorderCapacity()

    /** Applies each event to an in-memory model and to a journal, like the recorder does. */
    private class Tee(val a: RecordingEvents, val b: RecordingEvents) : RecordingEvents {
        override fun segmentOpened(source: SensorSourceKind, deviceId: String, deviceName: String, info: SensorDeviceInfo?, startedAtWallMillis: Long) {
            a.segmentOpened(source, deviceId, deviceName, info, startedAtWallMillis)
            b.segmentOpened(source, deviceId, deviceName, info, startedAtWallMillis)
        }
        override fun segmentInfo(info: SensorDeviceInfo) { a.segmentInfo(info); b.segmentInfo(info) }
        override fun statusReport(status: SensorDeviceStatus) { a.statusReport(status); b.statusReport(status) }
        override fun ecg(chunk: EcgChunk) { a.ecg(chunk); b.ecg(chunk) }
        override fun gsr(chunk: GsrChunk) { a.gsr(chunk); b.gsr(chunk) }
        override fun segmentClosed(reason: SegmentEndReason, detail: String?, endedAtWallMillis: Long?) {
            a.segmentClosed(reason, detail, endedAtWallMillis)
            b.segmentClosed(reason, detail, endedAtWallMillis)
        }
        override fun counted(delta: IntegrityDelta) { a.counted(delta); b.counted(delta) }
        override fun statusChanged(status: RecordingStatus) { a.statusChanged(status); b.statusChanged(status) }
        override fun phaseMarked(marker: PhaseMarker) { a.phaseMarked(marker); b.phaseMarked(marker) }
    }

    private fun ecgChunk(first: Long, n: Int = 10, segment: Int = 1, lost: Long = 0, ch1: Boolean = true, invalidAt: Int = -1, flags: Set<DataQualityFlag> = setOf(DataQualityFlag.RESPIRATION_UNVERIFIED)) =
        EcgChunk(segment, if (lost > 0) 1 else 0, lost, first, IntArray(n) { (first + it).toInt() * -7 },
            if (ch1) IntArray(n) { it - 3 } else null, LongArray(n) { 5_000_000L + (first + it) * 8_021 },
            BooleanArray(n) { it != invalidAt }, flags)

    private fun gsrChunk(first: Long) = GsrChunk(1, 0, 0, first, IntArray(10) { 900 + it }, LongArray(10) { 7_000_000L + (first + it) * 7_812 },
        setOf(DataQualityFlag.GSR_UNVALIDATED))

    private fun status(frames: Long) = SensorDeviceStatus(true, false, true, false, true, false, true, false, true, true,
        frames, 1, 2, 3, 4, 5, 185, 6, 123_456_789L)

    /** A journal with every record type; returns the file and the model fed the same events. */
    private fun writeSample(file: File, end: Boolean = true): RecordingModel {
        val model = RecordingModel("rec-1", 1_700_000_000_000L)
        val writer = JournalWriter(FileJournalSink(file), "rec-1", 1_700_000_000_000L, capacity)
        val e = Tee(model, writer)
        e.segmentOpened(SensorSourceKind.BLE_DEVICE, "AA:BB:CC:DD:EE:FF", "AIMH-0C6C ✓", null, 1_700_000_000_010L)
        e.segmentInfo(info())
        e.ecg(ecgChunk(1))
        e.ecg(ecgChunk(11, invalidAt = 3))
        e.phaseMarked(PhaseMarker(0, ProtocolPhase.BASELINE, "seated rest", 1_700_000_000_020L, 0, 5_000_000L + 20 * 8_021, 20))
        e.counted(IntegrityDelta(malformedValues = 2, duplicatePackets = 1))
        e.ecg(ecgChunk(41, lost = 20, flags = setOf(DataQualityFlag.TEST_SIGNAL, DataQualityFlag.GAP_BEFORE)))
        e.phaseMarked(PhaseMarker(1, null, null, 1_700_000_000_030L, 0, 5_000_000L + 50 * 8_021, 50))
        e.gsr(gsrChunk(0))
        e.statusReport(status(51))
        e.ecg(ecgChunk(1, segment = 2, ch1 = false))
        e.counted(IntegrityDelta(transportOverflowEvents = 4, linkLosses = 1))
        e.segmentClosed(SegmentEndReason.LINK_LOST, "GATT status 8", 1_700_000_000_500L)
        e.segmentOpened(SensorSourceKind.SIMULATED, "simulated", "AIMH simulated device", info(256.0), 1_700_000_000_600L)
        e.ecg(ecgChunk(1, n = 1, flags = setOf(DataQualityFlag.SIMULATED)))
        e.counted(IntegrityDelta(samplesDiscardedAtCapacity = 9))
        e.segmentClosed(SegmentEndReason.CAPACITY_REACHED, null, null)
        e.statusChanged(RecordingStatus.STOPPED_CAPACITY)
        e.counted(IntegrityDelta(samplesDiscardedAtCapacity = 30))   // after capacity: only END writes it
        if (end) {
            model.markEnded(1_700_000_001_000L)
            writer.finish(1_700_000_001_000L)
        } else {
            writer.closeQuietly()
        }
        return model
    }

    @Test
    fun `every record type replays into the same recording`() {
        val file = tmp.newFile("a.aimhrec").also { it.delete() }
        val model = writeSample(file)
        val replay = JournalReader.replay(file)
        assertNull(replay.error)
        assertTrue(replay.ended)
        assertEquals(file.length(), replay.validBytes)
        assertEquals(capacity, replay.capacity)
        assertSameRecording(model.build(), replay.model!!.build())
        assertEquals(39L, replay.model!!.integrity.samplesDiscardedAtCapacity)
        assertEquals(2, replay.model!!.build().segments[0].ecgRuns.size)
        assertEquals(listOf(ProtocolPhase.BASELINE, null), replay.model!!.build().phaseMarkers.map { it.phase })
    }

    @Test
    fun `a version 1 journal is still read, and a phase mark in one is refused`() {
        val file = tmp.newFile("v1.aimhrec").also { it.delete() }
        val w = JournalWriter(FileJournalSink(file), "rec-v1", 1L, capacity)
        w.segmentOpened(SensorSourceKind.BLE_DEVICE, "x", "y", null, 2L)
        w.ecg(ecgChunk(1))
        w.finish(3L)
        val v1 = asVersion1(file.readBytes())
        file.writeBytes(v1)
        val r = JournalReader.replay(file)
        assertNull(r.error)
        assertTrue(r.ended)
        assertEquals(10L, r.model!!.integrity.ecgSamples)

        val withMark = tmp.newFile("v1mark.aimhrec").also { it.delete() }
        val w2 = JournalWriter(FileJournalSink(withMark), "rec-v1m", 1L, capacity)
        w2.segmentOpened(SensorSourceKind.BLE_DEVICE, "x", "y", null, 2L)
        w2.ecg(ecgChunk(1))
        w2.phaseMarked(PhaseMarker(0, ProtocolPhase.RECOVERY, null, 4L, 0, 5_000_000L + 10 * 8_021, 10))
        w2.closeQuietly()
        withMark.writeBytes(asVersion1(withMark.readBytes()))
        val r2 = JournalReader.replay(withMark)
        assertTrue(r2.error!!, r2.error!!.contains("phase mark in a version 1 journal"))
        assertEquals(10L, r2.model!!.integrity.ecgSamples)
    }

    /** The same journal with its BEGIN record saying format version 1 (CRC recomputed). */
    private fun asVersion1(bytes: ByteArray): ByteArray {
        val b = bytes.copyOf()
        val start = JournalFormat.MAGIC.size
        val len = (0 until 4).fold(0) { acc, k -> acc or ((b[start + 1 + k].toInt() and 0xFF) shl (8 * k)) }
        for (k in 0 until 4) b[start + 5 + k] = (1 ushr (8 * k)).toByte()
        val crc = CRC32().apply { update(b, start, 5 + len) }.value.toInt()
        for (k in 0 until 4) b[start + 5 + len + k] = (crc ushr (8 * k)).toByte()
        return b
    }

    @Test
    fun `the checksum returned on finish is the file's SHA-256`() {
        val file = tmp.newFile("b.aimhrec").also { it.delete() }
        val writer = JournalWriter(FileJournalSink(file), "rec-2", 1L, capacity)
        writer.segmentOpened(SensorSourceKind.BLE_DEVICE, "x", "y", null, 2L)
        val sha = writer.finish(3L)
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHex()
        assertEquals(expected, sha)
        assertEquals(expected, JournalReader.replay(file).sha256)
        assertEquals(file.length(), writer.bytesWritten)
    }

    @Test
    fun `truncation at any byte keeps exactly the records that were complete`() {
        val full = tmp.newFile("c.aimhrec").also { it.delete() }
        writeSample(full, end = false)
        val bytes = full.readBytes()
        val boundaries = recordBoundaries(bytes)
        val cut = File(tmp.root, "cut.aimhrec")
        var lastSamples = -1L
        for (length in 0..bytes.size) {
            cut.writeBytes(bytes.copyOf(length))
            val r = JournalReader.replay(cut)
            val expectedValid = boundaries.lastOrNull { it <= length } ?: 0
            if (length < boundaries[2]) {   // not even BEGIN is complete
                assertNull("length $length", r.model)
            } else {
                assertNotNull("length $length", r.model)
                assertEquals("length $length", expectedValid.toLong(), r.validBytes)
                assertEquals("length $length", length - expectedValid.toLong(), r.discardedBytes)
                assertEquals("length $length", length == expectedValid, r.error == null)
                val samples = r.model!!.integrity.ecgSamples
                assertTrue("samples never decrease as the file grows", samples >= lastSamples)
                lastSamples = samples
            }
            assertFalse(r.ended)
        }
        assertEquals(41L, lastSamples)
    }

    @Test
    fun `a corrupted byte stops the replay at the damaged record`() {
        val file = tmp.newFile("d.aimhrec").also { it.delete() }
        writeSample(file)
        val bytes = file.readBytes()
        val boundaries = recordBoundaries(bytes)
        val target = boundaries[5] + 12   // inside the second ECG record (BEGIN, OPENED, INFO, ECG, ECG)
        bytes[target] = (bytes[target].toInt() xor 0x01).toByte()
        file.writeBytes(bytes)
        val r = JournalReader.replay(file)
        assertTrue(r.error!!, r.error!!.startsWith("checksum mismatch"))
        assertEquals(boundaries[5].toLong(), r.validBytes)
        assertFalse(r.ended)
        assertEquals(10L, r.model!!.integrity.ecgSamples)
    }

    @Test
    fun `files that are not journals, unknown records and data after END are refused`() {
        val junk = tmp.newFile("junk.aimhrec")
        junk.writeBytes("hello, not a journal".toByteArray())
        assertNull(JournalReader.replay(junk).model)
        assertEquals("not an AIMH recording journal", JournalReader.replay(junk).error)
        val empty = tmp.newFile("empty.aimhrec")
        assertNull(JournalReader.replay(empty).model)

        val file = tmp.newFile("e.aimhrec").also { it.delete() }
        writeSample(file, end = false)
        val good = file.length()
        file.appendBytes(frame(99, ByteArray(3)))
        val r = JournalReader.replay(file)
        assertEquals(good, r.validBytes)
        assertTrue(r.error!!, r.error!!.contains("unknown record type 99"))

        val ended = tmp.newFile("f.aimhrec").also { it.delete() }
        writeSample(ended)
        val endLength = ended.length()
        ended.appendBytes(frame(JournalFormat.STATUS_CHANGED, byteArrayOf(2)))
        val r2 = JournalReader.replay(ended)
        assertEquals(endLength, r2.validBytes)
        assertTrue(r2.ended)
        assertTrue(r2.error!!.contains("after the end marker"))
    }

    @Test
    fun `a record that does not fit the recording is refused, not applied`() {
        val file = tmp.newFile("g.aimhrec").also { it.delete() }
        val writer = JournalWriter(FileJournalSink(file), "rec-3", 1L, capacity)
        writer.ecg(ecgChunk(1))   // data before any segment: the recorder never does this
        writer.closeQuietly()
        val r = JournalReader.replay(file)
        assertTrue(r.error!!, r.error!!.contains("does not fit the recording"))
        assertEquals(0L, r.model!!.integrity.ecgSamples)
    }

    @Test
    fun `the size bound holds for the worst case of one sample per packet`() {
        val small = RecorderCapacity(maxEcgSamples = 201, maxGsrSamples = 201, maxStatusReports = 21, maxSegments = 3)
        val file = tmp.newFile("h.aimhrec").also { it.delete() }
        val w = JournalWriter(FileJournalSink(file), "r".repeat(JournalFormat.MAX_STRING_BYTES), 1L, small)
        val long = "x".repeat(JournalFormat.MAX_STRING_BYTES)
        val bigInfo = info().copy(firmwareVersion = long, ads1292rRegisters = List(JournalFormat.MAX_REGISTERS) { it })
        repeat(small.maxSegments) {
            w.counted(IntegrityDelta(malformedValues = 1))
            w.segmentOpened(SensorSourceKind.BLE_DEVICE, long, long, bigInfo, 1L)
            w.counted(IntegrityDelta(malformedValues = 1))
            w.segmentInfo(bigInfo)
            repeat(small.maxEcgSamples / small.maxSegments) { k ->
                w.counted(IntegrityDelta(duplicatePackets = 1))
                w.ecg(ecgChunk(k + 1L, n = 1))
                w.counted(IntegrityDelta(duplicatePackets = 1))
                w.gsr(GsrChunk(1, 0, 0, k.toLong(), IntArray(1), LongArray(1), emptySet()))
            }
            repeat(small.maxStatusReports / small.maxSegments) { w.counted(IntegrityDelta(linkLosses = 1)); w.statusReport(status(it.toLong())) }
            w.counted(IntegrityDelta(linkLosses = 1))
            w.segmentClosed(SegmentEndReason.LINK_LOST, long, 2L)
        }
        w.statusChanged(RecordingStatus.STOPPED_CAPACITY)
        w.counted(IntegrityDelta(samplesDiscardedAtCapacity = 1))
        w.finish(3L)
        assertTrue("${file.length()} > ${JournalFormat.maxJournalBytes(small)}", file.length() <= JournalFormat.maxJournalBytes(small))
    }

    /** Byte offsets where records start: after the magic, then after each complete record, plus the end. */
    private fun recordBoundaries(bytes: ByteArray): List<Int> {
        val out = arrayListOf(JournalFormat.MAGIC.size)
        var pos = JournalFormat.MAGIC.size
        while (pos + 5 <= bytes.size) {
            val len = (0 until 4).fold(0) { acc, k -> acc or ((bytes[pos + 1 + k].toInt() and 0xFF) shl (8 * k)) }
            pos += JournalFormat.FRAME_BYTES + len
            if (pos > bytes.size) break
            out += pos
        }
        return listOf(0) + out
    }

    private fun frame(type: Int, payload: ByteArray): ByteArray {
        val head = byteArrayOf(type.toByte(), payload.size.toByte(), 0, 0, 0)
        val crc = CRC32().apply { update(head); update(payload) }.value.toInt()
        return head + payload + ByteArray(4) { (crc ushr (8 * it)).toByte() }
    }
}
