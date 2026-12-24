package com.mindful.app.presentation.livemonitor

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecordingFixtures
import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StreamStats
import com.mindful.app.domain.repository.DeviceLinkRepository
import com.mindful.app.domain.repository.SensorRecordingRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Live screen shows decoded device data, or says it has none: it never fills a value in. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveMonitorViewModelTest {

    private class FakeLink : DeviceLinkRepository {
        override val source = MutableStateFlow(SensorSourceKind.BLE_DEVICE)
        override val linkState = MutableStateFlow<DeviceLinkState>(DeviceLinkState.Idle)
        override val discoveredDevices = MutableStateFlow<List<SensorDevice>>(emptyList())
        override val deviceInfo = MutableStateFlow<SensorDeviceInfo?>(null)
        override val deviceStatus = MutableStateFlow<SensorDeviceStatus?>(null)
        override val streamStats = MutableStateFlow(StreamStats())
        override val ecgBatches = MutableSharedFlow<EcgSampleBatch>(extraBufferCapacity = 64)
        override val gsrBatches = MutableSharedFlow<GsrSampleBatch>(extraBufferCapacity = 64)
        override fun selectSource(kind: SensorSourceKind) { source.value = kind }
        override fun startScan() = Unit
        override fun stopScan() = Unit
        override fun connect(device: SensorDevice) = Unit
        override fun disconnect() = Unit
        override suspend fun send(command: DeviceCommand) = true
    }

    private class FakeRecorder : SensorRecordingRepository {
        override val summary = MutableStateFlow(RecordingSummary())
        override fun start() = Unit
        override fun stop() = Unit
        override fun snapshot(): Recording? = null
        override fun assembleEcgSessions(): List<AssembledEcgSession> = emptyList()
        override fun markPhase(phase: ProtocolPhase?, taskLabel: String?) = false
    }

    private class FakeAnalysis : com.mindful.app.domain.repository.LiveAnalysisRepository {
        override val state = MutableStateFlow(com.mindful.app.domain.model.LiveAnalysisState())
    }

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.rig(): Pair<FakeLink, LiveMonitorViewModel> {
        val link = FakeLink()
        val vm = LiveMonitorViewModel(link, FakeRecorder(), FakeAnalysis(), WallClock { testScheduler.currentTime })
        backgroundScope.launch { vm.uiState.collect {} }
        runCurrent()
        return link to vm
    }

    private fun TestScope.live(vm: LiveMonitorViewModel): LiveSensorUiModel {
        advanceTimeBy(LiveMonitorViewModel.UI_REFRESH_MILLIS + 1)
        runCurrent()
        return (vm.uiState.value as LiveMonitorUiState.Content).live
    }

    @Test
    fun `with no packets there is no trace and no value, only a no-data state`() = runTest(dispatcher) {
        val (_, vm) = rig()
        val live = live(vm)
        assertTrue(live.ecg.trace.samples.isEmpty())
        assertEquals(SignalFreshness.NoData, live.ecg.freshness)
        assertNull(live.gsr.latestRawCounts)
        assertNull(live.gsr.latestMillivolts)
        assertEquals(SignalFreshness.NoData, live.gsr.freshness)
        assertNull("no rate before DEVICE_INFO", live.ecg.nominalRateHz)
    }

    @Test
    fun `decoded ECG and GSR packets drive the panels`() = runTest(dispatcher) {
        val (link, vm) = rig()
        link.linkState.value = DeviceLinkState.Connected(RecordingFixtures.BLE, 185)
        link.deviceInfo.value = RecordingFixtures.info()
        runCurrent()
        link.ecgBatches.emit(RecordingFixtures.ecg(1))
        link.ecgBatches.emit(RecordingFixtures.ecg(11))
        link.gsrBatches.emit(RecordingFixtures.gsr(0))
        val live = live(vm)
        assertTrue(live.connected)
        assertEquals((1..20).map { it * 3 }, live.ecg.trace.samples)
        assertEquals(SignalFreshness.Live, live.ecg.freshness)
        assertEquals(125.0, live.ecg.nominalRateHz!!, 0.0)
        assertEquals(909, live.gsr.latestRawCounts)
        assertEquals(909 * 4096 / 32768.0, live.gsr.latestMillivolts!!, 1e-9)
        assertTrue(live.gsr.trendInMillivolts)
        assertTrue(live.ecg.issues.isEmpty())
    }

    @Test
    fun `a stream that stops is shown as stale, with its age`() = runTest(dispatcher) {
        val (link, vm) = rig()
        link.ecgBatches.emit(RecordingFixtures.ecg(1))
        assertEquals(SignalFreshness.Live, live(vm).ecg.freshness)
        advanceTimeBy(2_000)
        val live = live(vm)
        assertTrue(live.ecg.freshness is SignalFreshness.Stale)
        assertTrue((live.ecg.freshness as SignalFreshness.Stale).ageMillis >= 1_500)
        assertEquals(EcgIssue.STALE, live.ecg.issues.first())
        assertEquals("the last data stays visible, faded", 10, live.ecg.trace.samples.size)
    }

    @Test
    fun `the simulator and the test signal are labelled`() = runTest(dispatcher) {
        val (link, vm) = rig()
        link.source.value = SensorSourceKind.SIMULATED
        runCurrent()
        link.ecgBatches.emit(RecordingFixtures.ecg(1, source = SensorSourceKind.SIMULATED,
            flags = setOf(DataQualityFlag.TEST_SIGNAL)))
        val live = live(vm)
        assertTrue(live.simulated)
        assertTrue(live.ecg.testSignal)
        assertTrue(EcgIssue.TEST_SIGNAL in live.ecg.issues)
    }

    @Test
    fun `switching source clears the signals`() = runTest(dispatcher) {
        val (link, vm) = rig()
        link.ecgBatches.emit(RecordingFixtures.ecg(1))
        link.gsrBatches.emit(RecordingFixtures.gsr(0))
        assertFalse(live(vm).ecg.trace.samples.isEmpty())
        link.source.value = SensorSourceKind.SIMULATED
        val live = live(vm)
        assertTrue(live.ecg.trace.samples.isEmpty())
        assertNull(live.gsr.latestRawCounts)
    }

    @Test
    fun `device bad frames and lost samples are reported as issues`() = runTest(dispatcher) {
        val (link, vm) = rig()
        link.ecgBatches.emit(RecordingFixtures.ecg(1))
        link.ecgBatches.emit(RecordingFixtures.ecg(21))
        link.deviceStatus.value = status(badFrames = 3)
        val live = live(vm)
        assertEquals(10, live.ecg.trace.lostInView)
        assertTrue(EcgIssue.SAMPLES_LOST_IN_VIEW in live.ecg.issues)
        assertTrue(EcgIssue.DEVICE_BAD_FRAMES in live.ecg.issues)
        assertEquals(3L, live.ecg.deviceBadFrames)
    }

    private fun status(badFrames: Long) = SensorDeviceStatus(
        ads1292rReady = true, ecgStreaming = true, testSignalOn = false, ads1115Ready = true, gsrStreaming = true,
        drdyTimeout = false, leadOffNotMonitored = true, respirationUnverified = true, gsrUnvalidated = true,
        mtuTooSmall = false, ecgFrames = 100, ecgMissed = 0, ecgBadStatus = badFrames, gsrSamples = 90,
        gsrTimeouts = 0, blePacketsDropped = 0, attMtu = 185, controlRejected = 0, deviceTimeUs = 1_000_000
    )
}
