package com.mindful.app.data.recording

import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind

/**
 * ECG samples the recorder stored from one packet. Sample i has index
 * [firstSampleIndex] + i; [deviceTimeUs] holds the protocol's times (spec 4.2).
 * [lostPackets] and [lostSamples] are the gap the receiver saw before this packet.
 */
class EcgChunk(
    val streamSegment: Int,
    val lostPackets: Long,
    val lostSamples: Long,
    val firstSampleIndex: Long,
    val ecgCounts: IntArray,
    val ch1Counts: IntArray?,
    val deviceTimeUs: LongArray,
    val valid: BooleanArray,
    val flags: Set<DataQualityFlag>
) {
    val size: Int get() = ecgCounts.size
}

/** GSR samples the recorder stored from one packet; device times are exact per sample. */
class GsrChunk(
    val streamSegment: Int,
    val lostPackets: Long,
    val lostSamples: Long,
    val firstSampleIndex: Long,
    val rawCounts: IntArray,
    val deviceTimeUs: LongArray,
    val flags: Set<DataQualityFlag>
) {
    val size: Int get() = rawCounts.size
}

/** Counter increments that are not samples. */
data class IntegrityDelta(
    val malformedValues: Long = 0,
    val duplicatePackets: Long = 0,
    val transportOverflowEvents: Long = 0,
    val samplesDiscardedAtCapacity: Long = 0,
    val linkLosses: Int = 0
) {
    val isEmpty: Boolean
        get() = malformedValues == 0L && duplicatePackets == 0L && transportOverflowEvents == 0L &&
            samplesDiscardedAtCapacity == 0L && linkLosses == 0

    operator fun plus(o: IntegrityDelta) = IntegrityDelta(
        malformedValues + o.malformedValues,
        duplicatePackets + o.duplicatePackets,
        transportOverflowEvents + o.transportOverflowEvents,
        samplesDiscardedAtCapacity + o.samplesDiscardedAtCapacity,
        linkLosses + o.linkLosses
    )
}

/**
 * Every change to a recording, in the order it happened. The in-memory
 * [RecordingModel] and the on-disk journal receive exactly the same calls with
 * the same arguments, so a journal replays into the same recording.
 */
interface RecordingEvents {
    fun segmentOpened(
        source: SensorSourceKind,
        deviceId: String,
        deviceName: String,
        info: SensorDeviceInfo?,
        startedAtWallMillis: Long
    )

    /** DEVICE_INFO for the open segment, which had none yet. */
    fun segmentInfo(info: SensorDeviceInfo)

    fun statusReport(status: SensorDeviceStatus)

    fun ecg(chunk: EcgChunk)

    fun gsr(chunk: GsrChunk)

    fun segmentClosed(reason: SegmentEndReason, detail: String?, endedAtWallMillis: Long?)

    fun counted(delta: IntegrityDelta)

    fun statusChanged(status: RecordingStatus)

    fun phaseMarked(marker: PhaseMarker)
}

/** Durable storage the recorder writes into while it records. */
interface RecordingPersistence {
    /**
     * Creates storage for a new recording. The id may get a suffix if [preferredId]
     * is taken; [RecordingJournal.recordingId] is the one used.
     *
     * @throws java.io.IOException or [IllegalStateException] when the recording cannot be saved
     */
    fun open(preferredId: String, startedAtWallMillis: Long, capacity: RecorderCapacity): RecordingJournal
}

/**
 * The open, append-only saved copy of one recording. The recorder calls it
 * under its own lock, in event order. Any call may throw when storage fails.
 */
interface RecordingJournal : RecordingEvents {
    val recordingId: String

    /** Writes the end marker, makes the file durable and records the recording as finalized. */
    fun finish(
        endedAtWallMillis: Long,
        status: RecordingStatus,
        integrity: RecordingIntegrity,
        sources: Set<SensorSourceKind>
    )

    /** Gives up after a failure: closes the file and records the saved copy as incomplete. Never throws. */
    fun abandon(cause: Throwable)
}
