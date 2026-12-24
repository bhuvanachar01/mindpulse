package com.mindful.app.data.recording

import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase

/**
 * A marked protocol phase in device time, within one segment: it covers the
 * samples with afterDeviceTimeUs < t <= untilDeviceTimeUs, where
 * [untilDeviceTimeUs] null means "to the end of the segment".
 */
data class PhaseInterval(
    val segmentIndex: Int,
    val phase: ProtocolPhase,
    val taskLabel: String?,
    val afterDeviceTimeUs: Long,
    val untilDeviceTimeUs: Long?
)

/** Phase intervals from operator marks. The same rules are applied by the export readers. */
object ProtocolPhases {
    const val MAX_MARKERS = 200
    const val MAX_TASK_LABEL_CHARS = 64

    /**
     * Each mark that starts a phase opens an interval at its anchor; the next mark
     * in the same segment (start or end) closes it. Phases never cross segments:
     * after a link loss the operator marks again. Empty intervals (two marks on
     * the same sample) are left out.
     */
    fun intervals(markers: List<PhaseMarker>): List<PhaseInterval> {
        val out = ArrayList<PhaseInterval>()
        for ((k, m) in markers.withIndex()) {
            val phase = m.phase ?: continue
            val next = markers.subList(k + 1, markers.size).firstOrNull { it.segmentIndex == m.segmentIndex }
            if (next != null && next.deviceTimeUs <= m.deviceTimeUs) continue
            out += PhaseInterval(m.segmentIndex, phase, m.taskLabel, m.deviceTimeUs, next?.deviceTimeUs)
        }
        return out
    }

    /** The intervals that overlap a session of [segmentIndex] spanning device times [firstUs, lastUs]. */
    fun overlapping(intervals: List<PhaseInterval>, segmentIndex: Int, firstUs: Long, lastUs: Long): List<PhaseInterval> =
        intervals.filter {
            it.segmentIndex == segmentIndex && it.afterDeviceTimeUs < lastUs &&
                (it.untilDeviceTimeUs == null || it.untilDeviceTimeUs >= firstUs)
        }
}
