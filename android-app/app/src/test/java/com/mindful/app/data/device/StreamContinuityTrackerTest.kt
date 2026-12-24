package com.mindful.app.data.device

import com.mindful.app.data.device.StreamContinuityTracker.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamContinuityTrackerTest {

    private val tracker = StreamContinuityTracker()

    /** A 10-sample ECG packet at 8 ms per sample, received 5 ms after its last sample. */
    private fun ecg(seq: Long, firstIndex: Long, deviceStartUs: Long = 1_000_000L): Result {
        val firstUs = deviceStartUs + (firstIndex - 1) * 8_000
        val receivedAt = WALL_ZERO + (firstUs + 72_000) / 1000 + 5
        return tracker.accept(seq, firstIndex, 10, firstUs, 72_000, receivedAt)
    }

    @Test
    fun `first packet starts a segment with no losses`() {
        val r = ecg(seq = 0, firstIndex = 1) as Result.Accepted
        assertEquals(true, r.newSegment)
        assertEquals(0L, r.lostPackets)
        assertEquals(0L, r.lostSamples)
        assertEquals(1, tracker.segments)
    }

    @Test
    fun `consecutive packets report no gap`() {
        ecg(0, 1)
        val r = ecg(1, 11) as Result.Accepted
        assertEquals(false, r.newSegment)
        assertEquals(0L, r.lostPackets)
        assertEquals(0L, r.lostSamples)
    }

    @Test
    fun `a missing packet counts one packet and its ten samples`() {
        ecg(0, 1)
        ecg(1, 11)
        val r = ecg(3, 31) as Result.Accepted
        assertEquals(1L, r.lostPackets)
        assertEquals(10L, r.lostSamples)
    }

    @Test
    fun `a firmware-side sample gap without a lost packet is counted as samples only`() {
        ecg(0, 1)
        val r = ecg(1, 14) as Result.Accepted   // 3 DRDY frames missed on the device
        assertEquals(0L, r.lostPackets)
        assertEquals(3L, r.lostSamples)
    }

    @Test
    fun `an exact repeat is a duplicate, including packet zero`() {
        ecg(0, 1)
        assertEquals(Result.Duplicate, ecg(0, 1))
        ecg(1, 11)
        assertEquals(Result.Duplicate, ecg(1, 11))
        assertEquals(1, tracker.segments)
    }

    @Test
    fun `an older packet is a duplicate, not a new segment`() {
        ecg(0, 1)
        ecg(1, 11)
        ecg(2, 21)
        assertEquals(Result.Duplicate, ecg(1, 11))
        assertEquals(1, tracker.segments)
    }

    @Test
    fun `packet_seq zero after data starts a new segment without counting a gap`() {
        ecg(0, 1)
        ecg(1, 11)
        val r = ecg(0, 1, deviceStartUs = 9_000_000L) as Result.Accepted   // stream restarted
        assertEquals(true, r.newSegment)
        assertEquals(0L, r.lostPackets)
        assertEquals(2, tracker.segments)
    }

    @Test
    fun `sample index going backwards while seq advances starts a new segment`() {
        ecg(5, 51)
        val r = ecg(6, 1) as Result.Accepted
        assertEquals(true, r.newSegment)
        assertEquals(0L, r.lostSamples)
    }

    @Test
    fun `reset after a reconnect starts a new segment and does not count the outage as loss`() {
        ecg(0, 1)
        ecg(1, 11)
        tracker.reset()
        val r = ecg(40, 401) as Result.Accepted
        assertEquals(true, r.newSegment)
        assertEquals(0L, r.lostPackets)
        assertEquals(0L, r.lostSamples)
    }

    @Test
    fun `wall-clock time follows device time from the segment anchor`() {
        val first = ecg(0, 1) as Result.Accepted
        val later = ecg(1, 11) as Result.Accepted
        // The two packets start 80 ms apart on the device clock.
        assertEquals(80L, later.firstSampleWallClockMillis - first.firstSampleWallClockMillis)
        // The anchor puts the first sample 72 ms (+5 ms latency) before receipt.
        assertEquals(WALL_ZERO + 1_000 + 5, first.firstSampleWallClockMillis)
    }

    private companion object {
        const val WALL_ZERO = 1_700_000_000_000L
    }
}
