package com.mindful.app.data.recording

import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorSourceKind

/**
 * A gap-free stretch of raw GSR from one run: sample indices are consecutive,
 * so index k is [firstSampleIndex] + k. Device times are exact per sample
 * (protocol spec 4.3). Raw ADS1115 counts; never skin conductance.
 */
class AssembledGsrSeries(
    val seriesId: String,
    val segmentIndex: Int,
    val runIndex: Int,
    val source: SensorSourceKind,
    val deviceId: String,
    /** The segment's DEVICE_INFO; null when it never arrived, and then no rate or conversion is known. */
    val deviceInfo: SensorDeviceInfo?,
    val firstSampleIndex: Long,
    val deviceTimeUs: LongArray,
    val rawCounts: IntArray,
    val qualityFlags: Set<DataQualityFlag>
) {
    val size: Int get() = rawCounts.size
    val measuredSamplingRateHz: Double? get() = GsrSeriesAssembler.measuredRateHz(deviceTimeUs)
}

/**
 * Cuts each GSR run of a recording into gap-free series, splitting wherever
 * the device's sample index jumps. Nothing is filled in, resampled or dropped:
 * every stored GSR sample is in exactly one series.
 */
object GsrSeriesAssembler {

    fun assemble(recording: Recording): List<AssembledGsrSeries> = buildList {
        for (segment in recording.segments) {
            segment.gsrRuns.forEachIndexed { r, run ->
                var start = 0
                var k = 0
                for (i in 1..run.size) {
                    if (i == run.size || run.sampleIndex[i] != run.sampleIndex[i - 1] + 1) {
                        add(
                            AssembledGsrSeries(
                                seriesId = "${recording.recordingId}/seg${segment.index}/gsr$r/s${k++}",
                                segmentIndex = segment.index,
                                runIndex = r,
                                source = segment.source,
                                deviceId = segment.deviceId,
                                deviceInfo = segment.deviceInfo,
                                firstSampleIndex = run.sampleIndex[start],
                                deviceTimeUs = run.deviceTimeUs.copyOfRange(start, i),
                                rawCounts = run.rawCounts.copyOfRange(start, i),
                                qualityFlags = run.qualityFlags
                            )
                        )
                        start = i
                    }
                }
            }
        }
    }

    /** Mean rate over the series from device times; null for one sample or a zero time span. */
    fun measuredRateHz(deviceTimeUs: LongArray): Double? {
        val n = deviceTimeUs.size
        val span = if (n > 1) deviceTimeUs[n - 1] - deviceTimeUs[0] else 0L
        return if (n > 1 && span > 0) (n - 1) * 1_000_000.0 / span else null
    }
}
