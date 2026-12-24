package com.mindful.app.domain.repository

import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.DeviceLinkState
import com.mindful.app.domain.model.EcgSampleBatch
import com.mindful.app.domain.model.GsrSampleBatch
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StreamStats
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The link to the AIMH acquisition device, real (BLE) or simulated.
 *
 * It delivers raw, validated-format sample batches with their quality flags.
 * It derives no physiology: no heart rate, conductance or stress.
 */
interface DeviceLinkRepository {
    val source: StateFlow<SensorSourceKind>
    val linkState: StateFlow<DeviceLinkState>
    val discoveredDevices: StateFlow<List<SensorDevice>>
    val deviceInfo: StateFlow<SensorDeviceInfo?>
    val deviceStatus: StateFlow<SensorDeviceStatus?>
    val streamStats: StateFlow<StreamStats>
    val ecgBatches: SharedFlow<EcgSampleBatch>
    val gsrBatches: SharedFlow<GsrSampleBatch>

    /** Switches source. Any open link is closed first. */
    fun selectSource(kind: SensorSourceKind)

    fun startScan()
    fun stopScan()
    fun connect(device: SensorDevice)

    /** User-initiated: closes the link and does not reconnect. */
    fun disconnect()

    /** Writes one CONTROL opcode. Returns false if it could not be written. */
    suspend fun send(command: DeviceCommand): Boolean
}
