package com.mindful.app.presentation.livemonitor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.core.flow.throttleLatest
import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.repository.DeviceLinkRepository
import com.mindful.app.domain.repository.SensorRecordingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Turns the decoded sensor stream into the live monitor's ECG and GSR panels.
 *
 * Every value shown comes from a device packet (or the in-app simulator, which
 * is labelled as such). When data is missing the panel says so; nothing is
 * filled in. Display only: the recorder is fed separately by the repository and
 * never sees these buffers or their throttle.
 */
@HiltViewModel
class LiveMonitorViewModel @Inject constructor(
    private val deviceLink: DeviceLinkRepository,
    recording: SensorRecordingRepository,
    analysis: com.mindful.app.domain.repository.LiveAnalysisRepository,
    private val clock: WallClock
) : ViewModel() {

    private val ecg = EcgRollingBuffer(ECG_VIEW_SAMPLES)
    private val gsr = GsrTrendBuffer(GSR_TREND_POINTS)
    private val ecgFlags = MutableStateFlow<Set<DataQualityFlag>>(emptySet())
    private val received = MutableStateFlow(0L)

    init {
        viewModelScope.launch {
            deviceLink.ecgBatches.collect { batch ->
                ecg.append(batch, clock.nowMillis())
                ecgFlags.value = batch.qualityFlags
                received.update { it + 1 }
            }
        }
        viewModelScope.launch {
            deviceLink.gsrBatches.collect { batch ->
                gsr.append(batch, deviceLink.deviceInfo.value, clock.nowMillis())
                received.update { it + 1 }
            }
        }
        // A different source is a different signal: never draw the two as one.
        viewModelScope.launch {
            deviceLink.source.collect {
                ecg.clear()
                gsr.clear()
                ecgFlags.value = emptySet()
                received.update { it + 1 }
            }
        }
    }

    /** Re-evaluates freshness while no packet arrives, so a stopped stream shows as stale. */
    private val ticker = flow {
        while (true) {
            emit(Unit)
            delay(FRESHNESS_TICK_MILLIS)
        }
    }

    val uiState: StateFlow<LiveMonitorUiState> = combine(
        combine(deviceLink.source, deviceLink.linkState, deviceLink.deviceInfo, ::Triple),
        combine(deviceLink.deviceStatus, deviceLink.streamStats, ecgFlags, ::Triple),
        combine(recording.summary, analysis.state, ::Pair),
        received,
        ticker
    ) { (source, link, info), (status, stats, flags), (rec, analysisState), _, _ ->
        val now = clock.nowMillis()
        val nominal = info?.ecgNominalRateHz
        LiveMonitorUiState.Content(
            LiveSensorUiModel(
                source = source,
                linkState = link,
                ecg = EcgPanelUi(
                    trace = ecg.snapshot(),
                    viewSeconds = ECG_VIEW_SAMPLES / (nominal ?: DEFAULT_ECG_RATE_HZ),
                    nominalRateHz = nominal,
                    freshness = SignalFreshness.of(ecg.lastReceiptMillis, now, STALE_AFTER_MILLIS),
                    testSignal = DataQualityFlag.TEST_SIGNAL in flags,
                    lostSamplesTotal = stats.ecgLostSamples,
                    invalidSamplesTotal = stats.ecgInvalidSamples,
                    deviceBadFrames = status?.ecgBadStatus,
                    deviceMissedFrames = status?.ecgMissed,
                    drdyTimeout = status?.drdyTimeout == true,
                    flags = flags
                ),
                gsr = GsrPanelUi(
                    latestRawCounts = gsr.latestRawCounts,
                    latestMillivolts = gsr.latestRawCounts?.let { raw -> info?.gsrCountsToMillivolts(raw) },
                    trend = gsr.trend(),
                    trendInMillivolts = info != null,
                    freshness = SignalFreshness.of(gsr.lastReceiptMillis, now, STALE_AFTER_MILLIS),
                    nominalRateHz = info?.gsrNominalRateHz,
                    lostSamplesTotal = stats.gsrLostSamples,
                    deviceTimeouts = status?.gsrTimeouts
                ),
                recording = rec,
                firmwareVersion = info?.firmwareVersion,
                analysis = analysisState
            )
        )
    }
        .throttleLatest(UI_REFRESH_MILLIS)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
            initialValue = LiveMonitorUiState.Loading
        )

    internal companion object {
        const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L

        /** About 20 screen updates a second; samples are not affected. */
        const val UI_REFRESH_MILLIS = 50L
        const val FRESHNESS_TICK_MILLIS = 500L

        /** ECG packets arrive every 80 ms, so 1.5 s without one means the stream has stopped or stalled. */
        const val STALE_AFTER_MILLIS = 1_500L

        /** 5 s at the nominal 125 Hz. */
        const val ECG_VIEW_SAMPLES = 625
        const val DEFAULT_ECG_RATE_HZ = 125.0

        /** 30 s of GSR at one point per 10-sample batch (about 0.1 s). */
        const val GSR_TREND_POINTS = 300
    }
}
