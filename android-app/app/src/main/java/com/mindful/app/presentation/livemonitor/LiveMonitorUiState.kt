package com.mindful.app.presentation.livemonitor

import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SensorSourceKind

/**
 * What the live monitor can show at any moment.
 */
sealed interface LiveMonitorUiState {

    /** Nothing has been observed yet. */
    data object Loading : LiveMonitorUiState

    /** The sensor link as it is now. Every value comes from decoded device packets, or is absent. */
    data class Content(val live: LiveSensorUiModel) : LiveMonitorUiState
}

data class LiveSensorUiModel(
    val source: SensorSourceKind,
    val linkState: DeviceLinkState,
    val ecg: EcgPanelUi,
    val gsr: GsrPanelUi,
    val recording: RecordingSummary,
    val firmwareVersion: String?,
    /** The on-phone model's estimate and heart rate for the live ECG. */
    val analysis: com.mindful.app.domain.model.LiveAnalysisState = com.mindful.app.domain.model.LiveAnalysisState()
) {
    val connected: Boolean get() = linkState is DeviceLinkState.Connected
    val simulated: Boolean get() = source == SensorSourceKind.SIMULATED
}

data class EcgPanelUi(
    val trace: EcgTrace,
    /** Seconds the trace spans at the nominal rate. */
    val viewSeconds: Double,
    /** From DEVICE_INFO; null until the device has reported it. */
    val nominalRateHz: Double?,
    val freshness: SignalFreshness,
    val testSignal: Boolean,
    /** Cumulative for this link, from the app's stream checks. */
    val lostSamplesTotal: Long,
    val invalidSamplesTotal: Long,
    /** From the device's STATUS; null until the first STATUS. */
    val deviceBadFrames: Long?,
    val deviceMissedFrames: Long?,
    val drdyTimeout: Boolean,
    val flags: Set<DataQualityFlag>
) {
    /** The signal-quality verdict, worst first. */
    val issues: List<EcgIssue>
        get() = buildList {
            if (freshness is SignalFreshness.Stale) add(EcgIssue.STALE)
            if (drdyTimeout) add(EcgIssue.NO_DATA_READY)
            if (testSignal) add(EcgIssue.TEST_SIGNAL)
            if (trace.lostInView > 0) add(EcgIssue.SAMPLES_LOST_IN_VIEW)
            if (trace.invalidInView > 0) add(EcgIssue.INVALID_IN_VIEW)
            if ((deviceBadFrames ?: 0) > 0) add(EcgIssue.DEVICE_BAD_FRAMES)
        }
}

enum class EcgIssue { STALE, NO_DATA_READY, TEST_SIGNAL, SAMPLES_LOST_IN_VIEW, INVALID_IN_VIEW, DEVICE_BAD_FRAMES }

data class GsrPanelUi(
    val latestRawCounts: Int?,
    /** Voltage at the ADS1115 input; null when DEVICE_INFO has not given the range. */
    val latestMillivolts: Double?,
    /** One point per batch (about 0.1 s): mV when [trendInMillivolts], raw counts otherwise. */
    val trend: List<Double?>,
    val trendInMillivolts: Boolean,
    val freshness: SignalFreshness,
    val nominalRateHz: Int?,
    val lostSamplesTotal: Long,
    val deviceTimeouts: Long?
)
