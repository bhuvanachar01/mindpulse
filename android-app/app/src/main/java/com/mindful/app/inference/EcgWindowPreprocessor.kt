package com.mindful.app.inference

import kotlin.math.abs

/**
 * Prepares one 60 s window of raw ECG for the CNN-BiLSTM, exactly as the model's
 * reference implementation does (the Python export script):
 *
 * 1. zero-phase Butterworth band-pass 0.5-40 Hz: scipy `sosfiltfilt` with odd
 *    padding of [padLength] samples and steady-state initial conditions [zi];
 * 2. robust z-score `(x - median) / (1.4826 * MAD)`, clipped to +/-[clip].
 *
 * Filtering happens in double precision; the result is float, like the model input.
 * A window whose MAD is below 1e-9 (a flat line) is refused with null.
 */
class EcgWindowPreprocessor(
    private val sos: Array<DoubleArray>,
    private val zi: Array<DoubleArray>,
    private val padLength: Int,
    private val clip: Double
) {
    init {
        require(sos.isNotEmpty() && sos.all { it.size == 6 }) { "sos must be n x 6" }
        require(zi.size == sos.size && zi.all { it.size == 2 }) { "zi must be n x 2" }
    }

    fun filter(raw: DoubleArray): DoubleArray {
        require(raw.size > padLength) { "window of ${raw.size} samples is shorter than the padding $padLength" }
        val n = raw.size
        val ext = DoubleArray(n + 2 * padLength)
        val first = raw[0]
        val last = raw[n - 1]
        for (k in 0 until padLength) {
            ext[k] = 2 * first - raw[padLength - k]
            ext[padLength + n + k] = 2 * last - raw[n - 2 - k]
        }
        raw.copyInto(ext, padLength)
        val forward = sosFilter(ext)
        forward.reverse()
        val backward = sosFilter(forward)
        backward.reverse()
        return backward.copyOfRange(padLength, padLength + n)
    }

    /** Filtered, normalised window, or null if the window is flat. */
    fun prepare(raw: DoubleArray): FloatArray? {
        val y = filter(raw)
        val med = median(y.copyOf())
        val dev = DoubleArray(y.size) { abs(y[it] - med) }
        val mad = median(dev)
        if (mad < FLAT_MAD) return null
        val scale = 1.4826 * mad
        return FloatArray(y.size) { (((y[it] - med) / scale).coerceIn(-clip, clip)).toFloat() }
    }

    /** Cascaded direct-form II transposed sections, initial state zi scaled by the first input sample. */
    private fun sosFilter(x: DoubleArray): DoubleArray {
        val y = x.copyOf()
        val x0 = x[0]
        for (s in sos.indices) {
            val b0 = sos[s][0]
            val b1 = sos[s][1]
            val b2 = sos[s][2]
            val a1 = sos[s][4] / sos[s][3]
            val a2 = sos[s][5] / sos[s][3]
            var z0 = zi[s][0] * x0
            var z1 = zi[s][1] * x0
            for (i in y.indices) {
                val xi = y[i]
                val yi = b0 * xi + z0
                z0 = b1 * xi - a1 * yi + z1
                z1 = b2 * xi - a2 * yi
                y[i] = yi
            }
        }
        return y
    }

    private companion object {
        const val FLAT_MAD = 1e-9

        /** Median of [v]; sorts [v] in place. Even length: mean of the two middle values (numpy's rule). */
        fun median(v: DoubleArray): Double {
            v.sort()
            val m = v.size / 2
            return if (v.size % 2 == 1) v[m] else (v[m - 1] + v[m]) / 2
        }
    }
}
