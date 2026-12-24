package com.mindful.app.data.device

import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.core.time.WallClock
import com.mindful.app.data.device.protocol.AimhBleProtocol
import com.mindful.app.data.device.protocol.AimhPacket
import com.mindful.app.data.device.protocol.AimhPacketDecoder
import com.mindful.app.data.device.protocol.DecodeResult
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.data.di.BleTransport
import com.mindful.app.data.di.SimulatedTransport
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.LinkEndReason
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StreamStats
import com.mindful.app.domain.repository.DeviceLinkRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one place where protocol values become domain data, for every source.
 *
 * It decodes each value, rejects malformed ones whole (counted, never used),
 * applies the receiver rules for packet and sample gaps, carries every quality
 * flag through, and reconnects after an unexpected link loss with
 * [ReconnectPolicy]. It computes no physiology.
 *
 * Two output paths, deliberately different:
 * - [recorder]: lossless. Called synchronously, in packet order, for every
 *   accepted batch, plus every link boundary, malformed value, duplicate and
 *   transport overflow, so a recording never claims data it did not get.
 * - [ecgBatches] / [gsrBatches]: display only. Bounded with DROP_OLDEST, so a
 *   slow screen can never stall decoding; these may skip batches by design.
 */
@Singleton
class DefaultDeviceLinkRepository @Inject constructor(
    @SimulatedTransport private val simulatedTransport: DeviceTransport,
    @BleTransport private val bleTransport: DeviceTransport,
    @ApplicationScope private val scope: CoroutineScope,
    private val clock: WallClock,
    private val reconnectPolicy: ReconnectPolicy,
    private val recorder: SensorRecorder
) : DeviceLinkRepository {

    private val _source = MutableStateFlow(SensorSourceKind.SIMULATED)
    override val source: StateFlow<SensorSourceKind> = _source.asStateFlow()

    private val _linkState = MutableStateFlow<DeviceLinkState>(DeviceLinkState.Idle)
    override val linkState: StateFlow<DeviceLinkState> = _linkState.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<SensorDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<SensorDevice>> = _discoveredDevices.asStateFlow()

    private val _deviceInfo = MutableStateFlow<SensorDeviceInfo?>(null)
    override val deviceInfo: StateFlow<SensorDeviceInfo?> = _deviceInfo.asStateFlow()

    private val _deviceStatus = MutableStateFlow<SensorDeviceStatus?>(null)
    override val deviceStatus: StateFlow<SensorDeviceStatus?> = _deviceStatus.asStateFlow()

    private val _streamStats = MutableStateFlow(StreamStats())
    override val streamStats: StateFlow<StreamStats> = _streamStats.asStateFlow()

    // DISPLAY ONLY: may drop batches for a slow screen. Recording uses [recorder], which never drops.
    private val _ecgBatches = MutableSharedFlow<EcgSampleBatch>(
        extraBufferCapacity = BATCH_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val ecgBatches: SharedFlow<EcgSampleBatch> = _ecgBatches.asSharedFlow()

    private val _gsrBatches = MutableSharedFlow<GsrSampleBatch>(
        extraBufferCapacity = BATCH_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val gsrBatches: SharedFlow<GsrSampleBatch> = _gsrBatches.asSharedFlow()

    private val streamLock = Mutex()
    private val ecgTracker = StreamContinuityTracker()
    private val gsrTracker = StreamContinuityTracker()
    private val linkLost = Channel<String>(Channel.CONFLATED)

    private var linkJob: Job? = null
    private var currentDevice: SensorDevice? = null
    @Volatile private var userDisconnected = false
    private val droppedSeen = HashMap<SensorSourceKind, Long>()

    private val transport: DeviceTransport
        get() = if (_source.value == SensorSourceKind.SIMULATED) simulatedTransport else bleTransport

    init {
        listOf(simulatedTransport, bleTransport).forEach { t ->
            scope.launch {
                t.events.collect { event ->
                    if (t.kind == _source.value) {
                        checkTransportOverflow(t)
                        onEvent(event)
                    }
                }
            }
        }
    }

    override fun selectSource(kind: SensorSourceKind) {
        if (kind == _source.value) return
        val wasLinked = currentDevice
        closeLink()
        recorder.onLinkEnded(SegmentEndReason.SOURCE_CHANGED, null)
        _source.value = kind
        _discoveredDevices.value = emptyList()
        _linkState.value = if (wasLinked != null) {
            DeviceLinkState.Disconnected(wasLinked, LinkEndReason.SOURCE_CHANGED)
        } else {
            DeviceLinkState.Idle
        }
    }

    override fun startScan() {
        val t = transport
        t.unavailableReason()?.let {
            _linkState.value = DeviceLinkState.Unavailable(it)
            return
        }
        _discoveredDevices.value = emptyList()
        if (!isLinkActive()) _linkState.value = DeviceLinkState.Scanning
        t.startScan()
    }

    override fun stopScan() {
        transport.stopScan()
        if (_linkState.value == DeviceLinkState.Scanning) _linkState.value = DeviceLinkState.Idle
    }

    override fun connect(device: SensorDevice) {
        val t = transport
        t.unavailableReason()?.let {
            _linkState.value = DeviceLinkState.Unavailable(it)
            return
        }
        t.stopScan()
        linkJob?.cancel()
        userDisconnected = false
        currentDevice = device
        linkJob = scope.launch { runLink(t, device) }
    }

    override fun disconnect() {
        val device = currentDevice
        closeLink()
        recorder.onLinkEnded(SegmentEndReason.USER_DISCONNECTED, null)
        _linkState.value = DeviceLinkState.Disconnected(device, LinkEndReason.USER_DISCONNECTED)
    }

    override suspend fun send(command: DeviceCommand): Boolean {
        if (_linkState.value !is DeviceLinkState.Connected) return false
        return transport.write(command)
    }

    private fun closeLink() {
        userDisconnected = true
        linkJob?.cancel()
        linkJob = null
        transport.stopScan()
        transport.disconnect()
        currentDevice = null
    }

    private fun isLinkActive(): Boolean = when (_linkState.value) {
        is DeviceLinkState.Connecting, is DeviceLinkState.Connected, is DeviceLinkState.Reconnecting -> true
        else -> false
    }

    /** Connects, waits for link loss, and retries per [reconnectPolicy] until it gives up. */
    private suspend fun runLink(t: DeviceTransport, device: SensorDevice) {
        var retry = 0
        while (true) {
            _linkState.value = DeviceLinkState.Connecting(device, retry + 1)
            linkLost.tryReceive()   // discard a stale signal from a previous link
            startNewSegments()
            // Before connecting: the first notification may arrive before connect() returns.
            recorder.onLinkStarting(device, t.kind)
            val lastError = when (val outcome = t.connect(device)) {
                is ConnectOutcome.Connected -> {
                    retry = 0
                    _linkState.value = DeviceLinkState.Connected(device, outcome.attMtu)
                    linkLost.receive().also { recorder.onLinkEnded(SegmentEndReason.LINK_LOST, it) }
                }
                is ConnectOutcome.Failed -> outcome.reason
            }
            if (userDisconnected) return
            retry++
            val wait = reconnectPolicy.delayBefore(retry)
            if (wait == null) {
                t.disconnect()
                _linkState.value = DeviceLinkState.Disconnected(
                    device, LinkEndReason.RECONNECT_ATTEMPTS_EXHAUSTED, lastError
                )
                currentDevice = null
                return
            }
            _linkState.value = DeviceLinkState.Reconnecting(
                device, retry, reconnectPolicy.maxAttempts, wait, lastError
            )
            delay(wait)
        }
    }

    private suspend fun startNewSegments() = streamLock.withLock {
        ecgTracker.reset()
        gsrTracker.reset()
        _deviceStatus.value = null
        _deviceInfo.value = null   // read again on every connect; never carried from another link
    }

    /** Surfaces any events the transport had to drop since the last check. */
    private fun checkTransportOverflow(t: DeviceTransport) {
        val now = t.droppedEventCount
        val delta = now - (droppedSeen[t.kind] ?: 0L)
        if (delta > 0) {
            droppedSeen[t.kind] = now
            _streamStats.update { it.copy(transportOverflowEvents = it.transportOverflowEvents + delta) }
            recorder.onTransportOverflow(delta)
        }
    }

    private suspend fun onEvent(event: TransportEvent) {
        when (event) {
            is TransportEvent.DeviceFound -> _discoveredDevices.update { list ->
                list.filterNot { it.id == event.device.id } + event.device
            }
            TransportEvent.ScanFinished ->
                if (_linkState.value == DeviceLinkState.Scanning) _linkState.value = DeviceLinkState.Idle
            is TransportEvent.LinkLost -> linkLost.trySend(event.reason)
            is TransportEvent.Value -> onValue(event.characteristic, event.bytes)
        }
    }

    private suspend fun onValue(characteristic: AimhCharacteristic, bytes: ByteArray) {
        val result = AimhPacketDecoder.decode(bytes)
        if (result is DecodeResult.Failure) {
            countDecodeError("${result.code}: ${result.detail} ($characteristic)")
            return
        }
        val packet = (result as DecodeResult.Success).packet
        if (!packet.belongsTo(characteristic)) {
            countDecodeError("BAD_FIELD: ${packet::class.simpleName} packet on $characteristic")
            return
        }
        when (packet) {
            is AimhPacket.DeviceInfo -> packet.toDomain().let {
                _deviceInfo.value = it
                recorder.onDeviceInfo(it)
            }
            is AimhPacket.Status -> packet.toDomain().let {
                _deviceStatus.value = it
                recorder.onDeviceStatus(it)
            }
            is AimhPacket.Ecg -> onEcg(packet)
            is AimhPacket.Gsr -> onGsr(packet)
        }
    }

    private suspend fun onEcg(p: AimhPacket.Ecg) {
        val source = _source.value
        val batch = streamLock.withLock {
            val r = ecgTracker.accept(
                p.packetSeq, p.firstSampleIndex, p.sampleCount, p.firstSampleTimeUs,
                p.lastSampleOffsetUs, clock.nowMillis()
            )
            if (r !is StreamContinuityTracker.Result.Accepted) {
                _streamStats.update { it.copy(duplicatePackets = it.duplicatePackets + 1) }
                recorder.onDuplicatePacket()
                return@withLock null
            }
            _streamStats.update {
                it.copy(
                    ecgPackets = it.ecgPackets + 1,
                    ecgSamples = it.ecgSamples + p.sampleCount,
                    ecgInvalidSamples = it.ecgInvalidSamples + Integer.bitCount(p.invalidMask),
                    ecgLostPackets = it.ecgLostPackets + r.lostPackets,
                    ecgLostSamples = it.ecgLostSamples + r.lostSamples,
                    segments = ecgTracker.segments + gsrTracker.segments
                )
            }
            EcgSampleBatch(
                source = source,
                segment = ecgTracker.segments,
                firstSampleIndex = p.firstSampleIndex,
                ecgCounts = p.ecgCounts.orEmpty(),
                ch1Counts = p.ch1Counts,
                invalidMask = p.invalidMask,
                firstSampleDeviceTimeUs = p.firstSampleTimeUs,
                lastSampleOffsetUs = p.lastSampleOffsetUs,
                firstSampleWallClockMillis = r.firstSampleWallClockMillis,
                qualityFlags = qualityFlags(p.flags, source)
            ).also { recorder.onEcg(it, r.lostPackets, r.lostSamples) }   // lossless path, in order
        }
        batch?.let { _ecgBatches.emit(it) }   // display path
    }

    private suspend fun onGsr(p: AimhPacket.Gsr) {
        val source = _source.value
        val batch = streamLock.withLock {
            val r = gsrTracker.accept(
                p.packetSeq, p.firstSampleIndex, p.sampleCount, p.firstSampleTimeUs,
                p.lastSampleOffsetUs, clock.nowMillis()
            )
            if (r !is StreamContinuityTracker.Result.Accepted) {
                _streamStats.update { it.copy(duplicatePackets = it.duplicatePackets + 1) }
                recorder.onDuplicatePacket()
                return@withLock null
            }
            _streamStats.update {
                it.copy(
                    gsrPackets = it.gsrPackets + 1,
                    gsrSamples = it.gsrSamples + p.sampleCount,
                    gsrLostPackets = it.gsrLostPackets + r.lostPackets,
                    gsrLostSamples = it.gsrLostSamples + r.lostSamples,
                    segments = ecgTracker.segments + gsrTracker.segments
                )
            }
            GsrSampleBatch(
                source = source,
                segment = gsrTracker.segments,
                firstSampleIndex = p.firstSampleIndex,
                rawCounts = p.rawCounts,
                offsetsUs = p.offsetsUs,
                firstSampleDeviceTimeUs = p.firstSampleTimeUs,
                firstSampleWallClockMillis = r.firstSampleWallClockMillis,
                qualityFlags = qualityFlags(p.flags, source)
            ).also { recorder.onGsr(it, r.lostPackets, r.lostSamples) }   // lossless path, in order
        }
        batch?.let { _gsrBatches.emit(it) }   // display path
    }

    private fun countDecodeError(description: String) {
        recorder.onMalformedValue()
        _streamStats.update { it.copy(decodeErrors = it.decodeErrors + 1, lastDecodeError = description) }
    }

    private companion object {
        const val BATCH_BUFFER = 256

        fun AimhPacket.belongsTo(c: AimhCharacteristic): Boolean = when (this) {
            is AimhPacket.DeviceInfo -> c == AimhCharacteristic.DEVICE_INFO
            is AimhPacket.Status -> c == AimhCharacteristic.STATUS
            is AimhPacket.Ecg -> c == AimhCharacteristic.ECG_DATA
            is AimhPacket.Gsr -> c == AimhCharacteristic.GSR_DATA
        }

        fun qualityFlags(flags: Int, source: SensorSourceKind): Set<DataQualityFlag> = buildSet {
            if (source == SensorSourceKind.SIMULATED) add(DataQualityFlag.SIMULATED)
            if (flags and AimhBleProtocol.FLAG_TEST_SIGNAL != 0) add(DataQualityFlag.TEST_SIGNAL)
            if (flags and AimhBleProtocol.FLAG_RESPIRATION_UNVERIFIED != 0) add(DataQualityFlag.RESPIRATION_UNVERIFIED)
            if (flags and AimhBleProtocol.FLAG_LEAD_OFF_NOT_MONITORED != 0) add(DataQualityFlag.LEAD_OFF_NOT_MONITORED)
            if (flags and AimhBleProtocol.FLAG_GAP_BEFORE != 0) add(DataQualityFlag.GAP_BEFORE)
            if (flags and AimhBleProtocol.FLAG_GSR_UNVALIDATED != 0) add(DataQualityFlag.GSR_UNVALIDATED)
        }

        fun AimhPacket.DeviceInfo.toDomain() = SensorDeviceInfo(
            firmwareVersion = firmwareVersion,
            ecgNominalRateHz = ecgRateCentiHz / 100.0,
            ecgCh2Gain = ecgCh2Gain,
            ecgCh1Gain = ecgCh1Gain,
            ecgVrefMillivolts = ecgVrefMillivolts,
            gsrFullScaleMillivolts = gsrFullScaleMillivolts,
            gsrNominalRateHz = gsrRateHz,
            ads1292rRegisters = ads1292rRegisters
        )

        fun AimhPacket.Status.toDomain(): SensorDeviceStatus {
            fun has(bit: Int) = statusFlags and bit != 0
            return SensorDeviceStatus(
                ads1292rReady = has(AimhBleProtocol.STATUS_ADS1292R_READY),
                ecgStreaming = has(AimhBleProtocol.STATUS_ECG_STREAMING),
                testSignalOn = has(AimhBleProtocol.STATUS_TEST_SIGNAL),
                ads1115Ready = has(AimhBleProtocol.STATUS_ADS1115_READY),
                gsrStreaming = has(AimhBleProtocol.STATUS_GSR_STREAMING),
                drdyTimeout = has(AimhBleProtocol.STATUS_DRDY_TIMEOUT),
                leadOffNotMonitored = has(AimhBleProtocol.STATUS_LEAD_OFF_NOT_MONITORED),
                respirationUnverified = has(AimhBleProtocol.STATUS_RESPIRATION_UNVERIFIED),
                gsrUnvalidated = has(AimhBleProtocol.STATUS_GSR_UNVALIDATED),
                mtuTooSmall = has(AimhBleProtocol.STATUS_MTU_TOO_SMALL),
                ecgFrames = ecgFrames,
                ecgMissed = ecgMissed,
                ecgBadStatus = ecgBadStatus,
                gsrSamples = gsrSamples,
                gsrTimeouts = gsrTimeouts,
                blePacketsDropped = blePacketsDropped,
                attMtu = attMtu,
                controlRejected = controlRejected,
                deviceTimeUs = deviceTimeUs
            )
        }
    }
}
