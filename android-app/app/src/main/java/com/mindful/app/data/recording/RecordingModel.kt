package com.mindful.app.data.recording

import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.EcgRun
import com.mindful.app.domain.model.GsrRun
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.RecordingSegment
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StreamGap

/**
 * The mutable contents of one recording. It only applies [RecordingEvents]; what
 * to record is decided by [SensorRecorder]. Replaying a journal into a new model
 * rebuilds the same recording. Not thread-safe: callers hold their own lock.
 *
 * An event that does not fit the current state (data outside a segment, say)
 * throws [IllegalStateException]; the recorder never emits one, so in a replay
 * it marks a damaged journal.
 */
class RecordingModel(val recordingId: String, val startedAtWallMillis: Long) : RecordingEvents {

    var status = RecordingStatus.RECORDING
        private set
    var integrity = RecordingIntegrity()
        private set
    var endedAtWallMillis: Long? = null
        private set
    var statusReportCount = 0
        private set

    private val segments = ArrayList<SegmentBuilder>()
    private var open: SegmentBuilder? = null
    private val markers = ArrayList<PhaseMarker>()

    val segmentCount: Int get() = segments.size
    val openSegmentSource: SensorSourceKind? get() = open?.source
    val openSegmentIndex: Int? get() = open?.index
    val phaseMarkerCount: Int get() = markers.size

    /** (sample index, device time) of the newest ECG sample in the open segment. */
    fun lastEcgSampleOfOpenSegment(): Pair<Long, Long>? = open?.lastEcgSample()

    /** The phase running in the open segment, if the last mark there started one. */
    fun currentPhase(): PhaseMarker? {
        val seg = open?.index ?: return null
        return markers.lastOrNull { it.segmentIndex == seg }?.takeIf { it.phase != null }
    }
    val openSegmentHasInfo: Boolean get() = open?.info != null
    val sources: Set<SensorSourceKind> get() = segments.mapTo(LinkedHashSet()) { it.source }

    override fun segmentOpened(
        source: SensorSourceKind,
        deviceId: String,
        deviceName: String,
        info: SensorDeviceInfo?,
        startedAtWallMillis: Long
    ) {
        check(open == null) { "segment ${open?.index} is still open" }
        val seg = SegmentBuilder(segments.size, source, deviceId, deviceName, info, startedAtWallMillis)
        segments += seg
        open = seg
        integrity = integrity.copy(segments = segments.size)
    }

    override fun segmentInfo(info: SensorDeviceInfo) {
        openSegment().info = info
    }

    override fun statusReport(status: SensorDeviceStatus) {
        openSegment().statusReports += status
        statusReportCount++
    }

    override fun ecg(chunk: EcgChunk) {
        check(chunk.deviceTimeUs.size == chunk.size && chunk.valid.size == chunk.size &&
            (chunk.ch1Counts == null || chunk.ch1Counts.size == chunk.size)) { "ECG chunk arrays differ in length" }
        val run = openSegment().ecgRun(chunk.streamSegment)
        if (run.size > 0 && (chunk.lostPackets > 0 || chunk.lostSamples > 0)) {
            run.gaps += StreamGap(run.index.last(), chunk.lostSamples, chunk.lostPackets)
        }
        var invalid = 0
        for (i in 0 until chunk.size) {
            run.index.add(chunk.firstSampleIndex + i)
            run.ecg.add(chunk.ecgCounts[i])
            chunk.ch1Counts?.let { run.ch1Add(it[i]) }
            run.time.add(chunk.deviceTimeUs[i])
            if (!chunk.valid[i]) invalid++
            run.valid.add(chunk.valid[i])
            run.flags += chunk.flags
        }
        integrity = integrity.copy(
            ecgSamples = integrity.ecgSamples + chunk.size,
            ecgInvalidSamples = integrity.ecgInvalidSamples + invalid,
            lostPackets = integrity.lostPackets + chunk.lostPackets,
            lostSamples = integrity.lostSamples + chunk.lostSamples
        )
    }

    override fun gsr(chunk: GsrChunk) {
        check(chunk.deviceTimeUs.size == chunk.size) { "GSR chunk arrays differ in length" }
        val run = openSegment().gsrRun(chunk.streamSegment)
        if (run.size > 0 && (chunk.lostPackets > 0 || chunk.lostSamples > 0)) {
            run.gaps += StreamGap(run.index.last(), chunk.lostSamples, chunk.lostPackets)
        }
        for (i in 0 until chunk.size) {
            run.index.add(chunk.firstSampleIndex + i)
            run.raw.add(chunk.rawCounts[i])
            run.time.add(chunk.deviceTimeUs[i])
        }
        run.flags += chunk.flags
        integrity = integrity.copy(
            gsrSamples = integrity.gsrSamples + chunk.size,
            lostPackets = integrity.lostPackets + chunk.lostPackets,
            lostSamples = integrity.lostSamples + chunk.lostSamples
        )
    }

    override fun segmentClosed(reason: SegmentEndReason, detail: String?, endedAtWallMillis: Long?) {
        val seg = openSegment()
        seg.endedAt = endedAtWallMillis
        seg.endReason = reason
        seg.endDetail = detail
        open = null
    }

    override fun counted(delta: IntegrityDelta) {
        integrity = integrity.copy(
            malformedValues = integrity.malformedValues + delta.malformedValues,
            duplicatePackets = integrity.duplicatePackets + delta.duplicatePackets,
            transportOverflowEvents = integrity.transportOverflowEvents + delta.transportOverflowEvents,
            samplesDiscardedAtCapacity = integrity.samplesDiscardedAtCapacity + delta.samplesDiscardedAtCapacity,
            linkLosses = integrity.linkLosses + delta.linkLosses
        )
    }

    override fun phaseMarked(marker: PhaseMarker) {
        check(marker.index == markers.size) { "phase mark ${marker.index} out of order" }
        check(marker.segmentIndex in segments.indices) { "phase mark in unknown segment ${marker.segmentIndex}" }
        markers.lastOrNull { it.segmentIndex == marker.segmentIndex }?.let {
            check(marker.deviceTimeUs >= it.deviceTimeUs) { "phase mark ${marker.index} goes back in device time" }
        }
        markers += marker
    }

    override fun statusChanged(status: RecordingStatus) {
        check(status != RecordingStatus.IDLE) { "a recording cannot become IDLE" }
        this.status = status
    }

    /** The recording was closed normally at [endedAtWallMillis]. */
    fun markEnded(endedAtWallMillis: Long) {
        this.endedAtWallMillis = endedAtWallMillis
    }

    /** Facts about the saved copy that the events themselves cannot carry. */
    fun markPersistence(interrupted: Boolean = false, journalDamaged: Boolean = false, storageWriteFailed: Boolean = false) {
        integrity = integrity.copy(
            interrupted = integrity.interrupted || interrupted,
            journalDamaged = integrity.journalDamaged || journalDamaged,
            storageWriteFailed = integrity.storageWriteFailed || storageWriteFailed
        )
    }

    /** Ends a saved copy that stops mid-recording: closes the open segment as [SegmentEndReason.INTERRUPTED]. */
    fun closeUnfinished(detail: String) {
        if (open != null) segmentClosed(SegmentEndReason.INTERRUPTED, detail, null)
    }

    fun build(): Recording =
        Recording(recordingId, status, startedAtWallMillis, endedAtWallMillis, segments.map { it.build() }, integrity,
            markers.toList())

    private fun openSegment(): SegmentBuilder = checkNotNull(open) { "no segment is open" }

    private class EcgRunBuilder(val streamSegment: Int) {
        val index = LongBuffer()
        val ecg = IntBuffer()
        private var ch1: IntBuffer? = null
        val time = LongBuffer()
        val valid = BooleanBuffer()
        val flags = ArrayList<Set<DataQualityFlag>>()
        val gaps = ArrayList<StreamGap>()
        val size: Int get() = index.size

        fun ch1Add(v: Int) {
            (ch1 ?: IntBuffer().also { ch1 = it }).add(v)
        }

        // ch1 (respiration path, unverified) is kept only if every sample carried it;
        // the firmware always sends it (channel mask 0x03).
        fun build() = EcgRun(
            streamSegment, index.toArray(), ecg.toArray(), ch1?.takeIf { it.size == index.size }?.toArray(),
            time.toArray(), valid.toArray(), flags.toList(), gaps.toList()
        )
    }

    private class GsrRunBuilder(val streamSegment: Int) {
        val index = LongBuffer()
        val raw = IntBuffer()
        val time = LongBuffer()
        val flags = LinkedHashSet<DataQualityFlag>()
        val gaps = ArrayList<StreamGap>()
        val size: Int get() = index.size

        fun build() = GsrRun(streamSegment, index.toArray(), raw.toArray(), time.toArray(), flags.toSet(), gaps.toList())
    }

    private class SegmentBuilder(
        val index: Int,
        val source: SensorSourceKind,
        val deviceId: String,
        val deviceName: String,
        var info: SensorDeviceInfo?,
        val startedAt: Long
    ) {
        var endedAt: Long? = null
        var endReason: SegmentEndReason? = null
        var endDetail: String? = null
        val statusReports = ArrayList<SensorDeviceStatus>()
        private val ecgRuns = ArrayList<EcgRunBuilder>()
        private val gsrRuns = ArrayList<GsrRunBuilder>()

        /** A new protocol stream segment always starts a new run; runs are never joined. */
        fun lastEcgSample(): Pair<Long, Long>? =
            ecgRuns.lastOrNull()?.takeIf { it.size > 0 }?.let { it.index.last() to it.time.last() }

        fun ecgRun(streamSegment: Int): EcgRunBuilder =
            ecgRuns.lastOrNull()?.takeIf { it.streamSegment == streamSegment }
                ?: EcgRunBuilder(streamSegment).also { ecgRuns += it }

        fun gsrRun(streamSegment: Int): GsrRunBuilder =
            gsrRuns.lastOrNull()?.takeIf { it.streamSegment == streamSegment }
                ?: GsrRunBuilder(streamSegment).also { gsrRuns += it }

        fun build() = RecordingSegment(
            index, source, deviceId, deviceName, info, startedAt, endedAt, endReason, endDetail,
            ecgRuns.map { it.build() }, gsrRuns.map { it.build() }, statusReports.toList()
        )
    }
}
