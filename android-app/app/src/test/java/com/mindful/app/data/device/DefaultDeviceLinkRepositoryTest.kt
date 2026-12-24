package com.mindful.app.data.device

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.device.protocol.AimhBleProtocol
import com.mindful.app.data.device.protocol.AimhPacket
import com.mindful.app.data.device.protocol.AimhPacketEncoder
import com.mindful.app.data.device.protocol.AimhPacketCodecTest
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.LinkEndReason
import com.mindful.app.domain.model.LinkUnavailableReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultDeviceLinkRepositoryTest {

    private val sim = FakeTransport(SensorSourceKind.SIMULATED)
    private val ble = FakeTransport(SensorSourceKind.BLE_DEVICE)
    private val device = SensorDevice("AA:BB:CC:DD:EE:FF", "AIMH-0C6C", SensorSourceKind.BLE_DEVICE, -60)

    private fun TestScope.repository(policy: ReconnectPolicy = ReconnectPolicy(3, 1_000, 4_000)) =
        DefaultDeviceLinkRepository(
            sim, ble, backgroundScope, WallClock { testScheduler.currentTime }, policy,
            SensorRecorder(WallClock { testScheduler.currentTime })
        ).also { runCurrent() }   // start the event collectors

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun ecgPacket(seq: Long, firstIndex: Long, flags: Int = AimhBleProtocol.FLAG_LEAD_OFF_NOT_MONITORED) =
        AimhPacketEncoder.encode(
            AimhPacket.Ecg(
                flags = flags, packetSeq = seq, firstSampleIndex = firstIndex,
                firstSampleTimeUs = 1_000_000L + (firstIndex - 1) * 8_000, lastSampleOffsetUs = 72_000,
                channelMask = 0x01, invalidMask = 0, ecgCounts = List(10) { it * 100 }, ch1Counts = null
            )
        )

    private suspend fun FakeTransport.ecg(bytes: ByteArray) = push(TransportEvent.Value(AimhCharacteristic.ECG_DATA, bytes))

    @Test
    fun `connect reaches Connected with the negotiated MTU`() = runTest {
        val repo = repository()
        repo.selectSource(SensorSourceKind.BLE_DEVICE)
        repo.connect(device)
        runCurrent()
        assertEquals(DeviceLinkState.Connected(device, 185), repo.linkState.value)
        assertFalse((repo.linkState.value as DeviceLinkState.Connected).mtuTooSmall)
    }

    @Test
    fun `an MTU below the protocol minimum is reported`() = runTest {
        val repo = repository()
        repo.selectSource(SensorSourceKind.BLE_DEVICE)
        ble.connectOutcomes += ConnectOutcome.Connected(23)
        repo.connect(device)
        runCurrent()
        assertTrue((repo.linkState.value as DeviceLinkState.Connected).mtuTooSmall)
    }

    @Test
    fun `golden ECG packet becomes a batch with every quality flag and counted invalid sample`() = runTest {
        val repo = repository()
        val batches = mutableListOf<EcgSampleBatch>()
        backgroundScope.launch { repo.ecgBatches.toList(batches) }
        repo.connect(device)
        runCurrent()
        sim.ecg(hex(AimhPacketCodecTest.GOLDEN_ECG))
        runCurrent()

        val b = batches.single()
        assertEquals(listOf(40_668, 0), b.ecgCounts)
        assertTrue(b.isValid(0))
        assertFalse(b.isValid(1))
        assertEquals(
            setOf(
                DataQualityFlag.SIMULATED, DataQualityFlag.TEST_SIGNAL,
                DataQualityFlag.RESPIRATION_UNVERIFIED, DataQualityFlag.LEAD_OFF_NOT_MONITORED
            ),
            b.qualityFlags
        )
        val stats = repo.streamStats.value
        assertEquals(1L, stats.ecgPackets)
        assertEquals(2L, stats.ecgSamples)
        assertEquals(1L, stats.ecgInvalidSamples)
    }

    @Test
    fun `malformed and misrouted packets are counted and never delivered`() = runTest {
        val repo = repository()
        val batches = mutableListOf<EcgSampleBatch>()
        backgroundScope.launch { repo.ecgBatches.toList(batches) }
        repo.connect(device)
        runCurrent()
        sim.ecg(hex(AimhPacketCodecTest.GOLDEN_ECG).copyOf(39))
        runCurrent()
        assertEquals(1L, repo.streamStats.value.decodeErrors)
        assertTrue(repo.streamStats.value.lastDecodeError!!.startsWith("LENGTH_MISMATCH"))

        sim.push(TransportEvent.Value(AimhCharacteristic.ECG_DATA, hex(AimhPacketCodecTest.GOLDEN_GSR)))
        runCurrent()
        assertEquals(2L, repo.streamStats.value.decodeErrors)
        assertTrue(repo.streamStats.value.lastDecodeError!!.startsWith("BAD_FIELD"))
        assertTrue(batches.isEmpty())
    }

    @Test
    fun `sequence gaps count lost packets and samples, duplicates are dropped`() = runTest {
        val repo = repository()
        repo.connect(device)
        runCurrent()
        sim.ecg(ecgPacket(0, 1))
        sim.ecg(ecgPacket(1, 11))
        sim.ecg(ecgPacket(1, 11))   // duplicate
        sim.ecg(ecgPacket(4, 41))   // packets 2 and 3 lost
        runCurrent()
        val s = repo.streamStats.value
        assertEquals(3L, s.ecgPackets)
        assertEquals(2L, s.ecgLostPackets)
        assertEquals(20L, s.ecgLostSamples)
        assertEquals(1L, s.duplicatePackets)
    }

    @Test
    fun `status and device info are mapped to the domain`() = runTest {
        val repo = repository()
        repo.connect(device)
        runCurrent()
        sim.push(TransportEvent.Value(AimhCharacteristic.STATUS, hex(AimhPacketCodecTest.GOLDEN_STATUS)))
        sim.push(TransportEvent.Value(AimhCharacteristic.DEVICE_INFO, hex(AimhPacketCodecTest.GOLDEN_DEVICE_INFO)))
        runCurrent()
        assertNotNull(repo.deviceStatus.value)
        val status = repo.deviceStatus.value!!
        assertTrue(status.ads1292rReady && status.ecgStreaming && status.gsrStreaming)
        assertTrue(status.leadOffNotMonitored && status.respirationUnverified && status.gsrUnvalidated)
        assertFalse(status.testSignalOn)
        assertEquals(7_484L, status.ecgFrames)
        val info = repo.deviceInfo.value!!
        assertEquals(125.0, info.ecgNominalRateHz, 0.0)
        assertEquals("aimh-esp32s3-acq 0.2.0-ble", info.firmwareVersion)
    }

    @Test
    fun `unexpected link loss reconnects with backoff and starts a new segment`() = runTest {
        val repo = repository()
        repo.connect(device)
        runCurrent()
        sim.ecg(ecgPacket(0, 1))
        runCurrent()

        sim.push(TransportEvent.LinkLost("GATT status 8"))
        runCurrent()
        val reconnecting = repo.linkState.value as DeviceLinkState.Reconnecting
        assertEquals(1, reconnecting.attempt)
        assertEquals(1_000L, reconnecting.delayMillis)
        assertEquals("GATT status 8", reconnecting.lastError)

        advanceTimeBy(1_001)
        assertTrue(repo.linkState.value is DeviceLinkState.Connected)
        assertEquals(2, sim.connectCalls)

        // The outage is not counted as loss: the next packet starts a new segment.
        sim.ecg(ecgPacket(60, 601))
        runCurrent()
        assertEquals(0L, repo.streamStats.value.ecgLostPackets)
        assertEquals(0L, repo.streamStats.value.ecgLostSamples)
        assertEquals(2, repo.streamStats.value.segments)
    }

    @Test
    fun `reconnection gives up after the policy's attempts`() = runTest {
        val repo = repository()
        repo.connect(device)
        runCurrent()
        repeat(3) { sim.connectOutcomes += ConnectOutcome.Failed("device not found") }
        sim.push(TransportEvent.LinkLost("timeout"))
        runCurrent()
        advanceTimeBy(1_001)   // retry 1 fails -> wait 2 s
        assertEquals(2, (repo.linkState.value as DeviceLinkState.Reconnecting).attempt)
        advanceTimeBy(2_001)   // retry 2 fails -> wait 4 s
        advanceTimeBy(4_001)   // retry 3 fails -> no attempts left
        val end = repo.linkState.value as DeviceLinkState.Disconnected
        assertEquals(LinkEndReason.RECONNECT_ATTEMPTS_EXHAUSTED, end.reason)
        assertEquals("device not found", end.detail)
        assertEquals(4, sim.connectCalls)
    }

    @Test
    fun `user disconnect never reconnects`() = runTest {
        val repo = repository()
        repo.connect(device)
        runCurrent()
        repo.disconnect()
        sim.push(TransportEvent.LinkLost("late callback"))
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(DeviceLinkState.Disconnected(device, LinkEndReason.USER_DISCONNECTED), repo.linkState.value)
        assertEquals(1, sim.connectCalls)
        assertEquals(1, sim.disconnectCalls)
    }

    @Test
    fun `unavailable Bluetooth is reported instead of scanning or connecting`() = runTest {
        val repo = repository()
        repo.selectSource(SensorSourceKind.BLE_DEVICE)
        ble.unavailable = LinkUnavailableReason.PERMISSION_MISSING
        repo.startScan()
        assertEquals(DeviceLinkState.Unavailable(LinkUnavailableReason.PERMISSION_MISSING), repo.linkState.value)
        assertEquals(0, ble.scanCalls)
        repo.connect(device)
        runCurrent()
        assertEquals(0, ble.connectCalls)
    }

    @Test
    fun `commands are written only while connected`() = runTest {
        val repo = repository()
        assertFalse(repo.send(DeviceCommand.START_ECG))
        repo.connect(device)
        runCurrent()
        assertTrue(repo.send(DeviceCommand.START_ECG))
        assertEquals(listOf(DeviceCommand.START_ECG), sim.written)
    }

    @Test
    fun `changing source closes the open link and ignores the old transport's events`() = runTest {
        val repo = repository()
        repo.connect(device)
        runCurrent()
        repo.selectSource(SensorSourceKind.BLE_DEVICE)
        assertEquals(1, sim.disconnectCalls)
        assertEquals(LinkEndReason.SOURCE_CHANGED, (repo.linkState.value as DeviceLinkState.Disconnected).reason)
        sim.ecg(ecgPacket(0, 1))
        runCurrent()
        assertEquals(0L, repo.streamStats.value.ecgPackets)
    }
}
