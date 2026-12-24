package com.mindful.app.inference

import com.mindful.app.data.recording.export.StrictJson
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.tanh

/**
 * The Mindpulse MT-1 CNN-BiLSTM (single-lead ECG, 125 Hz, 60 s windows), run in plain Kotlin.
 *
 * Architecture, as trained in PyTorch (the Python reference code `mindpulse_train/nets.py`):
 * three Conv1d blocks (BatchNorm folded into the weights at export) with ReLU and
 * MaxPool, a one-layer bidirectional LSTM, mean + max pooling over time, and a
 * two-layer head with a sigmoid. Weights and the exact preprocessing come from the
 * exported spec and weight file; a golden-vector test checks the output against
 * PyTorch.
 *
 * Output: the probability that the window resembles the STRESS-protocol condition
 * the model was trained on. Not a measurement of psychological stress, and not
 * validated on AIMH device recordings.
 */
class CnnBiLstmEcgModel private constructor(val spec: Spec, weights: FloatArray) {

    class Spec(
        val modelId: String,
        val rateHz: Double,
        val samples: Int,
        val strideSeconds: Double,
        val channels: IntArray,
        val kernels: IntArray,
        val pools: IntArray,
        val hidden: Int,
        val headHidden: Int,
        val threshold: Double,
        val preprocessor: EcgWindowPreprocessor,
        val weightsSha256: String,
        val notValidated: String,
        internal val tensors: Map<String, Pair<IntArray, Int>>
    )

    private val convW: List<FloatArray>
    private val convB: List<FloatArray>
    private val wIh = arrayOfNulls<FloatArray>(2)
    private val wHh = arrayOfNulls<FloatArray>(2)
    private val bias = arrayOfNulls<FloatArray>(2)
    private val head0W: FloatArray
    private val head0B: FloatArray
    private val head1W: FloatArray
    private val head1B: Float

    init {
        fun t(name: String): FloatArray {
            val (shape, offset) = spec.tensors[name] ?: error("missing tensor $name")
            val count = shape.fold(1) { a, b -> a * b }
            require(offset + count <= weights.size) { "tensor $name exceeds the weight file" }
            return weights.copyOfRange(offset, offset + count)
        }
        convW = spec.channels.indices.map { t("conv$it.weight") }
        convB = spec.channels.indices.map { t("conv$it.bias") }
        for ((d, suffix) in listOf("", "_reverse").withIndex()) {
            wIh[d] = t("lstm.weight_ih$suffix")
            wHh[d] = t("lstm.weight_hh$suffix")
            val bi = t("lstm.bias_ih$suffix")
            val bh = t("lstm.bias_hh$suffix")
            bias[d] = FloatArray(bi.size) { bi[it] + bh[it] }
        }
        head0W = t("head0.weight")
        head0B = t("head0.bias")
        head1W = t("head1.weight")
        head1B = t("head1.bias")[0]
        require(head0B.size == spec.headHidden && head1W.size == spec.headHidden) { "head shape does not match the spec" }
    }

    /** Raw ECG window (any linear scale, [Spec.samples] samples at [Spec.rateHz]) -> probability, or null if flat. */
    fun predictRaw(raw: DoubleArray): Double? {
        require(raw.size == spec.samples) { "expected ${spec.samples} samples at ${spec.rateHz} Hz, got ${raw.size}" }
        val z = spec.preprocessor.prepare(raw) ?: return null
        return predictPrepared(z)
    }

    /** Already-preprocessed window -> probability. */
    fun predictPrepared(z: FloatArray): Double {
        require(z.size == spec.samples) { "expected ${spec.samples} samples, got ${z.size}" }
        var x = arrayOf(z)
        for (layer in spec.channels.indices) {
            x = maxPool(relu(conv(x, convW[layer], convB[layer], spec.channels[layer], spec.kernels[layer])), spec.pools[layer])
        }
        val seq = x                                   // [channels][T]
        val steps = seq[0].size
        val h = spec.hidden
        val out = Array(2) { Array(steps) { FloatArray(h) } }
        for (dir in 0..1) lstmDirection(seq, steps, dir, out[dir])
        val feat = FloatArray(4 * h)
        for (dir in 0..1) {
            for (j in 0 until h) {
                var sum = 0.0
                var mx = Float.NEGATIVE_INFINITY
                for (t in 0 until steps) {
                    val v = out[dir][t][j]
                    sum += v
                    if (v > mx) mx = v
                }
                feat[dir * h + j] = (sum / steps).toFloat()
                feat[2 * h + dir * h + j] = mx
            }
        }
        val hid = FloatArray(spec.headHidden) { o ->
            var s = head0B[o]
            val base = o * feat.size
            for (i in feat.indices) s += head0W[base + i] * feat[i]
            max(s, 0f)
        }
        var logit = head1B
        for (i in hid.indices) logit += head1W[i] * hid[i]
        return 1.0 / (1.0 + exp(-logit.toDouble()))
    }

    private fun conv(x: Array<FloatArray>, w: FloatArray, b: FloatArray, cOut: Int, k: Int): Array<FloatArray> {
        val cIn = x.size
        val n = x[0].size
        val pad = k / 2
        return Array(cOut) { o ->
            val y = FloatArray(n) { b[o] }
            for (c in 0 until cIn) {
                val xc = x[c]
                val wBase = (o * cIn + c) * k
                for (j in 0 until k) {
                    val wv = w[wBase + j]
                    val shift = j - pad
                    val lo = max(0, -shift)
                    val hi = minOf(n, n - shift)
                    for (i in lo until hi) y[i] += wv * xc[i + shift]
                }
            }
            y
        }
    }

    private fun relu(x: Array<FloatArray>): Array<FloatArray> {
        for (row in x) for (i in row.indices) if (row[i] < 0f) row[i] = 0f
        return x
    }

    private fun maxPool(x: Array<FloatArray>, p: Int): Array<FloatArray> = Array(x.size) { c ->
        val row = x[c]
        FloatArray(row.size / p) { i ->
            var m = row[i * p]
            for (j in 1 until p) m = max(m, row[i * p + j])
            m
        }
    }

    /** PyTorch LSTM gate order i, f, g, o; direction 1 runs backwards in time. */
    private fun lstmDirection(seq: Array<FloatArray>, steps: Int, dir: Int, out: Array<FloatArray>) {
        val h = spec.hidden
        val inSize = seq.size
        val wi = wIh[dir]!!
        val wh = wHh[dir]!!
        val bb = bias[dir]!!
        val hPrev = FloatArray(h)
        val c = FloatArray(h)
        val gates = FloatArray(4 * h)
        val xt = FloatArray(inSize)
        for (s in 0 until steps) {
            val t = if (dir == 0) s else steps - 1 - s
            for (i in 0 until inSize) xt[i] = seq[i][t]
            for (g in 0 until 4 * h) {
                var v = bb[g]
                val bi = g * inSize
                for (i in 0 until inSize) v += wi[bi + i] * xt[i]
                val bh = g * h
                for (j in 0 until h) v += wh[bh + j] * hPrev[j]
                gates[g] = v
            }
            for (j in 0 until h) {
                val ig = sigmoid(gates[j])
                val fg = sigmoid(gates[h + j])
                val gg = tanh(gates[2 * h + j])
                val og = sigmoid(gates[3 * h + j])
                c[j] = fg * c[j] + ig * gg
                hPrev[j] = og * tanh(c[j])
                out[t][j] = hPrev[j]
            }
        }
    }

    private fun sigmoid(v: Float): Float = (1.0 / (1.0 + exp(-v.toDouble()))).toFloat()

    companion object {
        const val FORMAT = "aimh.cnn-bilstm-kotlin.v1"

        /** Builds the model from the exported spec (JSON text) and weight file (float32 little-endian). */
        fun load(specJson: String, weightBytes: ByteArray): CnnBiLstmEcgModel {
            val root = StrictJson.parse(specJson) as? Map<*, *> ?: error("model spec is not a JSON object")
            require(root["format"] == FORMAT) { "unsupported model format ${root["format"]}" }
            val input = root.map("input")
            val pre = root.map("preprocessing")
            val arch = root.map("architecture")
            val tensors = (root["tensors"] as List<*>).associate { item ->
                val m = item as Map<*, *>
                (m["name"] as String) to Pair((m["shape"] as List<*>).map { (it as Long).toInt() }.toIntArray(), (m["offset"] as Long).toInt())
            }
            require(weightBytes.size % 4 == 0) { "weight file size is not a multiple of 4" }
            val buf = ByteBuffer.wrap(weightBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val weights = FloatArray(buf.remaining()).also { buf.get(it) }
            val spec = Spec(
                modelId = root["model_id"] as String,
                rateHz = input.num("rate_hz"),
                samples = input.num("samples").toInt(),
                strideSeconds = input.num("stride_s"),
                channels = arch.ints("conv_channels"),
                kernels = arch.ints("conv_kernels"),
                pools = arch.ints("pools"),
                hidden = arch.num("lstm_hidden").toInt(),
                headHidden = (arch["head"] as List<*>).let { (it[1] as Long).toInt() },
                threshold = root.num("threshold"),
                preprocessor = EcgWindowPreprocessor(
                    sos = pre.matrix("sos"),
                    zi = pre.matrix("zi"),
                    padLength = pre.num("padlen").toInt(),
                    clip = pre.num("clip")
                ),
                weightsSha256 = root["weights_sha256"] as String,
                notValidated = root["not_validated"] as String,
                tensors = tensors
            )
            return CnnBiLstmEcgModel(spec, weights)
        }

        private fun Map<*, *>.map(key: String): Map<*, *> = this[key] as? Map<*, *> ?: error("spec: '$key' missing")
        private fun Map<*, *>.num(key: String): Double = when (val v = this[key]) {
            is Long -> v.toDouble()
            is Double -> v
            else -> error("spec: '$key' is not a number")
        }
        private fun Map<*, *>.ints(key: String): IntArray = (this[key] as List<*>).map { (it as Long).toInt() }.toIntArray()
        private fun Map<*, *>.matrix(key: String): Array<DoubleArray> = (this[key] as List<*>).map { row ->
            (row as List<*>).map { if (it is Long) it.toDouble() else it as Double }.toDoubleArray()
        }.toTypedArray()
    }
}
