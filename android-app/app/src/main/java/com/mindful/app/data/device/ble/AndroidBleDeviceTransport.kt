package com.mindful.app.data.device.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.core.permission.BlePermissions
import com.mindful.app.data.device.AimhCharacteristic
import com.mindful.app.data.device.ConnectOutcome
import com.mindful.app.data.device.DeviceTransport
import com.mindful.app.data.device.TransportEvent
import com.mindful.app.data.device.opcode
import com.mindful.app.data.device.protocol.AimhBleProtocol
import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.LinkUnavailableReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * BLE GATT client for the AIMH device (protocol v1).
 *
 * Android allows one GATT operation in flight, so every operation goes through
 * [gattOp], which waits for its callback before the next starts. Notification
 * values are copied and emitted undecoded; the repository decodes them.
 *
 * NOT YET TESTED against real hardware: the firmware's BLE build has not been
 * flashed and no phone link has been exercised (see the protocol spec's status).
 */
@SuppressLint("MissingPermission")   // every entry point checks unavailableReason() first
@Singleton
class AndroidBleDeviceTransport @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope
) : DeviceTransport {

    override val kind: SensorSourceKind = SensorSourceKind.BLE_DEVICE

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 1024)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    // BLE callbacks cannot suspend. A value that does not fit the buffer is
    // counted here (reported as data loss), never dropped silently.
    private val droppedValues = AtomicLong()
    override val droppedEventCount: Long get() = droppedValues.get()

    private fun deliverValue(event: TransportEvent.Value) {
        if (!_events.tryEmit(event)) droppedValues.incrementAndGet()
    }

    /** Link loss must reach the repository even when the buffer is full. */
    private fun deliverLinkLost(event: TransportEvent.LinkLost) {
        if (!_events.tryEmit(event)) scope.launch { _events.emit(event) }
    }

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val gattLock = Mutex()
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var pending: CompletableDeferred<GattResult>? = null
    @Volatile private var pendingKind: OpKind? = null
    @Volatile private var ready = false
    @Volatile private var userClosing = false
    private var scanCallback: ScanCallback? = null
    private var scanTimeout: Job? = null

    override fun unavailableReason(): LinkUnavailableReason? = when {
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) || adapter == null ->
            LinkUnavailableReason.BLUETOOTH_NOT_SUPPORTED
        !BlePermissions.granted(context) -> LinkUnavailableReason.PERMISSION_MISSING
        adapter?.isEnabled != true -> LinkUnavailableReason.BLUETOOTH_OFF
        else -> null
    }

    override fun startScan() {
        if (unavailableReason() != null) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        stopScan()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: DEFAULT_DEVICE_NAME
                _events.tryEmit(
                    TransportEvent.DeviceFound(
                        SensorDevice(result.device.address, name, SensorSourceKind.BLE_DEVICE, result.rssi)
                    )
                )
            }

            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
                _events.tryEmit(TransportEvent.ScanFinished)
            }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(AimhBleProtocol.SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(listOf(filter), settings, callback)
        } catch (e: SecurityException) {
            _events.tryEmit(TransportEvent.ScanFinished)
            return
        }
        scanCallback = callback
        scanTimeout = scope.launch {
            delay(SCAN_WINDOW_MILLIS)
            stopScan()
        }
    }

    override fun stopScan() {
        scanTimeout?.cancel()
        scanTimeout = null
        val callback = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (_: SecurityException) {
        } catch (_: IllegalStateException) {   // adapter turned off meanwhile
        }
        _events.tryEmit(TransportEvent.ScanFinished)
    }

    override suspend fun connect(device: SensorDevice): ConnectOutcome {
        unavailableReason()?.let { return ConnectOutcome.Failed("unavailable: $it") }
        val remote = try {
            adapter!!.getRemoteDevice(device.id)
        } catch (e: IllegalArgumentException) {
            return ConnectOutcome.Failed("invalid device address")
        }
        closeGatt()
        userClosing = false
        ready = false
        return try {
            withTimeout(CONNECT_TIMEOUT_MILLIS) { setUp(remote) }
        } catch (e: TimeoutCancellationException) {
            closeGatt()
            ConnectOutcome.Failed("connection setup timed out")
        } catch (e: GattFailure) {
            closeGatt()
            ConnectOutcome.Failed(e.message ?: "GATT failure")
        } catch (e: SecurityException) {
            closeGatt()
            ConnectOutcome.Failed("Bluetooth permission was revoked")
        } catch (e: CancellationException) {
            closeGatt()
            throw e
        }
    }

    private suspend fun setUp(remote: BluetoothDevice): ConnectOutcome {
        gattOp(OpKind.CONNECT, "connect") {
            gatt = remote.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            gatt != null
        }
        val g = gatt ?: throw GattFailure("connect returned no GATT")
        gattOp(OpKind.DISCOVER, "discover services") { g.discoverServices() }
        val mtu = gattOp(OpKind.MTU, "request MTU") { g.requestMtu(AimhBleProtocol.REQUESTED_ATT_MTU) }.mtu

        val service = g.getService(AimhBleProtocol.SERVICE_UUID)
            ?: throw GattFailure("device does not offer the AIMH service")
        fun ch(uuid: UUID) = service.getCharacteristic(uuid)
            ?: throw GattFailure("AIMH characteristic $uuid missing")
        val info = ch(AimhBleProtocol.DEVICE_INFO_UUID)
        val notifying = listOf(
            ch(AimhBleProtocol.STATUS_UUID), ch(AimhBleProtocol.ECG_DATA_UUID), ch(AimhBleProtocol.GSR_DATA_UUID)
        )
        ch(AimhBleProtocol.CONTROL_UUID)

        val infoBytes = gattOp(OpKind.READ, "read DEVICE_INFO") { g.readCharacteristic(info) }.value
            ?: throw GattFailure("DEVICE_INFO read returned no value")
        _events.emit(TransportEvent.Value(AimhCharacteristic.DEVICE_INFO, infoBytes))

        for (c in notifying) {
            if (!g.setCharacteristicNotification(c, true)) throw GattFailure("cannot enable notifications on ${c.uuid}")
            val cccd = c.getDescriptor(AimhBleProtocol.CCCD_UUID)
                ?: throw GattFailure("no CCCD on ${c.uuid}")
            gattOp(OpKind.DESCRIPTOR_WRITE, "subscribe ${c.uuid}") {
                writeDescriptor(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }
        ready = true
        return ConnectOutcome.Connected(mtu)
    }

    override fun disconnect() {
        userClosing = true
        ready = false
        closeGatt()
    }

    override suspend fun write(command: DeviceCommand): Boolean {
        val g = gatt ?: return false
        if (!ready) return false
        val control = g.getService(AimhBleProtocol.SERVICE_UUID)
            ?.getCharacteristic(AimhBleProtocol.CONTROL_UUID) ?: return false
        val value = byteArrayOf(command.opcode().toByte())
        return try {
            gattOp(OpKind.CHARACTERISTIC_WRITE, "write CONTROL") { writeCharacteristic(g, control, value) }
            true
        } catch (e: GattFailure) {
            false
        } catch (e: TimeoutCancellationException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    /** Runs one GATT operation and waits for its callback. */
    private suspend fun gattOp(kind: OpKind, what: String, start: () -> Boolean): GattResult.Ok =
        gattLock.withLock {
            val done = CompletableDeferred<GattResult>()
            pendingKind = kind
            pending = done
            try {
                if (!start()) throw GattFailure("$what could not start")
                when (val r = withTimeout(OP_TIMEOUT_MILLIS) { done.await() }) {
                    is GattResult.Error -> throw GattFailure("$what failed (status ${r.status})")
                    is GattResult.Ok -> r
                }
            } finally {
                pending = null
                pendingKind = null
            }
        }

    private fun complete(kind: OpKind, result: GattResult) {
        if (pendingKind == kind) pending?.complete(result)
    }

    private fun closeGatt() {
        val g = gatt ?: return
        gatt = null
        try {
            g.disconnect()
            g.close()
        } catch (_: SecurityException) {
        }
        pending?.complete(GattResult.Error(-1))
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                complete(OpKind.CONNECT, GattResult.Ok())
                return
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val wasReady = ready
                ready = false
                pending?.complete(GattResult.Error(status))   // any operation in flight fails
                if (gatt === g) {
                    gatt = null
                    try { g.close() } catch (_: SecurityException) { }
                }
                if (wasReady && !userClosing) {
                    deliverLinkLost(TransportEvent.LinkLost("link lost (GATT status $status)"))
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) =
            complete(OpKind.DISCOVER, if (status == BluetoothGatt.GATT_SUCCESS) GattResult.Ok() else GattResult.Error(status))

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) =
            // A refused MTU request leaves the default; the repository reports a too-small MTU.
            complete(OpKind.MTU, GattResult.Ok(mtu = if (status == BluetoothGatt.GATT_SUCCESS) mtu else DEFAULT_ATT_MTU))

        override fun onCharacteristicRead(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int
        ) = complete(OpKind.READ, if (status == BluetoothGatt.GATT_SUCCESS) GattResult.Ok(value.copyOf()) else GattResult.Error(status))

        @Deprecated("Called below Android 13 only")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                onCharacteristicRead(g, characteristic, characteristic.value ?: ByteArray(0), status)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            complete(OpKind.CHARACTERISTIC_WRITE, if (status == BluetoothGatt.GATT_SUCCESS) GattResult.Ok() else GattResult.Error(status))

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
            complete(OpKind.DESCRIPTOR_WRITE, if (status == BluetoothGatt.GATT_SUCCESS) GattResult.Ok() else GattResult.Error(status))

        override fun onCharacteristicChanged(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) {
            val which = when (characteristic.uuid) {
                AimhBleProtocol.STATUS_UUID -> AimhCharacteristic.STATUS
                AimhBleProtocol.ECG_DATA_UUID -> AimhCharacteristic.ECG_DATA
                AimhBleProtocol.GSR_DATA_UUID -> AimhCharacteristic.GSR_DATA
                else -> return
            }
            deliverValue(TransportEvent.Value(which, value.copyOf()))
        }

        @Deprecated("Called below Android 13 only")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                onCharacteristicChanged(g, characteristic, characteristic.value ?: return)
            }
        }
    }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            d.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(d)
        }

    private fun writeCharacteristic(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            c.value = value
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }

    private enum class OpKind { CONNECT, DISCOVER, MTU, READ, DESCRIPTOR_WRITE, CHARACTERISTIC_WRITE }

    private sealed interface GattResult {
        class Ok(val value: ByteArray? = null, val mtu: Int = 0) : GattResult
        class Error(val status: Int) : GattResult
    }

    private class GattFailure(message: String) : Exception(message)

    private companion object {
        const val DEFAULT_DEVICE_NAME = "AIMH device"
        const val DEFAULT_ATT_MTU = 23
        const val SCAN_WINDOW_MILLIS = 10_000L
        const val CONNECT_TIMEOUT_MILLIS = 20_000L
        const val OP_TIMEOUT_MILLIS = 5_000L
    }
}
