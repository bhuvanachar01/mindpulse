package com.mindful.app.presentation.livemonitor

import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.SensorDeviceInfo

/**
 * The newest ECG samples of the current stream segment, for display only.
 *
 * Lost samples are kept as breaks of the same length (up to the buffer size),
 * so the trace keeps its time axis; invalid samples are breaks too. A new
 * stream segment (after a reconnection or a restart) clears the buffer, so old
 * and new data are never drawn as if continuous. Nothing is interpolated.
 * Not thread-safe: use it from one coroutine.
 */
class EcgRollingBuffer(private val capacity: Int) {
    private val values = ArrayDeque<Int?>(capacity)
    private val kinds = ArrayDeque<Byte>(capacity)
    private val timing = ArrayDeque<Pair<Long, Long>>()   // (sample index, device time µs) per batch
    private var segment: Int? = null
    private var nextIndex: Long? = null

    /** Phone time the last batch arrived, or null if none since the last clear. */
    var lastReceiptMillis: Long? = null
        private set

    init {
        require(capacity > 0)
    }

    fun append(batch: EcgSampleBatch, receivedAtMillis: Long) {
        if (batch.segment != segment) {
            clear()
            segment = batch.segment
        }
        var skip = 0
        nextIndex?.let { expected ->
            val lost = batch.firstSampleIndex - expected
            if (lost > 0) repeat(lost.coerceAtMost(capacity.toLong()).toInt()) { push(null, LOST) }
            if (lost < 0) skip = (-lost).coerceAtMost(batch.ecgCounts.size.toLong()).toInt()  // overlap: shown already
        }
        for (i in skip until batch.ecgCounts.size) {
            if (batch.isValid(i)) push(batch.ecgCounts[i], VALID) else push(null, INVALID)
        }
        nextIndex = maxOf(nextIndex ?: Long.MIN_VALUE, batch.firstSampleIndex + batch.ecgCounts.size)
        timing.addLast(batch.firstSampleIndex to batch.firstSampleDeviceTimeUs)
        while (timing.size > 2 && timing.last().first - timing[1].first >= capacity) timing.removeFirst()
        lastReceiptMillis = receivedAtMillis
    }

    fun clear() {
        values.clear()
        kinds.clear()
        timing.clear()
        segment = null
        nextIndex = null
        lastReceiptMillis = null
    }

    fun snapshot(): EcgTrace = EcgTrace(
        samples = values.toList(),
        lostInView = kinds.count { it == LOST },
        invalidInView = kinds.count { it == INVALID },
        measuredRateHz = measuredRateHz()
    )

    /** Sample rate from the device's own timestamps over the buffer; null until 1 s is covered. */
    private fun measuredRateHz(): Double? {
        if (timing.size < 2) return null
        val (i0, t0) = timing.first()
        val (i1, t1) = timing.last()
        val dt = t1 - t0
        if (dt < 1_000_000L || i1 <= i0) return null
        return (i1 - i0) * 1_000_000.0 / dt
    }

    private fun push(value: Int?, kind: Byte) {
        values.addLast(value)
        kinds.addLast(kind)
        while (values.size > capacity) {
            values.removeFirst()
            kinds.removeFirst()
        }
    }

    private companion object {
        const val VALID: Byte = 0
        const val INVALID: Byte = 1
        const val LOST: Byte = 2
    }
}

/** What the ECG panel draws: null entries are breaks. */
data class EcgTrace(
    val samples: List<Int?> = emptyList(),
    val lostInView: Int = 0,
    val invalidInView: Int = 0,
    val measuredRateHz: Double? = null
)

/**
 * Recent GSR readings for display: the latest raw value and one averaged point
 * per received batch (about 0.1 s each). A gap in the GSR sample sequence is a
 * break; a new segment clears the buffer. The value is the voltage at the
 * ADS1115 input when DEVICE_INFO gives its range, otherwise raw counts; never
 * skin conductance, because the sensor's transfer function is unknown.
 */
class GsrTrendBuffer(private val capacity: Int) {
    private val points = ArrayDeque<Double?>(capacity)
    private var segment: Int? = null
    private var nextIndex: Long? = null
    private var inMillivolts: Boolean? = null

    var latestRawCounts: Int? = null
        private set
    var lastReceiptMillis: Long? = null
        private set

    init {
        require(capacity > 0)
    }

    fun append(batch: GsrSampleBatch, info: SensorDeviceInfo?, receivedAtMillis: Long) {
        if (batch.rawCounts.isEmpty()) return
        val millivolts = info != null
        if (batch.segment != segment || millivolts != inMillivolts) {
            clear()
            segment = batch.segment
            inMillivolts = millivolts
        }
        nextIndex?.let { if (batch.firstSampleIndex > it) push(null) }
        val mean = batch.rawCounts.average()
        push(if (info != null) mean * info.gsrFullScaleMillivolts / 32768.0 else mean)
        nextIndex = batch.firstSampleIndex + batch.rawCounts.size
        latestRawCounts = batch.rawCounts.last()
        lastReceiptMillis = receivedAtMillis
    }

    fun clear() {
        points.clear()
        segment = null
        nextIndex = null
        inMillivolts = null
        latestRawCounts = null
        lastReceiptMillis = null
    }

    fun trend(): List<Double?> = points.toList()

    private fun push(v: Double?) {
        points.addLast(v)
        while (points.size > capacity) points.removeFirst()
    }
}

/** How recent a signal's last packet is. */
sealed interface SignalFreshness {
    data object NoData : SignalFreshness
    data object Live : SignalFreshness
    data class Stale(val ageMillis: Long) : SignalFreshness

    companion object {
        fun of(lastReceiptMillis: Long?, nowMillis: Long, staleAfterMillis: Long): SignalFreshness = when {
            lastReceiptMillis == null -> NoData
            nowMillis - lastReceiptMillis > staleAfterMillis -> Stale(nowMillis - lastReceiptMillis)
            else -> Live
        }
    }
}
