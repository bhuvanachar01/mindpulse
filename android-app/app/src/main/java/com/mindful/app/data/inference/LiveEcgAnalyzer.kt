package com.mindful.app.data.inference

import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.HeartRateReading
import com.mindful.app.domain.model.LiveAnalysisState
import com.mindful.app.domain.model.LiveAnalysisUnavailable
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StressEstimate
import com.mindful.app.domain.repository.DeviceLinkRepository
import com.mindful.app.domain.repository.LiveAnalysisRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Keeps the latest uninterrupted run of valid ECG samples. A run ends at a change of
 * source or link segment, a jump in the device's sample index (lost or dropped
 * samples), or an invalid sample; a window is never stitched across any of these.
 */
internal class ContiguousEcgWindow(private val capacity: Int) {
    private val ring = DoubleArray(capacity)
    private var head = 0
    private var source: SensorSourceKind? = null
    private var segment = Int.MIN_VALUE
    private var nextIndex: Long? = null

    /** Valid samples since the run began (may exceed [capacity]). */
    var contiguous = 0L
        private set

    fun reset() {
        contiguous = 0
        nextIndex = null
    }

    fun append(batch: EcgSampleBatch) {
        if (batch.source != source || batch.segment != segment || (nextIndex != null && batch.firstSampleIndex != nextIndex)) {
            contiguous = 0
        }
        source = batch.source
        segment = batch.segment
        for (i in batch.ecgCounts.indices) {
            if (!batch.isValid(i)) {
                contiguous = 0
                continue
            }
            ring[head] = batch.ecgCounts[i].toDouble()
            head = (head + 1) % capacity
            contiguous++
        }
        nextIndex = batch.firstSampleIndex + batch.ecgCounts.size
    }

    /** The last [capacity] samples, oldest first. Only meaningful when [contiguous] >= [capacity]. */
    fun latest(): DoubleArray = DoubleArray(capacity) { ring[(head + it) % capacity] }
}

/**
 * Runs the on-phone CNN-BiLSTM and heart-rate detector on the live ECG stream:
 * a stress-condition estimate every 30 s and a heart rate every 5 s, each over the
 * last 60 s of uninterrupted valid ECG. Nothing is produced for the internal test
 * signal, at a rate other than 125 Hz, or before 60 s of clean signal exist.
 *
 * Reads the display stream ([DeviceLinkRepository.ecgBatches]); recording is unaffected.
 */
@Singleton
class LiveEcgAnalyzer internal constructor(
    private val deviceLink: DeviceLinkRepository,
    private val provider: EcgAnalyzerProvider,
    private val clock: WallClock,
    private val scope: CoroutineScope,
    private val workDispatcher: CoroutineDispatcher
) : LiveAnalysisRepository {

    @Inject
    constructor(
        deviceLink: DeviceLinkRepository,
        provider: EcgAnalyzerProvider,
        clock: WallClock,
        @ApplicationScope scope: CoroutineScope
    ) : this(deviceLink, provider, clock, scope, Dispatchers.Default)

    private val _state = MutableStateFlow(LiveAnalysisState())
    override val state: StateFlow<LiveAnalysisState> = _state.asStateFlow()

    private class Job(val raw: DoubleArray, val endWall: Long, val source: SensorSourceKind, val generation: Long,
                      val stress: Boolean, val heartRate: Boolean)

    private sealed interface Event {
        data class Source(val kind: SensorSourceKind) : Event
        data class Batch(val batch: EcgSampleBatch) : Event
    }

    private val jobs = Channel<Job>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Volatile private var generation = 0L
    @Volatile private var lastBatchWall: Long? = null

    init {
        scope.launch { run() }
    }

    private suspend fun run() {
        val analyzers = try {
            provider.get()
        } catch (e: Exception) {
            _state.update { it.copy(unavailable = LiveAnalysisUnavailable.MODEL_UNAVAILABLE, modelError = e.message ?: e.toString()) }
            return
        }
        _state.update { it.copy(model = analyzers.info) }
        val window = ContiguousEcgWindow(analyzers.windowSamples)
        val stride = analyzers.strideSamples
        val hrStride = (HEART_RATE_EVERY_S * analyzers.rateHz).toLong()
        var sinceStress = stride.toLong()
        var sinceHr = hrStride

        scope.launch(workDispatcher) {
            for (job in jobs) analyse(job, analyzers)
        }
        scope.launch {
            while (true) {
                delay(STALE_CHECK_MILLIS)
                val last = lastBatchWall
                if (last != null && clock.nowMillis() - last > STALE_AFTER_MILLIS) {
                    _state.update {
                        if (it.unavailable == LiveAnalysisUnavailable.NO_ECG_STREAM) it
                        else it.copy(unavailable = LiveAnalysisUnavailable.NO_ECG_STREAM, contiguousSeconds = 0.0)
                    }
                }
            }
        }

        merge(deviceLink.source.map { Event.Source(it) }, deviceLink.ecgBatches.map { Event.Batch(it) }).collect { event ->
            when (event) {
                is Event.Source -> {
                    // A different source is a different signal: start again, keep nothing.
                    generation++
                    window.reset()
                    sinceStress = stride.toLong()
                    sinceHr = hrStride
                    lastBatchWall = null
                    _state.value = LiveAnalysisState(source = event.kind, model = analyzers.info)
                }
                is Event.Batch -> {
                    val batch = event.batch
                    val n = batch.ecgCounts.size
                    lastBatchWall = clock.nowMillis()
                    val rate = deviceLink.deviceInfo.value?.ecgNominalRateHz
                    when {
                        rate != null && abs(rate - analyzers.rateHz) > RATE_TOLERANCE_HZ -> {
                            window.reset()
                            _state.update { it.copy(source = batch.source, unavailable = LiveAnalysisUnavailable.UNSUPPORTED_RATE, contiguousSeconds = 0.0) }
                        }
                        DataQualityFlag.TEST_SIGNAL in batch.qualityFlags -> {
                            if (_state.value.unavailable != LiveAnalysisUnavailable.TEST_SIGNAL) generation++
                            window.reset()
                            sinceStress = stride.toLong()
                            sinceHr = hrStride
                            _state.update {
                                it.copy(source = batch.source, unavailable = LiveAnalysisUnavailable.TEST_SIGNAL, contiguousSeconds = 0.0,
                                        latestStress = null, latestHeartRate = null, heartRateRejection = null, recentStress = emptyList())
                            }
                        }
                        else -> {
                            window.append(batch)
                            val contiguousSeconds = window.contiguous / analyzers.rateHz
                            if (window.contiguous < analyzers.windowSamples) {
                                sinceStress = stride.toLong()
                                sinceHr = hrStride
                                _state.update {
                                    it.copy(source = batch.source, contiguousSeconds = contiguousSeconds,
                                            unavailable = if (it.latestStress == null || it.unavailable != null) LiveAnalysisUnavailable.WARMING_UP else null)
                                }
                            } else {
                                sinceStress += n
                                sinceHr += n
                                val doStress = sinceStress >= stride
                                val doHr = sinceHr >= hrStride
                                if (doStress || doHr) {
                                    val endWall = batch.firstSampleWallClockMillis + ((n - 1) * 1000.0 / analyzers.rateHz).toLong()
                                    jobs.trySend(Job(window.latest(), endWall, batch.source, generation, doStress, doHr))
                                    if (doStress) sinceStress = 0
                                    if (doHr) sinceHr = 0
                                }
                                _state.update { it.copy(source = batch.source, contiguousSeconds = contiguousSeconds) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun analyse(job: Job, analyzers: EcgAnalyzers) {
        val p = if (job.stress) analyzers.stressProbability(job.raw) else null
        val hr = if (job.heartRate) analyzers.heartRate(job.raw) else null
        _state.update { s ->
            if (job.generation != generation || s.unavailable == LiveAnalysisUnavailable.TEST_SIGNAL) return@update s
            var next = s
            if (p != null) {
                val estimate = StressEstimate(p, job.endWall, job.source)
                next = next.copy(latestStress = estimate, recentStress = (next.recentStress + estimate).takeLast(MAX_RECENT), unavailable = null)
            }
            if (hr != null) {
                val (bpm, why) = hr
                next = next.copy(
                    latestHeartRate = bpm?.let { HeartRateReading(it, job.endWall, job.source) } ?: next.latestHeartRate,
                    heartRateRejection = why
                )
            }
            next
        }
    }

    internal companion object {
        const val HEART_RATE_EVERY_S = 5.0
        const val STALE_AFTER_MILLIS = 5_000L
        const val STALE_CHECK_MILLIS = 1_000L
        const val RATE_TOLERANCE_HZ = 0.5

        /** One hour of estimates at one every 30 s. */
        const val MAX_RECENT = 120
    }
}
