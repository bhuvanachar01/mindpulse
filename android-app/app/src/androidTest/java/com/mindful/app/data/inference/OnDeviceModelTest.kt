package com.mindful.app.data.inference

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mindful.app.data.recording.export.StrictJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The model shipped in the APK loads on the Android runtime and reproduces PyTorch on a synthetic
 * ECG window (golden value from the Python export script).
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceModelTest {

    @Test
    fun shipped_model_matches_pytorch_on_the_android_runtime() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val analyzers = AssetEcgAnalyzerProvider(target).get()
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val golden = StrictJson.parse(testAssets.open("golden_window.json").bufferedReader().use { it.readText() }) as Map<*, *>
        val raw = (golden["raw"] as List<*>).map { (it as Number).toDouble() }.toDoubleArray()

        analyzers.stressProbability(raw)                       // warm-up
        val runs = 5
        val t0 = System.nanoTime()
        var p = 0.0
        repeat(runs) { p = analyzers.stressProbability(raw)!! }
        val ms = (System.nanoTime() - t0) / 1e6 / runs
        Log.i("OnDeviceModelTest", "CNN-BiLSTM window: $ms ms per 60 s window on this runtime")

        assertEquals("probability", (golden["p"] as Number).toDouble(), p, 1e-4)
        val (bpm, _) = analyzers.heartRate(raw)
        assertEquals("heart rate", (golden["hr_bpm"] as Number).toDouble(), bpm!!, 1e-6)
        assertEquals(125.0, analyzers.rateHz, 0.0)
        assertTrue("one window every 30 s needs far less than 30 s", ms < 30_000)
    }
}
