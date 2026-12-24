package com.mindful.app.data.recording

import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.ECG_PERIOD_US
import com.mindful.app.data.recording.RecordingFixtures.SIM
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.gsr
import com.mindful.app.data.recording.RecordingFixtures.recording
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StreamGap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorRecorderTest {

    @Test
    fun `high-volume stream keeps every sample in order with exact counts`() {
        val rec = recording(capacity = RecorderCapacity(maxEcgSamples = 1_000_000, maxGsrSamples = 1_000_000))
        repeat(20_000) { k -> rec.onEcg(ecg(firstIndex = 1L + 10 * k), 0, 0) }   // 200,000 samples
        repeat(5_000) { k -> rec.onGsr(gsr(firstIndex = 10L * k), 0, 0) }
        val r = rec.snapshot()!!
        val run = r.segments.single().ecgRuns.single()
        assertEquals(200_000, run.size)
        assertArrayEquals((1L..200_000L).toList().toLongArray(), run.sampleIndex)
        assertEquals(3 * 200_000, run.ecgCounts.last())
        assertTrue((1 until run.size).all { run.deviceTimeUs[it] > run.deviceTimeUs[it - 1] })
        assertEquals(50_000, r.segments.single().gsrRuns.single().size)
        assertEquals(200_000L, r.integrity.ecgSamples)
        assertTrue(r.integrity.appLossless)
        assertTrue(r.integrity.streamComplete)
    }

    @Test
    fun `nothing is stored while not recording`() {
        val rec = SensorRecorder(RecorderCapacity(), { 0L })
        rec.onEcg(ecg(1), 0, 0)
        assertNull(rec.snapshot())
        assertEquals(RecordingStatus.IDLE, rec.summary.value.status)
    }

    @Test
    fun `sequence gap is recorded as a gap and never filled`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        rec.onEcg(ecg(31), lostPackets = 2, lostSamples = 20)
        val run = rec.snapshot()!!.segments.single().ecgRuns.single()
        assertEquals(20, run.size)   // only what arrived
        assertEquals(10L, run.sampleIndex[9])
        assertEquals(31L, run.sampleIndex[10])   // the jump stays visible
        assertEquals(listOf(StreamGap(afterSampleIndex = 10, lostSamples = 20, lostPackets = 2)), run.gaps)
        val i = rec.summary.value.integrity
        assertEquals(20L, i.lostSamples)
        assertTrue(i.appLossless)   // the app stored all it received
        assertFalse(i.streamComplete)   // but the stream was not continuous
    }

    @Test
    fun `ECG times follow the protocol, GSR times are exact per sample`() {
        val rec = recording()
        rec.onEcg(ecg(1, firstTimeUs = 5_000_000), 0, 0)
        rec.onGsr(gsr(0, firstTimeUs = 7_000_000), 0, 0)
        val seg = rec.snapshot()!!.segments.single()
        val e = seg.ecgRuns.single()
        assertEquals(5_000_000L, e.deviceTimeUs[0])
        assertEquals(5_000_000L + 9 * ECG_PERIOD_US, e.deviceTimeUs[9])
        assertEquals(5_000_000L + 4 * ECG_PERIOD_US, e.deviceTimeUs[4])
        val g = seg.gsrRuns.single()
        assertEquals((0 until 10).map { 7_000_000L + it * 9_410L }, g.deviceTimeUs.toList())
    }

    @Test
    fun `invalid samples are stored and marked, never removed or repaired`() {
        val rec = recording()
        rec.onEcg(ecg(1, invalidMask = 0b0000000110), 0, 0)
        val run = rec.snapshot()!!.segments.single().ecgRuns.single()
        assertEquals(10, run.size)
        assertEquals(listOf(true, false, false, true), run.valid.toList().take(4))
        assertEquals(2L, rec.summary.value.integrity.ecgInvalidSamples)
    }

    @Test
    fun `bounded buffer stops the recording and counts every discarded sample`() {
        val rec = recording(capacity = RecorderCapacity(maxEcgSamples = 1_005, maxGsrSamples = 100))
        repeat(150) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }   // 1,500 offered
        val r = rec.snapshot()!!
        assertEquals(1_005, r.segments.single().ecgRuns.single().size)
        assertEquals(RecordingStatus.STOPPED_CAPACITY, r.status)
        assertEquals(495L, r.integrity.samplesDiscardedAtCapacity)
        assertFalse(r.integrity.appLossless)
        assertEquals(SegmentEndReason.CAPACITY_REACHED, r.segments.single().endReason)
    }

    @Test
    fun `malformed values and transport overflow break the lossless claim, duplicates do not`() {
        val rec = recording()
        rec.onDuplicatePacket()
        assertTrue(rec.summary.value.integrity.appLossless)
        rec.onMalformedValue()
        assertFalse(rec.summary.value.integrity.appLossless)

        val rec2 = recording()
        rec2.onTransportOverflow(3)
        assertEquals(3L, rec2.summary.value.integrity.transportOverflowEvents)
        assertFalse(rec2.summary.value.integrity.appLossless)
    }

    @Test
    fun `link loss closes the segment and a reconnect starts a new one, never merged`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        rec.onLinkEnded(SegmentEndReason.LINK_LOST, "GATT status 8")
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onEcg(ecg(11), 0, 0)   // indices even continue - still a separate segment
        val r = rec.snapshot()!!
        assertEquals(2, r.segments.size)
        assertEquals(SegmentEndReason.LINK_LOST, r.segments[0].endReason)
        assertEquals("GATT status 8", r.segments[0].endDetail)
        assertEquals(10, r.segments[0].ecgRuns.single().size)
        assertEquals(10, r.segments[1].ecgRuns.single().size)
        assertEquals(1, r.integrity.linkLosses)
        assertFalse(r.integrity.streamComplete)
    }

    @Test
    fun `a new protocol stream segment starts a new run inside the link segment`() {
        val rec = recording()
        rec.onEcg(ecg(1, segment = 1), 0, 0)
        rec.onEcg(ecg(1, segment = 2, firstTimeUs = 90_000_000), 0, 0)   // stream restarted
        val runs = rec.snapshot()!!.segments.single().ecgRuns
        assertEquals(listOf(1, 2), runs.map { it.streamSegment })
    }

    @Test
    fun `source change and user disconnect end segments with their reason`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        rec.onLinkEnded(SegmentEndReason.SOURCE_CHANGED, null)
        rec.onLinkStarting(SIM, SensorSourceKind.SIMULATED)
        rec.onEcg(ecg(1, source = SensorSourceKind.SIMULATED), 0, 0)
        rec.onLinkEnded(SegmentEndReason.USER_DISCONNECTED, null)
        val r = rec.snapshot()!!
        assertEquals(listOf(SegmentEndReason.SOURCE_CHANGED, SegmentEndReason.USER_DISCONNECTED), r.segments.map { it.endReason })
        assertEquals(listOf(SensorSourceKind.BLE_DEVICE, SensorSourceKind.SIMULATED), r.segments.map { it.source })
        assertEquals(setOf(SensorSourceKind.BLE_DEVICE, SensorSourceKind.SIMULATED), rec.summary.value.sources)
    }

    @Test
    fun `device info and status reports are kept with the segment`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        rec.onDeviceStatus(status(ecgFrames = 10))
        rec.onDeviceStatus(status(ecgFrames = 135))
        val seg = rec.snapshot()!!.segments.single()
        assertEquals(125.0, seg.deviceInfo!!.ecgNominalRateHz, 0.0)
        assertEquals(listOf(10L, 135L), seg.statusReports.map { it.ecgFrames })
        assertEquals(BLE.id, seg.deviceId)
    }

    @Test
    fun `snapshots are immutable copies`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        val first = rec.snapshot()!!
        rec.onEcg(ecg(11), 0, 0)
        assertEquals(10, first.segments.single().ecgRuns.single().size)
        assertEquals(20, rec.snapshot()!!.segments.single().ecgRuns.single().size)
    }

    @Test
    fun `stop ends the recording and start begins a fresh one`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        rec.stop()
        assertEquals(RecordingStatus.STOPPED, rec.summary.value.status)
        rec.onEcg(ecg(11), 0, 0)   // after stop: not recorded
        assertEquals(10L, rec.summary.value.integrity.ecgSamples)
        rec.start()
        assertEquals(0L, rec.summary.value.integrity.ecgSamples)
        assertEquals(RecordingStatus.RECORDING, rec.summary.value.status)
    }

    private fun status(ecgFrames: Long) = SensorDeviceStatus(
        true, true, false, true, true, false, true, true, true, false,
        ecgFrames, 0, 0, 0, 0, 0, 185, 0, 0
    )
}
