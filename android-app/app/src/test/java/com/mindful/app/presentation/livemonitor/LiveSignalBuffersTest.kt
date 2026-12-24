package com.mindful.app.presentation.livemonitor

import com.mindful.app.data.recording.RecordingFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Live screen's display buffers. Values are arbitrary test data, not physiology. */
class LiveSignalBuffersTest {

    @Test
    fun `contiguous batches are shown in order and the oldest samples roll off`() {
        val b = EcgRollingBuffer(25)
        for (k in 0 until 4) b.append(RecordingFixtures.ecg(1L + 10 * k), receivedAtMillis = k * 80L)
        val t = b.snapshot()
        assertEquals(25, t.samples.size)
        assertEquals((16..40).map { it * 3 }, t.samples)
        assertEquals(0, t.lostInView)
        assertEquals(0, t.invalidInView)
        assertEquals(240L, b.lastReceiptMillis)
    }

    @Test
    fun `lost samples become breaks of the same length, never filled in`() {
        val b = EcgRollingBuffer(100)
        b.append(RecordingFixtures.ecg(1), 0)
        b.append(RecordingFixtures.ecg(31), 80)       // samples 11-30 never arrived
        val t = b.snapshot()
        assertEquals(40, t.samples.size)
        assertEquals(20, t.lostInView)
        assertEquals(List(20) { null }, t.samples.subList(10, 30))
        assertEquals(31 * 3, t.samples[30])
    }

    @Test
    fun `a gap longer than the view is capped at the view`() {
        val b = EcgRollingBuffer(50)
        b.append(RecordingFixtures.ecg(1), 0)
        b.append(RecordingFixtures.ecg(100_001), 80)
        val t = b.snapshot()
        assertEquals(50, t.samples.size)
        assertEquals(40, t.lostInView)
        assertEquals(100_010 * 3, t.samples.last())
    }

    @Test
    fun `invalid samples are breaks and counted separately`() {
        val b = EcgRollingBuffer(100)
        b.append(RecordingFixtures.ecg(1, invalidMask = 0b101), 0)
        val t = b.snapshot()
        assertNull(t.samples[0])
        assertEquals(6, t.samples[1])
        assertNull(t.samples[2])
        assertEquals(2, t.invalidInView)
        assertEquals(0, t.lostInView)
    }

    @Test
    fun `a new stream segment clears the view, so old and new data are never joined`() {
        val b = EcgRollingBuffer(100)
        b.append(RecordingFixtures.ecg(1, segment = 1), 0)
        b.append(RecordingFixtures.ecg(1, segment = 2), 500)
        val t = b.snapshot()
        assertEquals(10, t.samples.size)
        assertEquals(0, t.lostInView)
    }

    @Test
    fun `overlapping samples are not drawn twice`() {
        val b = EcgRollingBuffer(100)
        b.append(RecordingFixtures.ecg(1), 0)
        b.append(RecordingFixtures.ecg(6), 80)        // 6-10 were shown already
        assertEquals((1..15).map { it * 3 }, b.snapshot().samples)
    }

    @Test
    fun `the measured rate comes from device timestamps once a second is covered`() {
        val b = EcgRollingBuffer(625)
        for (k in 0 until 10) b.append(RecordingFixtures.ecg(1L + 10 * k), k * 80L)
        assertNull("under 1 s of device time", b.snapshot().measuredRateHz)
        for (k in 10 until 60) b.append(RecordingFixtures.ecg(1L + 10 * k), k * 80L)
        val hz = b.snapshot().measuredRateHz
        assertNotNull(hz)
        assertEquals(1e6 / RecordingFixtures.ECG_PERIOD_US, hz!!, 1e-6)   // 124.67 Hz, not the nominal 125
    }

    @Test
    fun `clearing forgets everything, including the last receipt time`() {
        val b = EcgRollingBuffer(100)
        b.append(RecordingFixtures.ecg(1), 0)
        b.clear()
        assertTrue(b.snapshot().samples.isEmpty())
        assertNull(b.lastReceiptMillis)
    }

    @Test
    fun `gsr is shown in millivolts at the ADC input only when the device gave its range`() {
        val g = GsrTrendBuffer(10)
        g.append(RecordingFixtures.gsr(0), null, 0)
        assertEquals(904.5, g.trend().single()!!, 1e-9)            // raw counts, mean of 900..909
        g.append(RecordingFixtures.gsr(10), RecordingFixtures.info(), 100)
        assertEquals("a unit change starts a new trend", 1, g.trend().size)
        assertEquals(904.5 * 4096 / 32768.0, g.trend().single()!!, 1e-9)
        assertEquals(909, g.latestRawCounts)
    }

    @Test
    fun `a gsr gap is a break and a new segment clears the trend`() {
        val g = GsrTrendBuffer(10)
        val info = RecordingFixtures.info()
        g.append(RecordingFixtures.gsr(0), info, 0)
        g.append(RecordingFixtures.gsr(30), info, 300)
        assertEquals(3, g.trend().size)
        assertNull(g.trend()[1])
        g.append(RecordingFixtures.gsr(0, segment = 2), info, 900)
        assertEquals(1, g.trend().size)
    }

    @Test
    fun `freshness is no data, live, or stale with its age`() {
        assertEquals(SignalFreshness.NoData, SignalFreshness.of(null, 10_000, 1_500))
        assertEquals(SignalFreshness.Live, SignalFreshness.of(9_000, 10_000, 1_500))
        assertEquals(SignalFreshness.Stale(2_000), SignalFreshness.of(8_000, 10_000, 1_500))
    }
}
