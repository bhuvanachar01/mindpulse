package com.mindful.app.data.monitoring

import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.BiometricSnapshot
import com.mindful.app.domain.model.CurrentMonitoringSnapshot
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceConnectionState
import com.mindful.app.domain.model.DeviceConnectionStatus
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgWaveform
import com.mindful.app.domain.model.LiveAnalysisState
import com.mindful.app.domain.model.LiveAnalysisUnavailable
import com.mindful.app.domain.model.MonitoringDataOrigin
import com.mindful.app.domain.model.MonitoringHistoryItem
import com.mindful.app.domain.model.PersistentStressAlert
import com.mindful.app.domain.model.RecordingAnalysis
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StressAssessment
import com.mindful.app.domain.model.StressCategory
import com.mindful.app.domain.model.WellnessRecommendation
import com.mindful.app.domain.repository.DeviceLinkRepository
import com.mindful.app.domain.repository.LiveAnalysisRepository
import com.mindful.app.domain.repository.MonitoringRepository
import com.mindful.app.domain.repository.RecordingAnalysisRepository
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The monitoring screens' data, from the real sources only: the device link (or the
 * in-app simulator, labelled as such), the on-phone model's live output, and the model
 * run over saved recordings. Values the hardware does not measure stay null.
 */
@Singleton
class DeviceMonitoringRepository @Inject constructor(
    private val deviceLink: DeviceLinkRepository,
    private val live: LiveAnalysisRepository,
    private val recordings: RecordingAnalysisRepository,
    private val clock: WallClock,
    @ApplicationScope scope: CoroutineScope
) : MonitoringRepository {

    private class Preview(val samples: List<Float>, val atMillis: Long?)
    private class Gsr(val rawCounts: Int, val atMillis: Long)

    private val preview = MutableStateFlow(Preview(emptyList(), null))
    private val gsr = MutableStateFlow<Gsr?>(null)
    private val ring = FloatArray(PREVIEW_SAMPLES)
    private var ringCount = 0
    private var ringHead = 0

    init {
        scope.launch {
            deviceLink.source.collect {
                synchronized(ring) {
                    ringCount = 0
                    ringHead = 0
                }
                preview.value = Preview(emptyList(), null)
                gsr.value = null
            }
        }
        scope.launch {
            deviceLink.ecgBatches.collect { batch ->
                val samples = synchronized(ring) {
                    for (i in batch.ecgCounts.indices) {
                        if (!batch.isValid(i)) continue
                        ring[ringHead] = batch.ecgCounts[i].toFloat()
                        ringHead = (ringHead + 1) % PREVIEW_SAMPLES
                        if (ringCount < PREVIEW_SAMPLES) ringCount++
                    }
                    List(ringCount) { ring[(ringHead - ringCount + it + PREVIEW_SAMPLES) % PREVIEW_SAMPLES] }
                }
                preview.value = Preview(samples, clock.nowMillis())
            }
        }
        scope.launch {
            deviceLink.gsrBatches.collect { batch ->
                if (DataQualityFlag.TEST_SIGNAL !in batch.qualityFlags) batch.rawCounts.lastOrNull()?.let { gsr.value = Gsr(it, clock.nowMillis()) }
            }
        }
    }

    private val ticker: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(TICK_MILLIS)
        }
    }

    override fun observeCurrentMonitoring(): Flow<CurrentMonitoringSnapshot> = combine(
        combine(deviceLink.source, deviceLink.linkState, deviceLink.deviceInfo, ::Triple),
        live.state,
        combine(preview, gsr, ::Pair),
        recordings.analyses,
        ticker
    ) { (source, link, info), analysis, (ecg, latestGsr), analysed, _ ->
        snapshot(source, link, info, analysis, ecg, latestGsr, analysed, clock.nowMillis())
    }

    override fun observeMonitoringHistory(): Flow<List<MonitoringHistoryItem>> =
        recordings.analyses.map { historyByDay(it) }

    private fun snapshot(
        source: SensorSourceKind,
        link: DeviceLinkState,
        info: SensorDeviceInfo?,
        a: LiveAnalysisState,
        ecg: Preview,
        latestGsr: Gsr?,
        analysed: List<RecordingAnalysis>,
        now: Long
    ): CurrentMonitoringSnapshot {
        val receiving = ecg.atMillis != null && now - ecg.atMillis <= STALE_MILLIS
        val origin = when {
            !receiving && a.latestStress == null -> MonitoringDataOrigin.NO_DATA
            source == SensorSourceKind.SIMULATED -> MonitoringDataOrigin.SIMULATOR
            else -> MonitoringDataOrigin.DEVICE
        }
        val hr = a.latestHeartRate?.takeIf { now - it.windowEndWallMillis <= HEART_RATE_FRESH_MILLIS }
        val gsrMv = latestGsr?.takeIf { now - it.atMillis <= STALE_MILLIS }?.let { g -> info?.gsrCountsToMillivolts(g.rawCounts) }
        val model = a.model
        val est = a.latestStress?.takeIf { now - it.windowEndWallMillis <= STRESS_FRESH_MILLIS }
        val assessment = if (est != null && model != null) {
            val category = StressCategory.of(est.probability, model.threshold)
            StressAssessment(
                score = est.score,
                category = category,
                displayLabel = LABELS.getValue(category),
                dataOrigin = if (est.source == SensorSourceKind.SIMULATED) MonitoringDataOrigin.SIMULATOR else MonitoringDataOrigin.DEVICE,
                windowEndEpochMillis = est.windowEndWallMillis,
                modelNote = model.notValidated +
                    if (est.source == SensorSourceKind.SIMULATED) " This estimate is of the in-app simulator's synthetic signal, not a person." else ""
            )
        } else null
        val status = when {
            a.unavailable == LiveAnalysisUnavailable.MODEL_UNAVAILABLE -> "The on-phone model could not be loaded (${a.modelError ?: "unknown error"})."
            a.unavailable == LiveAnalysisUnavailable.TEST_SIGNAL -> "The ADS1292R internal test signal is on. It is not human ECG, so the model is not applied."
            a.unavailable == LiveAnalysisUnavailable.UNSUPPORTED_RATE -> "The device's ECG rate is not 125 Hz, so the model cannot be applied."
            a.unavailable == LiveAnalysisUnavailable.NO_ECG_STREAM || !receiving && est == null ->
                "No ECG stream. Connect the AIMH board or the simulator and start ECG on Device Connection."
            a.unavailable == LiveAnalysisUnavailable.WARMING_UP ->
                "Collecting 60 s of uninterrupted ECG: ${a.contiguousSeconds.toInt().coerceAtMost(60)} of 60 s."
            est != null -> "Estimate for the 60 s ending ${timeOfDay(est.windowEndWallMillis)}; updated every 30 s."
            else -> "Waiting for the next estimate."
        }
        val name = when (link) {
            is DeviceLinkState.Connected -> link.device.name
            is DeviceLinkState.Connecting -> link.device.name
            is DeviceLinkState.Reconnecting -> link.device.name
            else -> if (source == SensorSourceKind.SIMULATED) "In-app simulator" else "AIMH board"
        }
        val state = when (link) {
            is DeviceLinkState.Connected -> DeviceConnectionState.CONNECTED
            is DeviceLinkState.Connecting, is DeviceLinkState.Reconnecting -> DeviceConnectionState.CONNECTING
            else -> DeviceConnectionState.NOT_CONNECTED
        }
        return CurrentMonitoringSnapshot(
            biometricSnapshot = BiometricSnapshot(
                heartRateBpm = hr?.bpm?.roundToInt(),
                spo2Percentage = null,
                respirationRatePerMinute = null,
                gsrMillivolts = gsrMv,
                capturedAtEpochMillis = ecg.atMillis,
                dataOrigin = origin
            ),
            ecgWaveform = EcgWaveform(ecg.samples, ECG_RATE_HZ, ecg.atMillis, origin),
            stressAssessment = assessment,
            stressStatus = status,
            deviceConnectionStatus = DeviceConnectionStatus(
                deviceName = name,
                state = state,
                lastUpdatedEpochMillis = now,
                sourceLabel = if (source == SensorSourceKind.SIMULATED) "In-app simulator: synthetic signals, not a person" else "AIMH board over Bluetooth",
                dataOrigin = origin
            ),
            wellnessRecommendations = GUIDANCE,
            persistentStressAlert = alert(historyByDay(analysed), model?.threshold ?: 0.5),
            dataOrigin = origin
        )
    }

    internal companion object {
        const val PREVIEW_SAMPLES = 625
        const val ECG_RATE_HZ = 125
        const val TICK_MILLIS = 1_000L
        const val STALE_MILLIS = 3_000L
        const val HEART_RATE_FRESH_MILLIS = 30_000L
        const val STRESS_FRESH_MILLIS = 90_000L
        const val ALERT_MIN_DAYS = 3
        private fun timeOfDay(millis: Long): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
        private fun dayLabel(millis: Long): String = SimpleDateFormat("MMM dd", Locale.getDefault()).format(Date(millis))

        val LABELS = mapOf(
            StressCategory.RELAXED to "Relaxed",
            StressCategory.NORMAL to "All good",
            StressCategory.STRESS to "Elevated",
            StressCategory.HIGHLY_STRESSED to "Out of range"
        )

        /** General guidance, the same for everyone; never derived from the user's data. */
        val GUIDANCE = listOf(
            WellnessRecommendation("paced-breathing", "Slow breathing",
                "A few minutes of slow, relaxed breathing (for example, in for 4 s, out for 6 s) can help you settle.", MonitoringDataOrigin.NO_DATA),
            WellnessRecommendation("short-break", "Short break",
                "Step away from the task for a few minutes, drink some water, and check how you feel.", MonitoringDataOrigin.NO_DATA),
            WellnessRecommendation("talk", "Talk to someone",
                "If you often feel stressed, talk to someone you trust or a counsellor. This app cannot assess your wellbeing.", MonitoringDataOrigin.NO_DATA)
        )

        /** One item per recording day, newest first; scores weighted by scored windows. */
        fun historyByDay(analyses: List<RecordingAnalysis>, zone: ZoneId = ZoneId.systemDefault()): List<MonitoringHistoryItem> =
            analyses.filter { it.windowsScored > 0 && it.meanProbability != null }
                .groupBy { Instant.ofEpochMilli(it.startedAtWallMillis).atZone(zone).toLocalDate() }
                .map { (day, list) -> dayItem(day, list, zone) }
                .sortedByDescending { it.dayStartEpochMillis }

        private fun dayItem(day: LocalDate, list: List<RecordingAnalysis>, zone: ZoneId): MonitoringHistoryItem {
            val windows = list.sumOf { it.windowsScored }
            val meanP = list.sumOf { it.meanProbability!! * it.windowsScored } / windows
            val hrWindows = list.sumOf { it.heartRateWindows }
            val meanHr = if (hrWindows > 0) list.filter { it.meanHeartRateBpm != null }.sumOf { it.meanHeartRateBpm!! * it.heartRateWindows } / hrWindows else null
            val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            return MonitoringHistoryItem(
                id = day.toString(),
                dateLabel = dayLabel(start),
                averageStressScore = (meanP * 100).roundToInt().coerceIn(0, 100),
                stressCategory = StressCategory.of(meanP, 0.5),
                averageHeartRateBpm = meanHr?.roundToInt(),
                dataOrigin = if (list.any { it.includesNonHumanData }) MonitoringDataOrigin.SIMULATOR else MonitoringDataOrigin.DEVICE,
                dayStartEpochMillis = start,
                recordings = list.size,
                windowsScored = windows
            )
        }

        /** Active when the most recent human-data recording days, one after another, all averaged at or above the threshold. */
        fun alert(days: List<MonitoringHistoryItem>, threshold: Double): PersistentStressAlert {
            val human = days.filter { it.dataOrigin == MonitoringDataOrigin.DEVICE }
            var run = 0
            var prev: Long? = null
            for (d in human) {
                val consecutive = prev == null || prev - d.dayStartEpochMillis in 23 * 3_600_000L..25 * 3_600_000L
                if (!consecutive || d.averageStressScore < (threshold * 100).roundToInt()) break
                run++
                prev = d.dayStartEpochMillis
            }
            return PersistentStressAlert(
                isActive = run >= ALERT_MIN_DAYS,
                consecutiveHighStressDays = run,
                title = "Repeated stress-task-like days",
                message = "On $run recording days in a row, the on-phone model scored your ECG, on average, like the stress-task " +
                    "condition it was trained on. This is a research estimate, not a diagnosis. If you have been feeling stressed, " +
                    "consider a break, and talk to someone you trust or a counsellor.",
                dataOrigin = MonitoringDataOrigin.DEVICE
            )
        }
    }
}
