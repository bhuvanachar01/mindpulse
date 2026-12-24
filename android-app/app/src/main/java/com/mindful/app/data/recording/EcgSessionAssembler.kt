package com.mindful.app.data.recording

import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.EcgRun
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingSegment
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.SessionEligibility

/**
 * Turns recorded ECG runs into gap-free sessions shaped like the Python
 * pipeline's input (`mindpulse_models/ecg_pipeline.py`, aimh.ecg-pipeline.v1).
 *
 * A session is a maximal stretch of one run in which every sample:
 * - follows the previous one in sample index (no lost sample),
 * - is valid (not flagged by the firmware's status-header check),
 * - has a device time step greater than 0 and at most [GAP_TOLERANCE_FACTOR]
 *   times the nominal period,
 * - carries the same TEST_SIGNAL state as its neighbours.
 * Anything else ends the session; nothing is interpolated, repaired or merged
 * across runs or segments. Times are device times, never phone arrival times.
 *
 * Eligibility mirrors the Python contract's rules. The Python side re-checks
 * everything; this verdict is advisory and can only be stricter, never looser.
 */
object EcgSessionAssembler {

    /** Mirrors ecg_pipeline.SUPPORTED_SAMPLING_RATES_HZ: training and detector acceptance rate. */
    val SUPPORTED_SAMPLING_RATES_HZ: List<Double> = listOf(256.0)

    /** Mirrors D-2026-10-24-WINDOW: a session shorter than one 60 s window yields none. */
    const val WINDOW_SECONDS: Double = 60.0

    /** Mirrors the registered threshold qc.gap.tolerance_factor (x nominal sample interval). */
    const val GAP_TOLERANCE_FACTOR: Double = 2.0

    /** Mirrors ecg_pipeline._TIMESTAMP_RATE_TOLERANCE. */
    const val TIMESTAMP_RATE_TOLERANCE: Double = 0.01

    fun assemble(recording: Recording): List<AssembledEcgSession> =
        recording.segments.flatMap { seg ->
            seg.ecgRuns.flatMapIndexed { r, run -> assembleRun("${recording.recordingId}/seg${seg.index}/run$r", seg, r, run) }
        }

    fun assembleRun(idPrefix: String, segment: RecordingSegment, runIndex: Int, run: EcgRun): List<AssembledEcgSession> {
        val nominal = segment.deviceInfo?.ecgNominalRateHz
        val maxStepUs = nominal?.let { GAP_TOLERANCE_FACTOR * 1_000_000.0 / it }
        val out = ArrayList<AssembledEcgSession>()
        var start = -1
        var startReason = "run start"

        fun close(endExclusive: Int, endReason: String) {
            if (start >= 0 && endExclusive > start) {
                out += build("$idPrefix/s${out.size}", segment, runIndex, run, start, endExclusive, startReason, endReason, nominal)
            }
            start = -1
        }

        for (i in 0 until run.size) {
            if (!run.valid[i]) {
                close(i, "invalid sample at index ${run.sampleIndex[i]}")
                startReason = "after invalid sample at index ${run.sampleIndex[i]}"
                continue
            }
            if (start >= 0) {
                val breakReason = when {
                    run.sampleIndex[i] != run.sampleIndex[i - 1] + 1 ->
                        "index gap: ${run.sampleIndex[i] - run.sampleIndex[i - 1] - 1} samples lost"
                    run.deviceTimeUs[i] <= run.deviceTimeUs[i - 1] ->
                        "non-increasing device time at index ${run.sampleIndex[i]}"
                    maxStepUs != null && run.deviceTimeUs[i] - run.deviceTimeUs[i - 1] > maxStepUs ->
                        "device time step ${run.deviceTimeUs[i] - run.deviceTimeUs[i - 1]} us exceeds ${GAP_TOLERANCE_FACTOR}x the nominal period"
                    (DataQualityFlag.TEST_SIGNAL in run.flags[i]) != (DataQualityFlag.TEST_SIGNAL in run.flags[i - 1]) ->
                        "internal test signal switched"
                    else -> null
                }
                if (breakReason != null) {
                    close(i, breakReason)
                    startReason = breakReason
                }
            }
            if (start < 0) start = i
        }
        close(run.size, "run end")
        return out
    }

    private fun build(
        id: String, segment: RecordingSegment, runIndex: Int, run: EcgRun, from: Int, to: Int,
        startReason: String, endReason: String, nominal: Double?
    ): AssembledEcgSession {
        val n = to - from
        val times = run.deviceTimeUs.copyOfRange(from, to)
        val measured = measuredRateHz(times)
        val flags = (from until to).flatMapTo(LinkedHashSet()) { run.flags[it] }
        return AssembledEcgSession(
            sessionId = id,
            segmentIndex = segment.index,
            runIndex = runIndex,
            source = segment.source,
            deviceId = segment.deviceId,
            nominalSamplingRateHz = nominal,
            measuredSamplingRateHz = measured,
            firstSampleIndex = run.sampleIndex[from],
            ecgCounts = run.ecgCounts.copyOfRange(from, to),
            deviceTimeUs = times,
            qualityFlags = flags,
            startReason = startReason,
            endReason = endReason,
            eligibility = eligibility(segment.source, nominal, measured, n, flags)
        )
    }

    /** The reasons a session would be refused by the Python input contract (empty = eligible). */
    fun eligibility(
        source: SensorSourceKind,
        nominalRateHz: Double?,
        measuredRateHz: Double?,
        sampleCount: Int,
        flags: Set<DataQualityFlag>
    ): SessionEligibility {
        val reasons = ArrayList<String>()
        when (source) {
            SensorSourceKind.SIMULATED ->
                reasons += "simulated data is never processed for inference"
            SensorSourceKind.BLE_DEVICE ->
                reasons += "AIMH device ECG path is not validated (device runs at 125 Hz, where the R-peak " +
                    "detector is not validated; no resampling is applied)"
        }
        if (DataQualityFlag.SIMULATED in flags && source != SensorSourceKind.SIMULATED) {
            reasons += "simulated flag on non-simulated source: provenance inconsistent"
        }
        if (DataQualityFlag.TEST_SIGNAL in flags) {
            reasons += "ADS1292R internal test signal, not electrodes"
        }
        if (nominalRateHz == null) {
            reasons += "sampling rate unknown (no DEVICE_INFO)"
        } else if (SUPPORTED_SAMPLING_RATES_HZ.none { kotlin.math.abs(it - nominalRateHz) <= 1e-9 }) {
            reasons += "sampling rate ${hz(nominalRateHz)} Hz is not supported (validated: 256 Hz); nothing is resampled"
        }
        if (nominalRateHz != null && measuredRateHz != null &&
            kotlin.math.abs(measuredRateHz - nominalRateHz) > TIMESTAMP_RATE_TOLERANCE * nominalRateHz
        ) {
            reasons += "device timestamps imply ${String.format(java.util.Locale.ROOT, "%.3f", measuredRateHz)} Hz but ${hz(nominalRateHz)} Hz is declared"
        }
        val tooShort = nominalRateHz == null || sampleCount < WINDOW_SECONDS * nominalRateHz
        return SessionEligibility(reasons.isEmpty(), reasons, tooShort)
    }

    /** Rate implied by the first and last device times; null for fewer than two samples. */
    fun measuredRateHz(deviceTimeUs: LongArray): Double? {
        val n = deviceTimeUs.size
        return if (n > 1) (n - 1) * 1_000_000.0 / (deviceTimeUs[n - 1] - deviceTimeUs[0]) else null
    }

    /** "125" rather than "125.000", matching the Python contract's messages. */
    private fun hz(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
}
