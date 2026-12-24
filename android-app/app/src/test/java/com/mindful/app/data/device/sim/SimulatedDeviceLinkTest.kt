package com.mindful.app.data.device.sim

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.device.AimhCharacteristic
import com.mindful.app.data.device.DefaultDeviceLinkRepository
import com.mindful.app.data.device.FakeTransport
import com.mindful.app.data.device.ReconnectPolicy
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.SensorSourceKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The simulator and the real repository together: every value travels the
 * same encode -> bytes -> decode -> gap tracking path real hardware will use.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SimulatedDeviceLinkTest {

    private class Rig(scope: TestScope) {
        val sim = SimulatedDeviceTransport(scope.backgroundScope, connectDelayMillis = 300)
        val repo = DefaultDeviceLinkRepository(
            sim, FakeTransport(SensorSourceKind.BLE_DEVICE), scope.backgroundScope,
            WallClock { scope.testScheduler.currentTime }, ReconnectPolicy(3, 1_000, 4_000),
            SensorRecorder(WallClock { scope.testScheduler.currentTime })
        )
        val ecg = mutableListOf<EcgSampleBatch>()
        val gsr = mutableListOf<GsrSampleBatch>()

        init {
            scope.backgroundScope.launch { repo.ecgBatches.toList(ecg) }
            scope.backgroundScope.launch { repo.gsrBatches.toList(gsr) }
            scope.runCurrent()
        }
    }

    private fun TestScope.connectedRig(): Rig {
        val rig = Rig(this)
        rig.repo.startScan()
        advanceTimeBy(201)
        val device = rig.repo.discoveredDevices.value.single()
        assertEquals(SensorSourceKind.SIMULATED, device.source)
        rig.repo.connect(device)
        advanceTimeBy(301)
        assertTrue(rig.repo.linkState.value is DeviceLinkState.Connected)
        return rig
    }

    @Test
    fun `scan, connect and DEVICE_INFO arrive through the protocol`() = runTest {
        val rig = connectedRig()
        val info = rig.repo.deviceInfo.value!!
        assertEquals("simulated (in-app)", info.firmwareVersion)
        assertEquals(12, info.ecgCh2Gain)
    }

    @Test
    fun `two seconds of test signal stream continuously with no loss or errors`() = runTest {
        val rig = connectedRig()
        rig.repo.send(DeviceCommand.TEST_SIGNAL_ON)
        rig.repo.send(DeviceCommand.START_ECG)
        rig.repo.send(DeviceCommand.START_GSR)
        advanceTimeBy(2_000)
        runCurrent()

        val stats = rig.repo.streamStats.value
        assertTrue("ECG packets ${stats.ecgPackets}", stats.ecgPackets in 24L..25L)
        assertEquals(stats.ecgPackets * 10, stats.ecgSamples)
        assertEquals(0L, stats.ecgLostPackets)
        assertEquals(0L, stats.ecgLostSamples)
        assertEquals(0L, stats.decodeErrors)
        assertEquals(0L, stats.duplicatePackets)
        assertTrue("GSR samples ${stats.gsrSamples}", stats.gsrSamples >= 200)
        assertEquals(0L, stats.gsrLostSamples)

        // Consecutive sample indices across packets, and the datasheet test-signal levels.
        val indices = rig.ecg.flatMap { b -> b.ecgCounts.indices.map { b.firstSampleIndex + it } }
        assertEquals((1L..indices.size.toLong()).toList(), indices)
        assertTrue(rig.ecg.flatMap { it.ecgCounts }.all { it == 41_943 || it == -41_943 })
        assertTrue(rig.ecg.all { DataQualityFlag.TEST_SIGNAL in it.qualityFlags && DataQualityFlag.SIMULATED in it.qualityFlags })
        assertTrue(rig.gsr.all { DataQualityFlag.GSR_UNVALIDATED in it.qualityFlags && DataQualityFlag.SIMULATED in it.qualityFlags })
        val status = rig.repo.deviceStatus.value!!
        assertTrue(status.ecgStreaming && status.testSignalOn && status.gsrStreaming)
    }

    @Test
    fun `dropped packets and a malformed value are counted, not hidden`() = runTest {
        val rig = connectedRig()
        rig.repo.send(DeviceCommand.START_ECG)
        advanceTimeBy(400)
        rig.sim.dropNextEcgPackets = 2
        advanceTimeBy(400)
        rig.sim.injectRawValue(AimhCharacteristic.ECG_DATA, byteArrayOf(1, 1, 0))
        runCurrent()
        val stats = rig.repo.streamStats.value
        assertEquals(2L, stats.ecgLostPackets)
        assertEquals(20L, stats.ecgLostSamples)
        assertEquals(1L, stats.decodeErrors)
    }

    @Test
    fun `simulated link loss recovers through the reconnect policy`() = runTest {
        val rig = connectedRig()
        rig.repo.send(DeviceCommand.START_ECG)
        advanceTimeBy(400)
        rig.sim.injectLinkLoss()
        runCurrent()
        assertTrue(rig.repo.linkState.value is DeviceLinkState.Reconnecting)
        advanceTimeBy(1_000 + 301)
        assertTrue(rig.repo.linkState.value is DeviceLinkState.Connected)
        val before = rig.repo.streamStats.value.ecgPackets
        advanceTimeBy(400)
        assertTrue(rig.repo.streamStats.value.ecgPackets > before)
        assertEquals(0L, rig.repo.streamStats.value.ecgLostPackets)
    }

    @Test
    fun `the test signal cannot change while streaming, as on the firmware`() = runTest {
        val rig = connectedRig()
        rig.repo.send(DeviceCommand.START_ECG)
        rig.repo.send(DeviceCommand.TEST_SIGNAL_ON)
        advanceTimeBy(400)
        assertTrue(rig.ecg.isNotEmpty())
        assertTrue(rig.ecg.none { DataQualityFlag.TEST_SIGNAL in it.qualityFlags })
    }
}
