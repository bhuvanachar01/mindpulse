package com.mindful.app.domain.model

/** Why a recording segment ended. Segments are never merged across these boundaries. */
enum class SegmentEndReason {
    LINK_LOST,
    USER_DISCONNECTED,
    SOURCE_CHANGED,
    RECORDING_STOPPED,
    CAPACITY_REACHED,
    /** The saved copy ends while the segment was open: the app stopped, or saving failed, before it closed. */
    INTERRUPTED
}

enum class RecordingStatus {
    IDLE,
    RECORDING,
    STOPPED,
    /** A bound was reached (samples, status reports or segments); later samples were discarded and counted. */
    STOPPED_CAPACITY
}

/** Whether the current recording is also being written to local storage. */
enum class PersistenceStatus {
    /** No storage is configured (tests); the recording lives in memory only. */
    MEMORY_ONLY,
    SAVING,
    SAVED,
    /** Saving could not start or stopped after an error; the saved copy is missing data or absent. */
    FAILED
}

/** One reason a recording is not complete. A recording is complete only when there are none. */
enum class IntegrityIssue {
    STREAM_GAPS,
    LINK_LOST,
    MALFORMED_VALUES,
    TRANSPORT_OVERFLOW,
    CAPACITY_DISCARD,
    INTERRUPTED,
    JOURNAL_DAMAGED,
    STORAGE_WRITE_FAILED
}

/**
 * Data-handling facts of a recording, kept separate so nothing is claimed that
 * did not happen.
 *
 * [appLossless]: the app stored every sample it successfully received, with no
 * transport overflow, no undecodable values and no capacity discard, and the
 * saved copy holds all of it: it was closed normally, reads back undamaged and
 * every write succeeded.
 * [streamComplete]: additionally, no packet or sample gap was seen and the link
 * never dropped, so the recording is continuous.
 */
data class RecordingIntegrity(
    val ecgSamples: Long = 0,
    val gsrSamples: Long = 0,
    val ecgInvalidSamples: Long = 0,
    val lostPackets: Long = 0,
    val lostSamples: Long = 0,
    val duplicatePackets: Long = 0,
    val malformedValues: Long = 0,
    val transportOverflowEvents: Long = 0,
    val samplesDiscardedAtCapacity: Long = 0,
    val linkLosses: Int = 0,
    val segments: Int = 0,
    /** The app stopped (killed or crashed) before the recording was closed; recovered from its journal. */
    val interrupted: Boolean = false,
    /** The saved journal was truncated or failed a checksum; data after the damage is lost. */
    val journalDamaged: Boolean = false,
    /** A write to storage failed; the saved copy ends at that point or does not exist. */
    val storageWriteFailed: Boolean = false
) {
    val appLossless: Boolean
        get() = malformedValues == 0L && transportOverflowEvents == 0L && samplesDiscardedAtCapacity == 0L &&
            !interrupted && !journalDamaged && !storageWriteFailed
    val streamComplete: Boolean
        get() = appLossless && lostPackets == 0L && lostSamples == 0L && linkLosses == 0

    val issues: List<IntegrityIssue>
        get() = buildList {
            if (lostPackets > 0 || lostSamples > 0) add(IntegrityIssue.STREAM_GAPS)
            if (linkLosses > 0) add(IntegrityIssue.LINK_LOST)
            if (malformedValues > 0) add(IntegrityIssue.MALFORMED_VALUES)
            if (transportOverflowEvents > 0) add(IntegrityIssue.TRANSPORT_OVERFLOW)
            if (samplesDiscardedAtCapacity > 0) add(IntegrityIssue.CAPACITY_DISCARD)
            if (interrupted) add(IntegrityIssue.INTERRUPTED)
            if (journalDamaged) add(IntegrityIssue.JOURNAL_DAMAGED)
            if (storageWriteFailed) add(IntegrityIssue.STORAGE_WRITE_FAILED)
        }
}

data class RecordingSummary(
    val status: RecordingStatus = RecordingStatus.IDLE,
    val recordingId: String? = null,
    val integrity: RecordingIntegrity = RecordingIntegrity(),
    val sources: Set<SensorSourceKind> = emptySet(),
    val persistence: PersistenceStatus = PersistenceStatus.MEMORY_ONLY,
    val persistenceError: String? = null,
    /** The phase marked last in the open segment; null when none is running. */
    val currentPhase: PhaseMarker? = null,
    /** A phase can be marked now: recording, with ECG arriving in the open segment. */
    val phaseMarkingAvailable: Boolean = false,
    val phaseMarkers: Int = 0
)

/**
 * A protocol phase of a data-collection session, marked by the operator while
 * recording. These are the labels a recording carries: what the protocol was
 * doing, never anything derived from the signal. Mapping phases to training
 * classes is a protocol decision, not made here.
 */
enum class ProtocolPhase {
    BASELINE,
    STRESS_TASK,
    RECOVERY
}

/**
 * One operator mark. [phase] starts a phase; null ends the current one.
 * The mark is anchored to the device clock: [deviceTimeUs] and [sampleIndex]
 * are those of the newest ECG sample received when it was made, in segment
 * [segmentIndex]. The phase covers samples AFTER that one, up to and including
 * the anchor of the next mark in the same segment, or to the segment's end.
 * Precision: one packet (about 80 ms) plus Bluetooth latency.
 */
data class PhaseMarker(
    val index: Int,
    val phase: ProtocolPhase?,
    val taskLabel: String?,
    val wallMillis: Long,
    val segmentIndex: Int,
    val deviceTimeUs: Long,
    val sampleIndex: Long
)

/** A gap inside a stream run: samples the device produced that never arrived. Never filled in. */
data class StreamGap(
    val afterSampleIndex: Long,
    val lostSamples: Long,
    val lostPackets: Long
)

/**
 * One contiguous stream run of ECG (one protocol stream segment). Parallel arrays,
 * one entry per received sample. Device times follow the protocol (spec 4.2):
 * exact for each packet's first sample, evenly spaced across the packet's span
 * for the rest, because the protocol carries no per-sample ECG time.
 */
class EcgRun(
    val streamSegment: Int,
    val sampleIndex: LongArray,
    val ecgCounts: IntArray,
    val ch1Counts: IntArray?,
    val deviceTimeUs: LongArray,
    val valid: BooleanArray,
    /** Quality flags of each sample's packet, as one entry per sample. */
    val flags: List<Set<DataQualityFlag>>,
    val gaps: List<StreamGap>
) {
    val size: Int get() = sampleIndex.size
}

/** One contiguous GSR run; device times are exact per sample (spec 4.3). Raw ADS1115 counts. */
class GsrRun(
    val streamSegment: Int,
    val sampleIndex: LongArray,
    val rawCounts: IntArray,
    val deviceTimeUs: LongArray,
    val qualityFlags: Set<DataQualityFlag>,
    val gaps: List<StreamGap>
) {
    val size: Int get() = sampleIndex.size
}

/** Data from one link session (connect until the link ends), from one device and source. */
class RecordingSegment(
    val index: Int,
    val source: SensorSourceKind,
    val deviceId: String,
    val deviceName: String,
    val deviceInfo: SensorDeviceInfo?,
    val startedAtWallMillis: Long,
    val endedAtWallMillis: Long?,
    val endReason: SegmentEndReason?,
    val endDetail: String?,
    val ecgRuns: List<EcgRun>,
    val gsrRuns: List<GsrRun>,
    /** Every STATUS report received during the segment: the firmware's own counters and flags. */
    val statusReports: List<SensorDeviceStatus>
)

/** An immutable copy of a recording. [endedAtWallMillis] is null while recording or when unknown (interrupted). */
class Recording(
    val recordingId: String,
    val status: RecordingStatus,
    val startedAtWallMillis: Long,
    val endedAtWallMillis: Long?,
    val segments: List<RecordingSegment>,
    val integrity: RecordingIntegrity,
    /** Operator-marked protocol phases, in the order they were made. */
    val phaseMarkers: List<PhaseMarker>
)

/**
 * A gap-free stretch of ECG from one run, shaped like the Python pipeline's
 * `EcgSession` (aimh.ecg-pipeline.v1) input, with the reasons it may not be scored.
 */
class AssembledEcgSession(
    val sessionId: String,
    val segmentIndex: Int,
    val runIndex: Int,
    val source: SensorSourceKind,
    val deviceId: String,
    val nominalSamplingRateHz: Double?,
    val measuredSamplingRateHz: Double?,
    val firstSampleIndex: Long,
    val ecgCounts: IntArray,
    /** Device clock, microseconds since boot; never the phone's arrival time. */
    val deviceTimeUs: LongArray,
    val qualityFlags: Set<DataQualityFlag>,
    val startReason: String,
    val endReason: String,
    val eligibility: SessionEligibility
) {
    val size: Int get() = ecgCounts.size

    /** [deviceTimeUs] in seconds since device boot. */
    val sampleTimesSeconds: DoubleArray by lazy { DoubleArray(size) { deviceTimeUs[it] / 1_000_000.0 } }
}

/** Mirror of the Python input contract's verdict; the pipeline re-checks everything on its side. */
data class SessionEligibility(
    val eligibleForInference: Boolean,
    val reasons: List<String>,
    val shorterThanOneWindow: Boolean
)

/** Whether the current recording would survive the screen turning off or the user leaving the app. */
enum class BackgroundProtection {
    /** Nothing is being recorded or saved. */
    NOT_NEEDED,
    /** A foreground service keeps the app and its Bluetooth link running. */
    PROTECTED,
    /** Recording, but Android may stop the app in the background (for example, Bluetooth permission missing). */
    UNPROTECTED
}
