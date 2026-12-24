package com.mindful.app.inference

import com.mindful.app.data.recording.export.StrictJson
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.BeforeClass
import org.junit.Test

/** The Kotlin R-peak detector and heart-rate rule must match the Python reference code beat for beat. */
class EcgHeartRateTest {

    companion object {
        private lateinit var hr: EcgHeartRate
        private lateinit var golden: List<Map<*, *>>

        @BeforeClass
        @JvmStatic
        fun load() {
            hr = EcgHeartRate.load(File("src/main/assets/models/aimh_rpeak_125hz.json").readText())
            val text = EcgHeartRateTest::class.java.getResource("/golden/rpeak_golden.json")!!.readText()
            golden = ((StrictJson.parse(text) as Map<*, *>)["windows"] as List<*>).map { it as Map<*, *> }
        }

        private fun doubles(v: Any?) = (v as List<*>).map { (it as Number).toDouble() }.toDoubleArray()
    }

    @Test
    fun moving_average_matches_numpy_same_mode() {
        val x = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0)
        // numpy: full convolution with ones(4)/4 is [.25, .75, 1.5, 2.5, 3.5, 3, 2.25, 1.25]; "same" starts at (4 - 1) // 2 = 1
        assertArrayEquals(doubleArrayOf(0.75, 1.5, 2.5, 3.5, 3.0), EcgHeartRate.movingAverage(x, 4), 1e-12)
        // odd window: centred, zeros outside
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 3.0), EcgHeartRate.movingAverage(x, 3), 1e-12)
    }

    @Test
    fun r_peaks_match_python_beat_for_beat() {
        for (g in golden) {
            val expected = (g["peaks"] as List<*>).map { (it as Number).toInt() }.toIntArray()
            assertArrayEquals("${g["id"]}", expected, hr.rPeaks(doubles(g["raw"])))
        }
    }

    @Test
    fun heart_rate_and_acceptance_match_python() {
        for (g in golden) {
            val r = hr.analyse(doubles(g["raw"]))
            assertEquals("${g["id"]} accepted", g["accepted"] as Boolean, r.accepted)
            val expected = g["hr_bpm"] as Double?
            if (expected == null) assertNull(r.heartRateBpm) else assertEquals("${g["id"]} HR", expected, r.heartRateBpm!!, 1e-9)
            val flags = (g["flagged"] as List<*>).map { it as Boolean }
            assertEquals("${g["id"]} flags", flags, r.flagged.toList())
        }
    }

    @Test
    fun flat_line_gives_no_heart_rate() {
        val r = hr.analyse(DoubleArray(7_500) { 100.0 })
        assertFalse(r.accepted)
        assertNull(r.heartRateBpm)
    }
}
