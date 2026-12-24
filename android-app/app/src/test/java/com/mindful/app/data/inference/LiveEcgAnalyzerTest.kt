package com.mindful.app.data.inference

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecordingFixtures
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.LiveAnalysisUnavailable
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StreamStats
import com.mindful.app.domain.model.StressModelInfo
import com.mindful.app.domain.repository.DeviceLinkRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live analyser scores only uninterrupted, valid, human-signal windows of 60 s, every 30 s,
 * and says why when it cannot. The model is a fake here; its maths is covered by the golden tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveEcgAnalyzerTest {

    private class FakeLink : DeviceLinkRepository {
        override val source = MutableStateFlow(SensorSourceKind.BLE_DEVICE)
        override val linkState = MutableStateFlow<DeviceLinkState>(DeviceLinkState.Idle)
        override val discoveredDevices = MutableStateFlow<List<SensorDevice>>(emptyList())
        override val deviceInfo = MutableStateFlow<SensorDeviceInfo?>(RecordingFixtures.info())
        override val deviceStatus = MutableStateFlow<SensorDeviceStatus?>(null)
        override val streamStats = MutableStateFlow(StreamStats())
        override val ecgBatches = MutableSharedFlow<EcgSampleBatch>(extraBufferCapacity = 4096)
        override val gsrBatches = MutableSharedFlow<GsrSampleBatch>(extraBufferCapacity = 64)
        override fun selectSource(kind: SensorSourceKind) { source.value = kind }
        override fun startScan() = Unit
        override fun stopScan() = Unit
        override fun connect(device: SensorDevice) = Unit
        override fun disconnect() = Unit
        override suspend fun send(command: DeviceCommand) = true
    }

    /** Probability = (number of windows scored so far) / 100, so every estimate is distinguishable. */
    private class FakeAnalyzers : EcgAnalyzers {
        var stressCalls = 0
        var hrCalls = 0
        override val info = StressModelInfo("fake", 0.5, "Not validated (test).", "sha")
        override val rateHz = 125.0
        override val windowSamples = 7_500
        override val strideSamples = 3_750
        override fun stressProbability(raw: DoubleArray): Double? {
            require(raw.size == windowSamples)
            stressCalls++
            return stressCalls / 100.0
        }
        override fun heartRate(raw: DoubleArray): Pair<Double?, String?> {
            hrCalls++
            return 72.0 to null
        }
    }

    private val dispatcher = StandardTestDispatcher()

    private class Rig(val link: FakeLink, val fake: FakeAnalyzers, val analyzer: LiveEcgAnalyzer)

    private fun TestScope.rig(failLoad: Boolean = false): Rig {
        val link = FakeLink()
        val fake = FakeAnalyzers()
        val provider = object : EcgAnalyzerProvider {
            override suspend fun get(): EcgAnalyzers = if (failLoad) error("asset missing") else fake
        }
        val analyzer = LiveEcgAnalyzer(link, provider, WallClock { testScheduler.currentTime }, backgroundScope, dispatcher)
        runCurrent()
        return Rig(link, fake, analyzer)
    }

    /** Emits exactly [seconds] of 125 Hz ECG starting at sample [from], in packets of up to 10; returns the next index. */
    private fun TestScope.stream(link: FakeLink, from: Long, seconds: Int, flags: Set<DataQualityFlag> = emptySet(), segment: Int = 1): Long {
        var i = from
        var left = seconds * 125
        while (left > 0) {
            val n = minOf(10, left)
            link.ecgBatches.tryEmit(RecordingFixtures.ecg(i, n = n, segment = segment, flags = flags, arrivalWallMillis = testScheduler.currentTime))
            i += n
            left -= n
        }
        runCurrent()
        return i
    }

    @Test
    fun `nothing is estimated before 60 s of uninterrupted ECG`() = runTest(dispatcher) {
        val r = rig()
        assertEquals(LiveAnalysisUnavailable.NO_ECG_STREAM, r.analyzer.state.value.unavailable)
        stream(r.link, 1, 59)
        assertEquals(LiveAnalysisUnavailable.WARMING_UP, r.analyzer.state.value.unavailable)
        assertEquals(59.0, r.analyzer.state.value.contiguousSeconds, 0.01)
        assertNull(r.analyzer.state.value.latestStress)
        assertEquals(0, r.fake.stressCalls)
    }

    @Test
    fun `the first estimate comes at 60 s and then one every 30 s`() = runTest(dispatcher) {
        val r = rig()
        var next = stream(r.link, 1, 60)
        assertEquals(1, r.fake.stressCalls)
        val s = r.analyzer.state.value
        assertNull(s.unavailable)
        assertEquals(0.01, s.latestStress!!.probability, 1e-12)
        assertEquals(72.0, s.latestHeartRate!!.bpm, 0.0)
        next = stream(r.link, next, 29)
        assertEquals("no second estimate before 30 s", 1, r.fake.stressCalls)
        stream(r.link, next, 1)
        assertEquals(2, r.fake.stressCalls)
        assertEquals(2, r.analyzer.state.value.recentStress.size)
        // heart rate is due after 625 samples; packets are 10 samples, so it runs every 630 (5.04 s):
        // once at the first window, then 5 times in the following 30 s
        assertEquals("heart rate about every 5 s", 6, r.fake.hrCalls)
    }

    @Test
    fun `a gap in the device sample index restarts the 60 s`() = runTest(dispatcher) {
        val r = rig()
        val next = stream(r.link, 1, 40)
        stream(r.link, next + 10, 40)          // one 10-sample packet missing
        assertEquals(0, r.fake.stressCalls)
        assertEquals(40.0, r.analyzer.state.value.contiguousSeconds, 0.01)
    }

    @Test
    fun `an invalid sample restarts the 60 s`() = runTest(dispatcher) {
        val r = rig()
        var next = stream(r.link, 1, 50)
        r.link.ecgBatches.tryEmit(RecordingFixtures.ecg(next, invalidMask = 0b1))
        next += 10
        stream(r.link, next, 50)
        assertEquals(0, r.fake.stressCalls)
    }

    @Test
    fun `the internal test signal is never scored`() = runTest(dispatcher) {
        val r = rig()
        stream(r.link, 1, 90, flags = setOf(DataQualityFlag.TEST_SIGNAL))
        assertEquals(0, r.fake.stressCalls)
        assertEquals(0, r.fake.hrCalls)
        assertEquals(LiveAnalysisUnavailable.TEST_SIGNAL, r.analyzer.state.value.unavailable)
        assertNull(r.analyzer.state.value.latestStress)
    }

    @Test
    fun `switching source discards everything`() = runTest(dispatcher) {
        val r = rig()
        stream(r.link, 1, 60)
        assertNotNull(r.analyzer.state.value.latestStress)
        r.link.source.value = SensorSourceKind.SIMULATED
        runCurrent()
        val s = r.analyzer.state.value
        assertNull(s.latestStress)
        assertTrue(s.recentStress.isEmpty())
        assertEquals(SensorSourceKind.SIMULATED, s.source)
    }

    @Test
    fun `a device at another rate is refused`() = runTest(dispatcher) {
        val r = rig()
        r.link.deviceInfo.value = RecordingFixtures.info(rateHz = 250.0)
        stream(r.link, 1, 70)
        assertEquals(0, r.fake.stressCalls)
        assertEquals(LiveAnalysisUnavailable.UNSUPPORTED_RATE, r.analyzer.state.value.unavailable)
    }

    @Test
    fun `a model that cannot load is reported`() = runTest(dispatcher) {
        val r = rig(failLoad = true)
        assertEquals(LiveAnalysisUnavailable.MODEL_UNAVAILABLE, r.analyzer.state.value.unavailable)
        assertTrue(r.analyzer.state.value.modelError!!.contains("asset missing"))
    }

    @Test
    fun `a stopped stream is reported after 5 s`() = runTest(dispatcher) {
        val r = rig()
        stream(r.link, 1, 60)
        advanceTimeBy(LiveEcgAnalyzer.STALE_AFTER_MILLIS + 2 * LiveEcgAnalyzer.STALE_CHECK_MILLIS)
        runCurrent()
        assertEquals(LiveAnalysisUnavailable.NO_ECG_STREAM, r.analyzer.state.value.unavailable)
        assertNotNull("the last estimate stays visible with its time", r.analyzer.state.value.latestStress)
    }
}
