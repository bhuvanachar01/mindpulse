package com.mindful.app.data.recording

import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.ECG_PERIOD_US
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.recording
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseMarkerTest {

    private fun time(index: Long) = 1_000_000L + (index - 1) * ECG_PERIOD_US

    @Test
    fun `a phase can be marked only once ECG is arriving, and is anchored to the newest sample`() {
        val rec = recording()
        assertFalse(rec.summary.value.phaseMarkingAvailable)
        assertFalse(rec.markPhase(ProtocolPhase.BASELINE, null))   // no ECG yet: nothing to anchor to
        rec.onEcg(ecg(1), 0, 0)
        rec.onEcg(ecg(11), 0, 0)
        assertTrue(rec.summary.value.phaseMarkingAvailable)
        assertTrue(rec.markPhase(ProtocolPhase.BASELINE, "  seated rest  "))
        val m = rec.snapshot()!!.phaseMarkers.single()
        assertEquals(PhaseMarker(0, ProtocolPhase.BASELINE, "seated rest", m.wallMillis, 0, time(20), 20), m)
        assertEquals(m, rec.summary.value.currentPhase)
        assertEquals(1, rec.summary.value.phaseMarkers)
    }

    @Test
    fun `ending a phase needs a running phase and carries no label`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        assertFalse(rec.markPhase(null, null))                      // nothing to end
        assertTrue(rec.markPhase(ProtocolPhase.STRESS_TASK, "Stroop"))
        assertFalse(rec.markPhase(null, "label"))                   // an end mark has no label
        assertTrue(rec.markPhase(null, null))
        assertNull(rec.summary.value.currentPhase)
        assertFalse(rec.markPhase(ProtocolPhase.RECOVERY, "x".repeat(ProtocolPhases.MAX_TASK_LABEL_CHARS + 1)))
        assertEquals(2, rec.snapshot()!!.phaseMarkers.size)
    }

    @Test
    fun `a link loss ends the phase and marks never cross segments`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        assertTrue(rec.markPhase(ProtocolPhase.STRESS_TASK, null))
        rec.onEcg(ecg(11), 0, 0)
        rec.onLinkEnded(SegmentEndReason.LINK_LOST, "radio")
        assertNull(rec.summary.value.currentPhase)
        assertFalse(rec.summary.value.phaseMarkingAvailable)
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onEcg(ecg(21), 0, 0)
        assertNull(rec.summary.value.currentPhase)                  // the operator marks again after a reconnect
        assertTrue(rec.markPhase(ProtocolPhase.STRESS_TASK, null))
        val intervals = ProtocolPhases.intervals(rec.snapshot()!!.phaseMarkers)
        assertEquals(listOf(0, 1), intervals.map { it.segmentIndex })
        assertTrue(intervals.all { it.untilDeviceTimeUs == null })  // each runs to its own segment's end
    }

    @Test
    fun `nothing is marked when not recording`() {
        val rec = recording()
        rec.onEcg(ecg(1), 0, 0)
        rec.stop()
        assertFalse(rec.markPhase(ProtocolPhase.RECOVERY, null))
        assertFalse(rec.summary.value.phaseMarkingAvailable)
    }

    @Test
    fun `intervals run from each start to the next mark in the same segment`() {
        fun mk(i: Int, p: ProtocolPhase?, seg: Int, t: Long) = PhaseMarker(i, p, null, 0, seg, t, t)
        val marks = listOf(
            mk(0, ProtocolPhase.BASELINE, 0, 100), mk(1, ProtocolPhase.STRESS_TASK, 0, 200),
            mk(2, ProtocolPhase.RECOVERY, 0, 200),   // same sample: the stress interval is empty and left out
            mk(3, null, 0, 300), mk(4, ProtocolPhase.BASELINE, 1, 50)
        )
        val iv = ProtocolPhases.intervals(marks)
        assertEquals(
            listOf(
                PhaseInterval(0, ProtocolPhase.BASELINE, null, 100, 200),
                PhaseInterval(0, ProtocolPhase.RECOVERY, null, 200, 300),
                PhaseInterval(1, ProtocolPhase.BASELINE, null, 50, null)
            ), iv
        )
        // a session overlaps an interval when it has a sample in (after, until]
        assertEquals(listOf(iv[0]), ProtocolPhases.overlapping(iv, 0, 150, 200))
        assertEquals(listOf(iv[1]), ProtocolPhases.overlapping(iv, 0, 201, 250))
        assertEquals(emptyList<PhaseInterval>(), ProtocolPhases.overlapping(iv, 0, 10, 100))   // all samples at or before the first anchor
        assertEquals(listOf(iv[2]), ProtocolPhases.overlapping(iv, 1, 60, 10_000))
    }
}
