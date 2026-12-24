package com.mindful.app.domain.model

import kotlin.math.roundToInt

/** The on-phone model, as shipped in the app assets. */
data class StressModelInfo(
    val modelId: String,
    /** Decision threshold on the probability (0.5, fixed before testing). */
    val threshold: Double,
    /** What the model is not validated for; shown wherever its output is shown. */
    val notValidated: String,
    val weightsSha256: String
)

/**
 * The model's output for one 60 s ECG window: the probability that the window resembles
 * the STRESS-protocol condition it was trained on. Not a measurement of psychological
 * stress and not a clinical assessment.
 */
data class StressEstimate(
    val probability: Double,
    val windowEndWallMillis: Long,
    val source: SensorSourceKind
) {
    /** 0-100, the probability as a percentage. */
    val score: Int get() = (probability * 100).roundToInt().coerceIn(0, 100)
}

/** Heart rate of one 60 s ECG window, reported only when the window passed the RR-interval rule. */
data class HeartRateReading(
    val bpm: Double,
    val windowEndWallMillis: Long,
    val source: SensorSourceKind
)

enum class LiveAnalysisUnavailable {
    /** No ECG has arrived (no stream, or it stopped more than a few seconds ago). */
    NO_ECG_STREAM,

    /** Collecting the first 60 s of uninterrupted, valid ECG. */
    WARMING_UP,

    /** The ADS1292R internal test signal is on: it is not human ECG. */
    TEST_SIGNAL,

    /** The device's ECG rate is not the 125 Hz the model takes. */
    UNSUPPORTED_RATE,

    /** The model files could not be loaded. */
    MODEL_UNAVAILABLE
}

/** What the phone computes from the live ECG stream. */
data class LiveAnalysisState(
    val source: SensorSourceKind? = null,
    /** Why there is no current estimate; null while estimates are being produced. */
    val unavailable: LiveAnalysisUnavailable? = LiveAnalysisUnavailable.NO_ECG_STREAM,
    /** Seconds of uninterrupted valid ECG collected so far (an estimate needs 60). */
    val contiguousSeconds: Double = 0.0,
    val latestStress: StressEstimate? = null,
    val latestHeartRate: HeartRateReading? = null,
    /** Why the most recent window gave no heart rate (too many irregular intervals, ...). */
    val heartRateRejection: String? = null,
    /** Estimates of the current stream, oldest first (at most one hour). */
    val recentStress: List<StressEstimate> = emptyList(),
    val model: StressModelInfo? = null,
    val modelError: String? = null
)

/** The model run over one saved recording, offline, with the same 60 s windows every 30 s. */
data class RecordingAnalysis(
    val recordingId: String,
    val startedAtWallMillis: Long,
    val endedAtWallMillis: Long?,
    val sources: Set<SensorSourceKind>,
    val windowsScored: Int,
    /** Windows that could not be scored: shorter run, invalid samples, test signal, flat signal. */
    val windowsSkipped: Int,
    val meanProbability: Double?,
    /** Fraction of scored windows at or above the model threshold. */
    val fractionAboveThreshold: Double?,
    val meanHeartRateBpm: Double?,
    val heartRateWindows: Int,
    val modelWeightsSha256: String,
    /** True when the recording contains the internal test signal or simulated data, not human ECG. */
    val includesNonHumanData: Boolean
) {
    val meanScore: Int? get() = meanProbability?.let { (it * 100).roundToInt().coerceIn(0, 100) }
}
