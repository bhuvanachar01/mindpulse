package com.mindful.app.inference

import com.mindful.app.data.recording.export.StrictJson
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

/**
 * The Kotlin CNN-BiLSTM must reproduce the PyTorch model: same filtered signal,
 * same normalised input, same probability. Golden windows come from
 * the Python export script (synthetic ECG, no human recordings,
 * plus one AIMH device export window).
 */
class CnnBiLstmEcgModelTest {

    companion object {
        private lateinit var model: CnnBiLstmEcgModel
        private lateinit var golden: List<Map<*, *>>
        private var tolerance = 0.0

        @BeforeClass
        @JvmStatic
        fun load() {
            val dir = File("src/main/assets/models")
            model = CnnBiLstmEcgModel.load(
                File(dir, "aimh_cnn_bilstm_ecg.json").readText(),
                File(dir, "aimh_cnn_bilstm_ecg.bin").readBytes()
            )
            val text = CnnBiLstmEcgModelTest::class.java.getResource("/golden/cnn_bilstm_golden.json")!!.readText()
            val root = StrictJson.parse(text) as Map<*, *>
            tolerance = root["tolerance_p"] as Double
            golden = (root["windows"] as List<*>).map { it as Map<*, *> }
        }

        private fun doubles(v: Any?): DoubleArray = (v as List<*>).map { (it as Number).toDouble() }.toDoubleArray()
    }

    @Test
    fun spec_describes_the_exported_model() {
        assertEquals(125.0, model.spec.rateHz, 0.0)
        assertEquals(7_500, model.spec.samples)
        assertEquals(30.0, model.spec.strideSeconds, 0.0)
        assertEquals(64, model.spec.hidden)
        assertTrue(model.spec.notValidated.contains("Not validated"))
    }

    @Test
    fun filter_matches_scipy_sosfiltfilt() {
        for (g in golden) {
            val raw = doubles(g["raw"])
            val expected = doubles(g["filtered_head"])
            val y = model.spec.preprocessor.filter(raw)
            for (i in expected.indices) {
                val scale = maxOf(1.0, abs(expected[i]))
                assertEquals("${g["id"]} filtered[$i]", expected[i], y[i], 1e-7 * scale)
            }
        }
    }

    @Test
    fun normalised_input_matches_python() {
        for (g in golden) {
            val z = model.spec.preprocessor.prepare(doubles(g["raw"]))!!
            val expected = doubles(g["z_head"])
            for (i in expected.indices) assertEquals("${g["id"]} z[$i]", expected[i], z[i].toDouble(), 1e-4)
        }
    }

    @Test
    fun probabilities_match_pytorch() {
        assertEquals(7, golden.size)
        for (g in golden) {
            val p = model.predictRaw(doubles(g["raw"]))!!
            assertEquals("${g["id"]}", (g["p"] as Number).toDouble(), p, tolerance)
        }
    }

    @Test
    fun flat_window_is_refused() {
        assertNull(model.predictRaw(DoubleArray(7_500) { 1234.0 }))
    }

    @Test
    fun wrong_length_is_refused() {
        try {
            model.predictRaw(DoubleArray(100))
            fail("a 100-sample window was accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("7500"))
        }
    }
}
