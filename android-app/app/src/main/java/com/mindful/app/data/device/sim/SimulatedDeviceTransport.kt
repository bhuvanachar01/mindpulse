package com.mindful.app.data.device.sim

import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.data.device.AimhCharacteristic
import com.mindful.app.data.device.ConnectOutcome
import com.mindful.app.data.device.DeviceTransport
import com.mindful.app.data.device.TransportEvent
import com.mindful.app.data.device.protocol.AimhBleProtocol
import com.mindful.app.data.device.protocol.AimhPacket
import com.mindful.app.data.device.protocol.AimhPacketEncoder
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.LinkUnavailableReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * An AIMH device simulated inside the app, speaking protocol v1 byte for byte:
 * every value is built with [AimhPacketEncoder] and goes through the same
 * decoder, gap tracking and reconnection as real hardware.
 *
 * It exists so the app can be developed and tested without electrodes or a live
 * sensor. Its samples are synthetic and never a measurement:
 * - ECG with the test signal on: the ADS1292R internal test signal's shape,
 *   a 1 Hz square wave of +/-41,943 counts (VREF/2400 at gain 12, datasheet).
 * - ECG with the test signal off: a plainly artificial pulse train.
 * - GSR: a slow synthetic sine around 960 counts.
 * The repository marks every batch from this source SIMULATED.
 */
@Singleton
class SimulatedDeviceTransport(
    private val scope: CoroutineScope,
    private val connectDelayMillis: Long
) : DeviceTransport {

    @Inject
    constructor(@ApplicationScope scope: CoroutineScope) : this(scope, DEFAULT_CONNECT_DELAY_MILLIS)

    override val kind: SensorSourceKind = SensorSourceKind.SIMULATED

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 1024)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val state = Mutex()
    @Volatile
    private var connected = false
    private var generator: Job? = null

    // Simulated firmware state, guarded by [state].
    private var adsReady = false
    private var testSignal = false
    private var ecgStreaming = false
    private var gsrStreaming = false
    private var deviceTimeUs = BOOT_OFFSET_US
    private var ecgSeq = 0L
    private var ecgNextIndex = 1L
    private var ecgStartUs = 0L
    private var gsrSeq = 0L
    private var gsrNextIndex = 0L
    private var gsrStartUs = 0L
    private val gsrPending = ArrayList<Pair<Int, Long>>()   // raw counts, device time
    private var statusSeq = 0L
    private var lastStatusUs = 0L
    private var packetsDropped = 0L

    /** Fault injection: the next N ECG packets are built but not delivered. */
    @Volatile
    var dropNextEcgPackets: Int = 0

    override fun unavailableReason(): LinkUnavailableReason? = null

    override fun startScan() {
        scope.launch {
            delay(SCAN_DELAY_MILLIS)
            _events.emit(TransportEvent.DeviceFound(DEVICE))
            _events.emit(TransportEvent.ScanFinished)
        }
    }

    override fun stopScan() = Unit

    override suspend fun connect(device: SensorDevice): ConnectOutcome {
        delay(connectDelayMillis)
        state.withLock { connected = true }
        _events.emit(TransportEvent.Value(AimhCharacteristic.DEVICE_INFO, AimhPacketEncoder.encode(DEVICE_INFO)))
        generator?.cancel()
        generator = scope.launch { generate() }
        return ConnectOutcome.Connected(SIMULATED_MTU)
    }

    override fun disconnect() {
        generator?.cancel()
        generator = null
        connected = false
    }

    /** Drops the link as if the radio connection were lost. */
    suspend fun injectLinkLoss(reason: String = "simulated link loss") {
        disconnect()
        _events.emit(TransportEvent.LinkLost(reason))
    }

    /** Delivers arbitrary bytes on a characteristic, e.g. a malformed packet. */
    suspend fun injectRawValue(characteristic: AimhCharacteristic, bytes: ByteArray) {
        _events.emit(TransportEvent.Value(characteristic, bytes))
    }

    override suspend fun write(command: DeviceCommand): Boolean {
        val flushed = state.withLock {
            if (!connected) return false
            when (command) {
                DeviceCommand.INIT_ADS1292R -> {
                    adsReady = true; testSignal = false; ecgStreaming = false
                }
                DeviceCommand.START_ECG -> {
                    adsReady = true; ecgStreaming = true
                    ecgSeq = 0; ecgNextIndex = 1; ecgStartUs = deviceTimeUs
                }
                DeviceCommand.START_GSR -> {
                    gsrStreaming = true
                    gsrSeq = 0; gsrNextIndex = 0; gsrStartUs = deviceTimeUs
                    gsrPending.clear()
                }
                DeviceCommand.STOP_ALL -> {
                    ecgStreaming = false; gsrStreaming = false
                    return@withLock gsrPacket()   // the firmware sends a partly filled packet on stop
                }
                // Like the firmware: the test signal only changes while not streaming.
                DeviceCommand.TEST_SIGNAL_ON -> if (!ecgStreaming) { adsReady = true; testSignal = true }
                DeviceCommand.TEST_SIGNAL_OFF -> if (!ecgStreaming) testSignal = false
            }
            null
        }
        flushed?.let { _events.emit(it) }
        return true
    }

    /** Runs until cancelled (disconnect or link loss); `delay` is the cancellation point. */
    private suspend fun generate() {
        while (true) {
            delay(TICK_MILLIS)
            val out = state.withLock {
                if (!connected) return
                deviceTimeUs += TICK_MILLIS * 1000
                buildList {
                    if (ecgStreaming) ecgPacket()?.let { add(it) }
                    if (gsrStreaming) addAll(gsrPackets())
                    if (deviceTimeUs - lastStatusUs >= STATUS_PERIOD_US) {
                        lastStatusUs = deviceTimeUs
                        add(statusValue())
                    }
                }
            }
            out.forEach { _events.emit(it) }
        }
    }

    /** One packet of [ECG_PER_PACKET] samples per tick (80 ms at 125 Hz). */
    private fun ecgPacket(): TransportEvent? {
        val first = ecgNextIndex
        val ecg = (0 until ECG_PER_PACKET).map { ecgSample(first + it) }
        ecgNextIndex += ECG_PER_PACKET
        val packet = AimhPacket.Ecg(
            flags = (if (testSignal) AimhBleProtocol.FLAG_TEST_SIGNAL else 0) or
                AimhBleProtocol.FLAG_RESPIRATION_UNVERIFIED or AimhBleProtocol.FLAG_LEAD_OFF_NOT_MONITORED,
            packetSeq = ecgSeq++,
            firstSampleIndex = first,
            firstSampleTimeUs = ecgStartUs + (first - 1) * ECG_PERIOD_US,
            lastSampleOffsetUs = (ECG_PER_PACKET - 1) * ECG_PERIOD_US,
            channelMask = 0x03,
            invalidMask = 0,
            ecgCounts = ecg,
            ch1Counts = List(ECG_PER_PACKET) { 0 }
        )
        if (dropNextEcgPackets > 0) {
            dropNextEcgPackets--
            packetsDropped++
            return null
        }
        return TransportEvent.Value(AimhCharacteristic.ECG_DATA, AimhPacketEncoder.encode(packet))
    }

    private fun ecgSample(index: Long): Int {
        val k = (index - 1)
        return if (testSignal) {
            if (k % TEST_SIGNAL_PERIOD_SAMPLES < TEST_SIGNAL_PERIOD_SAMPLES / 2) TEST_SIGNAL_COUNTS else -TEST_SIGNAL_COUNTS
        } else {
            // Artificial triangular pulse every 100 samples: plumbing test data, not an ECG.
            val phase = (k % 100).toInt()
            if (phase < 5) PULSE_COUNTS * (5 - kotlin.math.abs(phase - 2) * 2) / 5 else 0
        }
    }

    private fun gsrPackets(): List<TransportEvent> {
        while (gsrStartUs + gsrNextIndex * GSR_PERIOD_US <= deviceTimeUs) {
            val t = gsrStartUs + gsrNextIndex * GSR_PERIOD_US
            val raw = (GSR_BASELINE_COUNTS + GSR_AMPLITUDE_COUNTS * sin(2 * PI * t / GSR_SINE_PERIOD_US)).roundToInt()
            gsrPending += raw to t
            gsrNextIndex++
        }
        val out = ArrayList<TransportEvent>()
        while (gsrPending.size >= GSR_PER_PACKET) out += gsrPacket(GSR_PER_PACKET)!!
        return out
    }

    private fun gsrPacket(count: Int = gsrPending.size): TransportEvent? {
        if (count == 0) return null
        val samples = gsrPending.take(count)
        repeat(count) { gsrPending.removeAt(0) }
        val t0 = samples.first().second
        val offsets = samples.map { (it.second - t0) / AimhBleProtocol.GSR_TIME_UNIT_US * AimhBleProtocol.GSR_TIME_UNIT_US }
        val packet = AimhPacket.Gsr(
            flags = AimhBleProtocol.FLAG_GSR_UNVALIDATED,
            packetSeq = gsrSeq++,
            firstSampleIndex = (t0 - gsrStartUs) / GSR_PERIOD_US,
            firstSampleTimeUs = t0,
            lastSampleOffsetUs = offsets.last(),
            channelMask = 0x01,
            invalidMask = 0,
            rawCounts = samples.map { it.first },
            offsetsUs = offsets
        )
        return TransportEvent.Value(AimhCharacteristic.GSR_DATA, AimhPacketEncoder.encode(packet))
    }

    private fun statusValue(): TransportEvent {
        val flags = (if (adsReady) AimhBleProtocol.STATUS_ADS1292R_READY else 0) or
            (if (ecgStreaming) AimhBleProtocol.STATUS_ECG_STREAMING else 0) or
            (if (testSignal) AimhBleProtocol.STATUS_TEST_SIGNAL else 0) or
            (if (gsrStreaming) AimhBleProtocol.STATUS_ADS1115_READY or AimhBleProtocol.STATUS_GSR_STREAMING else 0) or
            AimhBleProtocol.STATUS_LEAD_OFF_NOT_MONITORED or AimhBleProtocol.STATUS_RESPIRATION_UNVERIFIED or
            AimhBleProtocol.STATUS_GSR_UNVALIDATED
        val status = AimhPacket.Status(
            statusFlags = flags,
            statusSeq = statusSeq++,
            deviceTimeUs = deviceTimeUs,
            ecgFrames = ecgNextIndex - 1,
            ecgMissed = 0,
            ecgBadStatus = 0,
            gsrSamples = gsrNextIndex,
            gsrTimeouts = 0,
            blePacketsDropped = packetsDropped,
            attMtu = SIMULATED_MTU,
            controlRejected = 0
        )
        return TransportEvent.Value(AimhCharacteristic.STATUS, AimhPacketEncoder.encode(status))
    }

    companion object {
        val DEVICE = SensorDevice(id = "simulated", name = "AIMH simulated device", source = SensorSourceKind.SIMULATED)

        const val DEFAULT_CONNECT_DELAY_MILLIS = 300L
        const val SCAN_DELAY_MILLIS = 200L
        const val TICK_MILLIS = 80L
        const val ECG_PER_PACKET = 10
        const val ECG_PERIOD_US = 8_000L
        const val GSR_PER_PACKET = 10
        const val GSR_PERIOD_US = 9_400L
        const val STATUS_PERIOD_US = 1_000_000L
        const val SIMULATED_MTU = 185
        const val TEST_SIGNAL_COUNTS = 41_943
        const val TEST_SIGNAL_PERIOD_SAMPLES = 125L
        const val PULSE_COUNTS = 12_000
        const val GSR_BASELINE_COUNTS = 960
        const val GSR_AMPLITUDE_COUNTS = 80
        const val GSR_SINE_PERIOD_US = 20_000_000.0
        private const val BOOT_OFFSET_US = 1_000_000L

        private val DEVICE_INFO = AimhPacket.DeviceInfo(
            ecgRateCentiHz = 12_500,
            ecgCh2Gain = 12,
            ecgCh1Gain = 4,
            ecgVrefMillivolts = 2_420,
            gsrFullScaleMillivolts = 4_096,
            gsrRateHz = 128,
            gsrAds1115Input = 0,
            gsrAds1115Address = 0x48,
            ads1292rRegisters = listOf(0x00, 0xA0, 0x40, 0x60, 0xF2, 0x03),
            ecgSamplesPerPacket = ECG_PER_PACKET,
            gsrSamplesPerPacket = GSR_PER_PACKET,
            firmwareVersion = "simulated (in-app)"
        )
    }
}
