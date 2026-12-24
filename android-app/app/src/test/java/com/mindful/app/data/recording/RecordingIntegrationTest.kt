package com.mindful.app.data.recording

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.device.AimhCharacteristic
import com.mindful.app.data.device.DefaultDeviceLinkRepository
import com.mindful.app.data.device.FakeTransport
import com.mindful.app.data.device.ReconnectPolicy
import com.mindful.app.data.device.TransportEvent
import com.mindful.app.data.device.protocol.AimhPacket
import com.mindful.app.data.device.protocol.AimhPacketEncoder
import com.mindful.app.data.device.sim.SimulatedDeviceTransport
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The recorder fed by the real repository, from the simulator and from a scripted transport. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingIntegrationTest {

    private class Rig(scope: TestScope) {
        val clock = WallClock { scope.testScheduler.currentTime }
        val sim = SimulatedDeviceTransport(scope.backgroundScope, connectDelayMillis = 300)
        val ble = FakeTransport(SensorSourceKind.BLE_DEVICE)
        val recorder = SensorRecorder(clock)
        val repo = DefaultDeviceLinkRepository(
            sim, ble, scope.backgroundScope, clock, ReconnectPolicy(3, 1_000, 4_000), recorder
        )

        init {
            scope.runCurrent()
        }
    }

    private fun TestScope.streamingSimulator(): Rig {
        val rig = Rig(this)
        rig.recorder.start()
        rig.repo.connect(SimulatedDeviceTransport.DEVICE)
        advanceTimeBy(301)
        launch { rig.repo.send(DeviceCommand.START_ECG); rig.repo.send(DeviceCommand.START_GSR) }
        runCurrent()
        return rig
    }

    @Test
    fun `a slow screen loses display batches but the recording keeps every sample`() = runTest {
        val rig = streamingSimulator()
        var displayed = 0L
        backgroundScope.launch {
            rig.repo.ecgBatches.collect {   // a deliberately slow consumer
                displayed += it.ecgCounts.size
                delay(5_000)
            }
        }
        advanceTimeBy(60_000)   // one minute: about 750 packets
        runCurrent()
        val stats = rig.repo.streamStats.value
        val integrity = rig.recorder.summary.value.integrity
        assertTrue("received ${stats.ecgSamples}", stats.ecgSamples >= 7_400)
        assertEquals(stats.ecgSamples, integrity.ecgSamples)        // every received sample recorded
        assertEquals(stats.gsrSamples, integrity.gsrSamples)
        assertTrue("display saw $displayed", displayed < stats.ecgSamples)   // the display path did skip
        assertTrue(integrity.appLossless && integrity.streamComplete)
        val run = rig.recorder.snapshot()!!.segments.single().ecgRuns.single()
        assertEquals((1L..run.size.toLong()).toList(), run.sampleIndex.toList())   // contiguous, in order
    }

    @Test
    fun `dropped simulator packets appear as a recorded gap, not as data`() = runTest {
        val rig = streamingSimulator()
        advanceTimeBy(800)
        rig.sim.dropNextEcgPackets = 3
        advanceTimeBy(1_000)
        val r = rig.recorder.snapshot()!!
        val run = r.segments.single().ecgRuns.single()
        assertEquals(1, run.gaps.size)
        assertEquals(30L, run.gaps.single().lostSamples)
        assertEquals(r.integrity.ecgSamples, run.size.toLong())
        assertTrue(r.integrity.appLossless)
        assertFalse(r.integrity.streamComplete)
    }

    @Test
    fun `link loss and reconnect produce separate segments with the reason kept`() = runTest {
        val rig = streamingSimulator()
        advanceTimeBy(800)
        rig.sim.injectLinkLoss("radio dropped")
        runCurrent()
        advanceTimeBy(1_301)
        assertTrue(rig.repo.linkState.value is DeviceLinkState.Connected)
        advanceTimeBy(800)
        val r = rig.recorder.snapshot()!!
        assertEquals(2, r.segments.size)
        assertEquals(SegmentEndReason.LINK_LOST, r.segments[0].endReason)
        assertEquals("radio dropped", r.segments[0].endDetail)
        assertTrue(r.segments.all { it.source == SensorSourceKind.SIMULATED && it.ecgRuns.isNotEmpty() })
        assertEquals("simulated (in-app)", r.segments[1].deviceInfo?.firmwareVersion)
        assertEquals(1, r.integrity.linkLosses)
    }

    @Test
    fun `malformed values during a recording are counted and break the lossless claim`() = runTest {
        val rig = streamingSimulator()
        advanceTimeBy(400)
        rig.sim.injectRawValue(AimhCharacteristic.ECG_DATA, byteArrayOf(1, 1, 0))
        runCurrent()
        val i = rig.recorder.summary.value.integrity
        assertEquals(1L, i.malformedValues)
        assertFalse(i.appLossless)
    }

    @Test
    fun `transport overflow is surfaced to stats and recording`() = runTest {
        val rig = Rig(this)
        rig.recorder.start()
        rig.repo.selectSource(SensorSourceKind.BLE_DEVICE)
        val device = SensorDevice("AA:BB:CC:DD:EE:FF", "AIMH-0C6C", SensorSourceKind.BLE_DEVICE)
        rig.repo.connect(device)
        runCurrent()
        rig.ble.droppedEventCount = 4   // the BLE callback could not buffer four values
        rig.ble.push(TransportEvent.Value(AimhCharacteristic.ECG_DATA, ecgPacket(0, 1)))
        runCurrent()
        assertEquals(4L, rig.repo.streamStats.value.transportOverflowEvents)
        assertEquals(4L, rig.recorder.summary.value.integrity.transportOverflowEvents)
        assertFalse(rig.recorder.summary.value.integrity.appLossless)
        assertEquals(device.id, rig.recorder.snapshot()!!.segments.single().deviceId)
    }

    @Test
    fun `assembled sessions from the simulator are marked simulated and refused for inference`() = runTest {
        val rig = streamingSimulator()
        advanceTimeBy(65_000)
        rig.recorder.stop()
        val sessions = rig.recorder.assembleEcgSessions()
        assertEquals(1, sessions.size)
        val s = sessions.single()
        assertEquals(SensorSourceKind.SIMULATED, s.source)
        assertFalse(s.eligibility.eligibleForInference)
        assertTrue(s.eligibility.reasons.contains("simulated data is never processed for inference"))
        assertTrue(s.eligibility.reasons.any { it.startsWith("sampling rate 125 Hz is not supported") })
        assertFalse(s.eligibility.shorterThanOneWindow)
    }

    private fun ecgPacket(seq: Long, firstIndex: Long) = AimhPacketEncoder.encode(
        AimhPacket.Ecg(4, seq, firstIndex, 1_000_000, 72_000, 0x01, 0, List(10) { it }, null)
    )
}
