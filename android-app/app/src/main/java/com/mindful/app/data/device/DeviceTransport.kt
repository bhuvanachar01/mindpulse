package com.mindful.app.data.device

import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.LinkUnavailableReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import kotlinx.coroutines.flow.SharedFlow

/** The protocol characteristics a transport delivers values from. */
enum class AimhCharacteristic {
    DEVICE_INFO,
    STATUS,
    ECG_DATA,
    GSR_DATA
}

/**
 * Raw link to an AIMH device: BLE GATT, or the in-app simulator.
 *
 * A transport only moves bytes and reports link events. Decoding, gap
 * accounting and reconnection live in [DefaultDeviceLinkRepository], so the
 * simulator and real hardware run through exactly the same code.
 */
interface DeviceTransport {
    val kind: SensorSourceKind
    val events: SharedFlow<TransportEvent>

    /**
     * Events this transport could not deliver because [events]' buffer was full.
     * Never silently zero for a transport that can lose data: it is how the
     * repository and recorder learn about such loss.
     */
    val droppedEventCount: Long get() = 0L

    /** Null when usable now; otherwise why not. */
    fun unavailableReason(): LinkUnavailableReason?

    fun startScan()
    fun stopScan()

    /**
     * Opens the link and completes setup (services, MTU, DEVICE_INFO read,
     * notifications enabled). Suspends until ready or failed.
     */
    suspend fun connect(device: SensorDevice): ConnectOutcome

    /** Closes the link. Must not emit [TransportEvent.LinkLost]. */
    fun disconnect()

    suspend fun write(command: DeviceCommand): Boolean
}

sealed interface ConnectOutcome {
    data class Connected(val attMtu: Int) : ConnectOutcome
    data class Failed(val reason: String) : ConnectOutcome
}

sealed interface TransportEvent {
    data class DeviceFound(val device: SensorDevice) : TransportEvent
    data object ScanFinished : TransportEvent

    /** One characteristic value (read or notification), undecoded. */
    class Value(val characteristic: AimhCharacteristic, val bytes: ByteArray) : TransportEvent

    /** The link dropped without the user asking. */
    data class LinkLost(val reason: String) : TransportEvent
}

/** Maps a command to its protocol opcode (spec section 7). */
fun DeviceCommand.opcode(): Int = when (this) {
    DeviceCommand.INIT_ADS1292R -> 0x01
    DeviceCommand.START_ECG -> 0x02
    DeviceCommand.START_GSR -> 0x03
    DeviceCommand.STOP_ALL -> 0x04
    DeviceCommand.TEST_SIGNAL_ON -> 0x05
    DeviceCommand.TEST_SIGNAL_OFF -> 0x06
}
