package com.mindful.app.data.recording

import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.ECG_PERIOD_US
import com.mindful.app.data.recording.RecordingFixtures.SIM
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.info
import com.mindful.app.data.recording.RecordingFixtures.recording
import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorSourceKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EcgSessionAssemblerTest {

    private fun SensorRecorder.sessions(): List<AssembledEcgSession> = EcgSessionAssembler.assemble(snapshot()!!)

    private fun SensorRecorder.feed(fromIndex: Long, packets: Int) {
        repeat(packets) { k -> onEcg(ecg(fromIndex + 10L * k), 0, 0) }
    }

    @Test
    fun `contiguous run becomes one session with device times and no fabricated samples`() {
        val rec = recording()
        rec.feed(1, 100)   // 1,000 samples
        val s = rec.sessions().single()
        assertEquals(1_000, s.size)
        assertEquals(1L, s.firstSampleIndex)
        assertArrayEquals(IntArray(1_000) { (it + 1) * 3 }, s.ecgCounts)
        assertEquals(1.0, s.sampleTimesSeconds[0], 1e-12)                          // device clock
        assertEquals(1.0 + 999 * ECG_PERIOD_US / 1e6, s.sampleTimesSeconds[999], 1e-9)
        assertEquals(1e6 / ECG_PERIOD_US, s.measuredSamplingRateHz!!, 1e-6)          // ~124.67 Hz
        assertEquals(125.0, s.nominalSamplingRateHz!!, 0.0)
    }

    @Test
    fun `phone arrival time never becomes sample time`() {
        val rec = recording()
        rec.onEcg(ecg(1, arrivalWallMillis = 1_700_000_999_000), 0, 0)
        rec.onEcg(ecg(11, arrivalWallMillis = 5), 0, 0)   // absurd arrival times
        val s = rec.sessions().single()
        assertTrue((1 until s.size).all { s.sampleTimesSeconds[it] - s.sampleTimesSeconds[it - 1] in 0.0079..0.0081 })
    }

    @Test
    fun `an index gap splits the session and nothing is filled in`() {
        val rec = recording()
        rec.feed(1, 10)
        rec.onEcg(ecg(131), lostPackets = 3, lostSamples = 30)
        rec.feed(141, 5)
        val parts = rec.sessions()
        assertEquals(2, parts.size)
        assertEquals(listOf(100, 60), parts.map { it.size })
        assertEquals(160, parts.sumOf { it.size })   // exactly what arrived
        assertTrue(parts[0].endReason.startsWith("index gap: 30 samples lost"))
        assertEquals(131L, parts[1].firstSampleIndex)
    }

    @Test
    fun `invalid samples are excluded by splitting, never repaired`() {
        val rec = recording()
        rec.onEcg(ecg(1, invalidMask = 0b0000100000), 0, 0)   // sample index 6 invalid
        rec.feed(11, 2)
        val parts = rec.sessions()
        assertEquals(listOf(5, 24), parts.map { it.size })
        assertTrue(parts.none { 6L in it.firstSampleIndex until it.firstSampleIndex + it.size })
        assertTrue(parts[0].endReason.startsWith("invalid sample at index 6"))
    }

    @Test
    fun `inconsistent device timestamps split the session`() {
        val rec = recording()
        rec.onEcg(ecg(1, firstTimeUs = 1_000_000), 0, 0)
        rec.onEcg(ecg(11, firstTimeUs = 1_000_000), 0, 0)   // time went backwards
        rec.onEcg(ecg(21, firstTimeUs = 9_000_000), 0, 0)   // contiguous index but a 7.9 s jump
        val parts = rec.sessions()
        assertEquals(3, parts.size)
        assertTrue(parts[0].endReason.startsWith("non-increasing device time"))
        assertTrue(parts[1].endReason.contains("exceeds 2.0x the nominal period"))
    }

    @Test
    fun `internal test signal is split off and refused`() {
        val rec = recording()
        rec.feed(1, 3)
        rec.onEcg(ecg(31, flags = setOf(DataQualityFlag.TEST_SIGNAL)), 0, 0)
        val parts = rec.sessions()
        assertEquals(2, parts.size)
        assertTrue(parts[1].eligibility.reasons.any { it.contains("internal test signal") })
        assertFalse(parts[0].eligibility.reasons.any { it.contains("internal test signal") })
    }

    @Test
    fun `device data at 125 Hz is refused for both the device path and the rate`() {
        val rec = recording()
        rec.feed(1, 1_000)   // 80 s
        val e = rec.sessions().single().eligibility
        assertFalse(e.eligibleForInference)
        assertTrue(e.reasons.any { it.startsWith("AIMH device ECG path is not validated") })
        assertTrue(e.reasons.any { it.startsWith("sampling rate 125 Hz is not supported") })
        assertFalse(e.shorterThanOneWindow)
    }

    @Test
    fun `even a 256 Hz device stream stays refused - the restriction is not relaxed`() {
        val rec = recording(info = info(rateHz = 256.0))
        repeat(10) { k -> rec.onEcg(ecg(1L + 10 * k, periodUs = 3_906), 0, 0) }
        val e = rec.sessions().single().eligibility
        assertFalse(e.eligibleForInference)
        assertTrue(e.reasons.any { it.startsWith("AIMH device ECG path is not validated") })
        assertFalse(e.reasons.any { it.startsWith("sampling rate") })
    }

    @Test
    fun `simulated data is never eligible`() {
        val rec = recording(device = SIM)
        repeat(10) { k -> rec.onEcg(ecg(1L + 10 * k, source = SensorSourceKind.SIMULATED), 0, 0) }
        val s = rec.sessions().single()
        assertEquals(SensorSourceKind.SIMULATED, s.source)
        assertTrue(s.eligibility.reasons.any { it == "simulated data is never processed for inference" })
        assertFalse(s.eligibility.eligibleForInference)
    }

    @Test
    fun `unknown sampling rate and short sessions are reported`() {
        val rec = recording(info = null)
        rec.feed(1, 2)
        val e = rec.sessions().single().eligibility
        assertTrue(e.reasons.any { it.startsWith("sampling rate unknown") })
        assertTrue(e.shorterThanOneWindow)
    }

    @Test
    fun `separate link segments and stream runs are never merged`() {
        val rec = recording()
        rec.feed(1, 5)
        rec.onLinkEnded(SegmentEndReason.LINK_LOST, "x")
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        rec.feed(51, 5)   // indices continue exactly
        rec.onEcg(ecg(1, segment = 9, firstTimeUs = 50_000_000), 0, 0)   // stream restart
        val parts = rec.sessions()
        assertEquals(listOf(50, 50, 10), parts.map { it.size })
        assertEquals(3, parts.map { it.sessionId }.toSet().size)
    }
}
