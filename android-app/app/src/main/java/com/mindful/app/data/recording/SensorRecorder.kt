package com.mindful.app.data.recording

import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.PersistenceStatus
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.repository.SensorRecordingRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Upper bounds of one recording. Reaching one stops the recording; nothing is
 * overwritten. Together they bound the size of the saved journal.
 */
data class RecorderCapacity(
    val maxEcgSamples: Int = 30 * 60 * 125,   // 30 min at the device's nominal 125 Hz
    val maxGsrSamples: Int = 30 * 60 * 128,
    val maxStatusReports: Int = 2 * 60 * 60,  // 2 h of the firmware's 1 Hz STATUS
    val maxSegments: Int = 200
) {
    init {
        require(maxEcgSamples > 0 && maxGsrSamples > 0 && maxStatusReports > 0 && maxSegments > 0)
    }
}

/**
 * The lossless recorder. [com.mindful.app.data.device.DefaultDeviceLinkRepository]
 * calls it synchronously, in packet order, for every accepted batch. There is no
 * intermediate buffer between decoding and storage, so the UI's lossy display
 * flows cannot affect what is recorded.
 *
 * Boundaries: a link session is a [com.mindful.app.domain.model.RecordingSegment];
 * inside it each protocol stream segment (seq 0, index restart, reconnect) is a
 * separate run. A gap inside a run is recorded as a
 * [com.mindful.app.domain.model.StreamGap] and never filled. Storage is bounded
 * by [RecorderCapacity]: on reaching it the recording stops with
 * [RecordingStatus.STOPPED_CAPACITY] and every later sample is counted as
 * discarded, until [stop].
 *
 * With [persistence], every change is also appended to the recording's journal
 * as it happens, so a recording survives the app being killed. If saving fails,
 * recording continues in memory, the summary says so and the recording is no
 * longer called lossless.
 */
@Singleton
class SensorRecorder(
    private val capacity: RecorderCapacity,
    private val clock: WallClock,
    private val persistence: RecordingPersistence? = null
) : SensorRecordingRepository {

    @Inject
    constructor(clock: WallClock, persistence: RecordingPersistence) : this(RecorderCapacity(), clock, persistence)

    constructor(clock: WallClock) : this(RecorderCapacity(), clock, null)

    private val lock = Any()
    private val _summary = MutableStateFlow(RecordingSummary())
    override val summary: StateFlow<RecordingSummary> = _summary.asStateFlow()

    private var model: RecordingModel? = null
    private var journal: RecordingJournal? = null
    /** Between start and stop: storing samples, or counting them as discarded after capacity. */
    private var accepting = false
    private var link: LinkContext? = null
    private var persistenceStatus = PersistenceStatus.MEMORY_ONLY
    private var persistenceError: String? = null

    private class LinkContext(val device: SensorDevice, val source: SensorSourceKind, var info: SensorDeviceInfo?)

    /** Opens the journal when persistence is configured, so call it off the main thread. */
    override fun start() {
        synchronized(lock) {
            if (accepting && model?.status == RecordingStatus.RECORDING) return
            if (accepting) finish()   // a recording stopped at capacity is closed first
            val startedAt = clock.nowMillis()
            persistenceError = null
            val opened = persistence?.let { p ->
                try {
                    p.open("rec-$startedAt", startedAt, capacity)
                } catch (e: Exception) {
                    persistenceError = "not saved: ${e.message ?: e.javaClass.simpleName}"
                    null
                }
            }
            journal = opened
            val m = RecordingModel(opened?.recordingId ?: "rec-$startedAt", startedAt)
            model = m
            persistenceStatus = when {
                persistence == null -> PersistenceStatus.MEMORY_ONLY
                opened != null -> PersistenceStatus.SAVING
                else -> PersistenceStatus.FAILED.also { m.markPersistence(storageWriteFailed = true) }
            }
            accepting = true
            publish()
        }
    }

    /** Closes and finalizes the saved journal (a file sync), so call it off the main thread. */
    override fun stop() {
        synchronized(lock) {
            if (!accepting) return
            finish()
            publish()
        }
    }

    override fun snapshot(): Recording? {
        synchronized(lock) {
            return model?.build()
        }
    }

    override fun assembleEcgSessions(): List<AssembledEcgSession> =
        snapshot()?.let(EcgSessionAssembler::assemble).orEmpty()

    override fun markPhase(phase: ProtocolPhase?, taskLabel: String?): Boolean {
        synchronized(lock) {
            val m = model ?: return false
            if (!accepting || m.status != RecordingStatus.RECORDING) return false
            val segment = m.openSegmentIndex ?: return false
            val (sampleIndex, deviceTimeUs) = m.lastEcgSampleOfOpenSegment() ?: return false
            if (m.phaseMarkerCount >= ProtocolPhases.MAX_MARKERS) return false
            val label = taskLabel?.trim()?.takeIf { it.isNotEmpty() }
            if (label != null && (phase == null || label.length > ProtocolPhases.MAX_TASK_LABEL_CHARS)) return false
            if (phase == null && m.currentPhase() == null) return false
            val marker = PhaseMarker(m.phaseMarkerCount, phase, label, clock.nowMillis(), segment, deviceTimeUs, sampleIndex)
            emit { phaseMarked(marker) }
            publish()
            return true
        }
    }

    // ---- sink used by the device-link repository -------------------------

    /** Called before each connection attempt, so the first sample already knows its device. */
    fun onLinkStarting(device: SensorDevice, source: SensorSourceKind) {
        synchronized(lock) {
            closeSegment(SegmentEndReason.LINK_LOST, "new link before the previous one was closed")
            link = LinkContext(device, source, null)
            publish()
        }
    }

    fun onDeviceInfo(info: SensorDeviceInfo) {
        synchronized(lock) {
            link?.info = info
            val m = model ?: return
            if (m.openSegmentSource != null && !m.openSegmentHasInfo) emit { segmentInfo(info) }
        }
    }

    fun onDeviceStatus(status: SensorDeviceStatus) {
        synchronized(lock) {
            val m = model ?: return
            if (!accepting || m.status != RecordingStatus.RECORDING || m.openSegmentSource == null) return
            if (m.statusReportCount >= capacity.maxStatusReports) {
                reachCapacity(discarded = 0, detail = "status report limit reached")
                publish()
                return
            }
            emit { statusReport(status) }
        }
    }

    fun onLinkEnded(reason: SegmentEndReason, detail: String?) {
        synchronized(lock) {
            val m = model
            val hadSegment = m?.openSegmentSource != null
            closeSegment(reason, detail)
            if (reason == SegmentEndReason.LINK_LOST && accepting && m?.status == RecordingStatus.RECORDING && hadSegment) {
                emit { counted(IntegrityDelta(linkLosses = 1)) }
            }
            link = null
            publish()
        }
    }

    fun onEcg(batch: EcgSampleBatch, lostPackets: Long, lostSamples: Long) {
        synchronized(lock) {
            val n = batch.ecgCounts.size
            val m = acceptingModel(n) ?: return
            if (!ensureSegment(m, batch.source)) {
                reachCapacity(discarded = n.toLong(), detail = "segment limit reached")
                publish()
                return
            }
            val room = (capacity.maxEcgSamples - m.integrity.ecgSamples).coerceIn(0L, n.toLong()).toInt()
            val span = batch.lastSampleOffsetUs
            val ch1 = batch.ch1Counts
            val chunk = EcgChunk(
                streamSegment = batch.segment,
                lostPackets = lostPackets,
                lostSamples = lostSamples,
                firstSampleIndex = batch.firstSampleIndex,
                ecgCounts = IntArray(room) { batch.ecgCounts[it] },
                ch1Counts = ch1?.let { c -> IntArray(room) { c[it] } },
                // Spec 4.2: exact first time, evenly spaced across the packet's span.
                deviceTimeUs = LongArray(room) { batch.firstSampleDeviceTimeUs + if (n > 1) span * it / (n - 1) else 0L },
                valid = BooleanArray(room) { batch.isValid(it) },
                flags = batch.qualityFlags
            )
            emit { ecg(chunk) }
            if (room < n) reachCapacity(discarded = (n - room).toLong(), detail = "bounded buffer full")
            publish()
        }
    }

    fun onGsr(batch: GsrSampleBatch, lostPackets: Long, lostSamples: Long) {
        synchronized(lock) {
            val n = batch.rawCounts.size
            val m = acceptingModel(n) ?: return
            if (!ensureSegment(m, batch.source)) {
                reachCapacity(discarded = n.toLong(), detail = "segment limit reached")
                publish()
                return
            }
            val room = (capacity.maxGsrSamples - m.integrity.gsrSamples).coerceIn(0L, n.toLong()).toInt()
            val chunk = GsrChunk(
                streamSegment = batch.segment,
                lostPackets = lostPackets,
                lostSamples = lostSamples,
                firstSampleIndex = batch.firstSampleIndex,
                rawCounts = IntArray(room) { batch.rawCounts[it] },
                deviceTimeUs = LongArray(room) { batch.firstSampleDeviceTimeUs + batch.offsetsUs[it] },   // exact per sample
                flags = batch.qualityFlags
            )
            emit { gsr(chunk) }
            if (room < n) reachCapacity(discarded = (n - room).toLong(), detail = "bounded buffer full")
            publish()
        }
    }

    fun onMalformedValue() = count(IntegrityDelta(malformedValues = 1))
    fun onDuplicatePacket() = count(IntegrityDelta(duplicatePackets = 1))
    fun onTransportOverflow(events: Long) = count(IntegrityDelta(transportOverflowEvents = events))

    // ---- internals ---------------------------------------------------------

    /**
     * Applies one event to the model and then to the journal. Arguments must be
     * computed before the call: the block runs once for each.
     */
    private inline fun emit(event: RecordingEvents.() -> Unit) {
        val m = model ?: return
        m.event()
        val j = journal ?: return
        try {
            j.event()
        } catch (e: Exception) {
            saveFailed(j, e, "saving stopped")
        }
    }

    private fun saveFailed(j: RecordingJournal, e: Exception, what: String) {
        j.abandon(e)
        journal = null
        model?.markPersistence(storageWriteFailed = true)
        persistenceStatus = PersistenceStatus.FAILED
        persistenceError = "$what: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun finish() {
        val m = model ?: return
        closeSegment(SegmentEndReason.RECORDING_STOPPED, null)
        if (m.status == RecordingStatus.RECORDING) emit { statusChanged(RecordingStatus.STOPPED) }
        val endedAt = clock.nowMillis()
        m.markEnded(endedAt)
        accepting = false
        val j = journal ?: return
        journal = null
        try {
            j.finish(endedAt, m.status, m.integrity, m.sources)
            persistenceStatus = PersistenceStatus.SAVED
        } catch (e: Exception) {
            saveFailed(j, e, "saving failed")
        }
    }

    private fun count(delta: IntegrityDelta) {
        synchronized(lock) {
            if (accepting) {
                emit { counted(delta) }
                publish()
            }
        }
    }

    /** The model if [n] samples may be stored; after capacity, counts them as discarded instead. */
    private fun acceptingModel(n: Int): RecordingModel? {
        val m = model ?: return null
        if (!accepting) return null
        return when (m.status) {
            RecordingStatus.RECORDING -> m
            RecordingStatus.STOPPED_CAPACITY -> {
                emit { counted(IntegrityDelta(samplesDiscardedAtCapacity = n.toLong())) }
                publish()
                null
            }
            else -> null
        }
    }

    private fun reachCapacity(discarded: Long, detail: String) {
        if (discarded > 0) emit { counted(IntegrityDelta(samplesDiscardedAtCapacity = discarded)) }
        closeSegment(SegmentEndReason.CAPACITY_REACHED, detail)
        emit { statusChanged(RecordingStatus.STOPPED_CAPACITY) }
    }

    /** Makes sure a segment for [source] is open; false if the segment limit forbids a new one. */
    private fun ensureSegment(m: RecordingModel, source: SensorSourceKind): Boolean {
        if (m.openSegmentSource == source) return true
        closeSegment(SegmentEndReason.SOURCE_CHANGED, "data from another source")
        if (m.segmentCount >= capacity.maxSegments) return false
        val ctx = link?.takeIf { it.source == source }
        val deviceId = ctx?.device?.id ?: "unknown"
        val deviceName = ctx?.device?.name ?: "unknown"
        val info = ctx?.info
        val startedAt = clock.nowMillis()
        emit { segmentOpened(source, deviceId, deviceName, info, startedAt) }
        return true
    }

    private fun closeSegment(reason: SegmentEndReason, detail: String?) {
        val m = model ?: return
        if (m.openSegmentSource == null) return
        val endedAt = clock.nowMillis()
        emit { segmentClosed(reason, detail, endedAt) }
    }

    private fun publish() {
        val m = model
        _summary.value = RecordingSummary(
            status = m?.status ?: RecordingStatus.IDLE,
            recordingId = m?.recordingId,
            integrity = m?.integrity ?: RecordingIntegrity(),
            sources = m?.sources.orEmpty(),
            persistence = persistenceStatus,
            persistenceError = persistenceError,
            currentPhase = m?.currentPhase(),
            phaseMarkingAvailable = m != null && accepting && m.status == RecordingStatus.RECORDING &&
                m.lastEcgSampleOfOpenSegment() != null,
            phaseMarkers = m?.phaseMarkerCount ?: 0
        )
    }
}
