package com.mindful.app.data.inference

import com.mindful.app.data.monitoring.DeviceMonitoringRepository
import com.mindful.app.data.recording.RecordingFixtures
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.MonitoringDataOrigin
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingAnalysis
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StressCategory
import com.mindful.app.domain.model.StressModelInfo
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saved recordings are scored with the live windows, never across gaps, never on the test signal. */
class RecordingScorerTest {

    private class CountingAnalyzers : EcgAnalyzers {
        var calls = 0
        override val info = StressModelInfo("fake", 0.5, "Not validated (test).", "sha-1")
        override val rateHz = 125.0
        override val windowSamples = 7_500
        override val strideSamples = 3_750
        override fun stressProbability(raw: DoubleArray): Double? {
            calls++
            return 0.6
        }
        override fun heartRate(raw: DoubleArray): Pair<Double?, String?> = 70.0 to null
    }

    private fun recording(build: (rec: com.mindful.app.data.recording.SensorRecorder) -> Unit): Recording {
        val rec = RecordingFixtures.recording()
        build(rec)
        return rec.snapshot()!!
    }

    private fun com.mindful.app.data.recording.SensorRecorder.feed(from: Long, seconds: Int, flags: Set<DataQualityFlag> = emptySet(), lostSamples: Long = 0) : Long {
        var i = from
        repeat(seconds * 125 / 10) { k ->
            onEcg(RecordingFixtures.ecg(i, flags = flags), 0, if (k == 0) lostSamples else 0)
            i += 10
        }
        return i
    }

    @Test
    fun `a 120 s run gives three windows at 0, 30 and 60 s`() {
        val a = CountingAnalyzers()
        val r = RecordingScorer.score(recording { it.feed(1, 120) }, a, "sha-1")
        assertEquals(3, r.windowsScored)
        assertEquals(0.6, r.meanProbability!!, 1e-12)
        assertEquals(1.0, r.fractionAboveThreshold!!, 0.0)
        assertEquals(70.0, r.meanHeartRateBpm!!, 0.0)
        assertFalse(r.includesNonHumanData)
    }

    @Test
    fun `windows never bridge a gap in the sample index`() {
        val a = CountingAnalyzers()
        val r = RecordingScorer.score(recording {
            val next = it.feed(1, 50)
            it.feed(next + 100, 50, lostSamples = 100)
        }, a, "sha-1")
        assertEquals("two 50 s pieces hold no 60 s window", 0, r.windowsScored)
        assertNull(r.meanProbability)
    }

    @Test
    fun `test-signal samples are never scored and mark the recording`() {
        val a = CountingAnalyzers()
        val r = RecordingScorer.score(recording { it.feed(1, 120, flags = setOf(DataQualityFlag.TEST_SIGNAL)) }, a, "sha-1")
        assertEquals(0, a.calls)
        assertTrue(r.includesNonHumanData)
    }

    @Test
    fun `the cache is used only for the same journal and model`() {
        val a = CountingAnalyzers()
        val r = RecordingScorer.score(recording { it.feed(1, 70) }, a, "sha-1")
        val json = RecordingScorer.toJson(r, "journal-1")
        assertEquals(r, RecordingScorer.fromJson(json, "journal-1", "sha-1"))
        assertNull("another model version", RecordingScorer.fromJson(json, "journal-1", "sha-2"))
        assertNull("a changed journal", RecordingScorer.fromJson(json, "journal-2", "sha-1"))
    }

    private fun analysis(day: LocalDate, p: Double, windows: Int = 10, nonHuman: Boolean = false) = RecordingAnalysis(
        recordingId = "rec-$day", startedAtWallMillis = day.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), endedAtWallMillis = null,
        sources = setOf(SensorSourceKind.BLE_DEVICE), windowsScored = windows, windowsSkipped = 0, meanProbability = p,
        fractionAboveThreshold = null, meanHeartRateBpm = 70.0, heartRateWindows = windows, modelWeightsSha256 = "sha-1",
        includesNonHumanData = nonHuman
    )

    @Test
    fun `history has one item per day, weighted by scored windows`() {
        val d = LocalDate.of(2026, 10, 20)
        val items = DeviceMonitoringRepository.historyByDay(
            listOf(analysis(d, 0.2, windows = 30), analysis(d, 0.8, windows = 10), analysis(d.plusDays(1), 0.7)), ZoneOffset.UTC
        )
        assertEquals(2, items.size)
        assertEquals("newest first", d.plusDays(1).toString(), items[0].id)
        assertEquals(35, items[1].averageStressScore)       // (0.2*30 + 0.8*10) / 40 = 0.35
        assertEquals(StressCategory.NORMAL, items[1].stressCategory)   // level 4, "All good"
        assertEquals(2, items[1].recordings)
    }

    @Test
    fun `scores map to levels 1 to 10 and four bands`() {
        assertEquals(listOf(1, 1, 2, 5, 6, 8, 9, 10, 10),
            listOf(0, 10, 11, 50, 51, 80, 81, 100, 130).map { StressCategory.levelOfScore(it) })
        assertEquals(listOf(StressCategory.RELAXED, StressCategory.RELAXED, StressCategory.NORMAL, StressCategory.NORMAL,
            StressCategory.STRESS, StressCategory.STRESS, StressCategory.HIGHLY_STRESSED, StressCategory.HIGHLY_STRESSED),
            listOf(1, 3, 4, 5, 6, 8, 9, 10).map { StressCategory.ofLevel(it) })
        assertEquals("below the model threshold", StressCategory.NORMAL, StressCategory.of(0.5, 0.5))
        assertEquals("above the model threshold", StressCategory.STRESS, StressCategory.of(0.51, 0.5))
    }

    @Test
    fun `the repeated-days alert needs three consecutive human-data days at or above the threshold`() {
        val d = LocalDate.of(2026, 10, 20)
        fun alertFor(vararg a: RecordingAnalysis) =
            DeviceMonitoringRepository.alert(DeviceMonitoringRepository.historyByDay(a.toList(), ZoneOffset.UTC), 0.5)
        assertTrue(alertFor(analysis(d, 0.6), analysis(d.plusDays(1), 0.7), analysis(d.plusDays(2), 0.9)).isActive)
        assertFalse("two days", alertFor(analysis(d.plusDays(1), 0.7), analysis(d.plusDays(2), 0.9)).isActive)
        assertFalse("a gap day", alertFor(analysis(d, 0.6), analysis(d.plusDays(2), 0.7), analysis(d.plusDays(3), 0.9)).isActive)
        assertFalse("simulator days do not count",
            alertFor(analysis(d, 0.6, nonHuman = true), analysis(d.plusDays(1), 0.7, nonHuman = true), analysis(d.plusDays(2), 0.9, nonHuman = true)).isActive)
        val items = DeviceMonitoringRepository.historyByDay(listOf(analysis(d, 0.6, nonHuman = true)), ZoneOffset.UTC)
        assertEquals(MonitoringDataOrigin.SIMULATOR, items.single().dataOrigin)
    }
}
