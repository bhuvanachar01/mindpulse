package com.mindful.app.inference

import com.mindful.app.data.recording.export.StrictJson
import kotlin.math.abs
import kotlin.math.round

/**
 * Heart rate from one ECG window: the Elgendi R-peak detector and the project's
 * ectopic-beat rule (D-2026-10-25-ECTOPIC), ported from the Python reference code
 * `mindpulse_signal/rpeaks.py` and `hrv.py` and checked against them by golden vectors.
 *
 * A window's heart rate is reported only when its RR intervals pass the rule:
 * at most 20 % flagged, at least 30 valid successive pairs. Otherwise the
 * result says why, and no number is invented.
 */
class EcgHeartRate private constructor(
    val rateHz: Double,
    private val qrsBand: EcgWindowPreprocessor,
    private val refineBand: EcgWindowPreprocessor,
    private val qrsWindow: Int,
    private val beatWindow: Int,
    private val beta: Double,
    private val refineHalf: Int,
    private val refractory: Double,
    private val plausible: ClosedFloatingPointRange<Double>,
    private val deviationFraction: Double,
    private val neighbours: Int,
    private val maxFlagged: Double,
    private val minPairs: Int
) {
    data class Result(
        val peaks: IntArray,
        val flagged: BooleanArray,
        val accepted: Boolean,
        val heartRateBpm: Double?,
        val rejection: String?
    )

    fun rPeaks(ecg: DoubleArray): IntArray {
        val x = qrsBand.filter(ecg)
        val y = DoubleArray(x.size) { x[it] * x[it] }
        val maQrs = movingAverage(y, qrsWindow)
        val maBeat = movingAverage(y, beatWindow)
        val offset = beta * y.average()
        val cands = ArrayList<Int>()
        var i = 0
        while (i < y.size) {
            if (maQrs[i] > maBeat[i] + offset) {
                val s = i
                while (i < y.size && maQrs[i] > maBeat[i] + offset) i++
                if (i - s >= qrsWindow) {
                    var best = s
                    for (k in s until i) if (abs(x[k]) > abs(x[best])) best = k
                    cands.add(best)
                }
            } else {
                i++
            }
        }
        val ref = refineBand.filter(ecg)
        val refined = cands.map { c ->
            val lo = maxOf(c - refineHalf, 0)
            val hi = minOf(c + refineHalf + 1, ref.size)
            var best = lo
            for (k in lo until hi) if (abs(ref[k]) > abs(ref[best])) best = k
            best
        }.distinct().sorted()
        val keep = ArrayList<Int>()
        for (p in refined) {
            if (keep.isNotEmpty() && p - keep.last() < refractory) {
                if (abs(ref[p]) > abs(ref[keep.last()])) keep[keep.size - 1] = p
            } else {
                keep.add(p)
            }
        }
        return keep.toIntArray()
    }

    fun analyse(ecg: DoubleArray): Result {
        val peaks = rPeaks(ecg)
        if (peaks.size < 3) return Result(peaks, BooleanArray(0), false, null, "fewer than 3 R-peaks")
        val rr = DoubleArray(peaks.size - 1) { (peaks[it + 1] - peaks[it]) / rateHz }
        val flagged = flag(rr)
        val n = rr.size
        val nFlagged = flagged.count { it }
        var pairs = 0
        for (k in 0 until n - 1) if (!flagged[k] && !flagged[k + 1]) pairs++
        val reasons = ArrayList<String>()
        if (nFlagged.toDouble() / n > maxFlagged) reasons.add("more than ${(maxFlagged * 100).toInt()} % of intervals flagged")
        if (pairs < minPairs) reasons.add("fewer than $minPairs valid successive intervals")
        if (reasons.isNotEmpty()) return Result(peaks, flagged, false, null, reasons.joinToString("; "))
        val nn = rr.filterIndexed { k, _ -> !flagged[k] }
        return Result(peaks, flagged, true, 60.0 / nn.average(), null)
    }

    private fun flag(rr: DoubleArray): BooleanArray {
        val bad = BooleanArray(rr.size) { rr[it] !in plausible || !rr[it].isFinite() }
        val out = bad.copyOf()
        for (k in rr.indices) {
            if (bad[k]) continue
            val neigh = ArrayList<Double>()
            for (j in maxOf(k - neighbours, 0) until minOf(k + neighbours + 1, rr.size)) {
                if (j != k && rr[j] in plausible) neigh.add(rr[j])
            }
            if (neigh.size >= 2) {
                neigh.sort()
                val m = neigh.size / 2
                val med = if (neigh.size % 2 == 1) neigh[m] else (neigh[m - 1] + neigh[m]) / 2
                if (abs(rr[k] - med) > deviationFraction * med) out[k] = true
            }
        }
        return out
    }

    companion object {
        const val FORMAT = "aimh.rpeak-elgendi.v1"

        /** numpy.convolve(x, ones(n) / n, mode="same"). */
        internal fun movingAverage(x: DoubleArray, n: Int): DoubleArray {
            val w = maxOf(n, 1)
            val shift = (w - 1) / 2
            val prefix = DoubleArray(x.size + 1)
            for (i in x.indices) prefix[i + 1] = prefix[i] + x[i]
            return DoubleArray(x.size) { i ->
                val hi = minOf(i + shift, x.size - 1)
                val lo = maxOf(i + shift - w + 1, 0)
                (prefix[hi + 1] - prefix[lo]) / w
            }
        }

        fun load(specJson: String): EcgHeartRate {
            val root = StrictJson.parse(specJson) as? Map<*, *> ?: error("R-peak spec is not a JSON object")
            require(root["format"] == FORMAT) { "unsupported R-peak spec ${root["format"]}" }
            fun num(m: Map<*, *>, k: String): Double = (m[k] as Number).toDouble()
            fun filter(key: String): EcgWindowPreprocessor {
                val b = root[key] as Map<*, *>
                fun matrix(k: String) = (b[k] as List<*>).map { row -> (row as List<*>).map { (it as Number).toDouble() }.toDoubleArray() }.toTypedArray()
                return EcgWindowPreprocessor(matrix("sos"), matrix("zi"), (b["padlen"] as Number).toInt(), clip = 1e9)
            }
            val hrv = root["hrv"] as Map<*, *>
            val pl = (hrv["plausible_rr_s"] as List<*>).map { (it as Number).toDouble() }
            return EcgHeartRate(
                rateHz = num(root, "rate_hz"),
                qrsBand = filter("qrs_band"),
                refineBand = filter("refine_band"),
                qrsWindow = num(root, "qrs_window_samples").toInt(),
                beatWindow = num(root, "beat_window_samples").toInt(),
                beta = num(root, "beta"),
                refineHalf = num(root, "refine_half_window_samples").toInt(),
                refractory = round(num(root, "refractory_samples") * 1e9) / 1e9,
                plausible = pl[0]..pl[1],
                deviationFraction = num(hrv, "local_deviation_fraction"),
                neighbours = num(hrv, "neighbours_each_side").toInt(),
                maxFlagged = num(hrv, "max_flagged_fraction"),
                minPairs = num(hrv, "min_valid_pairs").toInt()
            )
        }
    }
}
