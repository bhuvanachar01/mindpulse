package com.mindful.app.domain.model

/**
 * Where raw sensor data comes from.
 *
 * [SIMULATED] is generated inside the app to exercise the protocol and the UI.
 * It is never a measurement and must be labelled as simulated wherever shown.
 */
enum class SensorSourceKind {
    SIMULATED,
    BLE_DEVICE
}

/** A device the user can connect to. */
data class SensorDevice(
    val id: String,
    val name: String,
    val source: SensorSourceKind,
    val rssi: Int? = null
)

/** Why the link is not usable at all. */
enum class LinkUnavailableReason {
    BLUETOOTH_NOT_SUPPORTED,
    BLUETOOTH_OFF,
    PERMISSION_MISSING
}

/** Why a link ended. */
enum class LinkEndReason {
    USER_DISCONNECTED,
    RECONNECT_ATTEMPTS_EXHAUSTED,
    SOURCE_CHANGED
}

/** The state of the link to the sensor device. */
sealed interface DeviceLinkState {
    data object Idle : DeviceLinkState
    data object Scanning : DeviceLinkState
    data class Unavailable(val reason: LinkUnavailableReason) : DeviceLinkState
    data class Connecting(val device: SensorDevice, val attempt: Int) : DeviceLinkState
    data class Connected(val device: SensorDevice, val attMtu: Int) : DeviceLinkState {
        /** The firmware withholds data packets below the protocol's minimum MTU. */
        val mtuTooSmall: Boolean get() = attMtu < MIN_DATA_MTU
    }
    data class Reconnecting(
        val device: SensorDevice,
        val attempt: Int,
        val maxAttempts: Int,
        val delayMillis: Long,
        val lastError: String
    ) : DeviceLinkState
    data class Disconnected(val device: SensorDevice?, val reason: LinkEndReason, val detail: String? = null) :
        DeviceLinkState

    companion object {
        const val MIN_DATA_MTU: Int = 91
    }
}

/**
 * Validation and provenance facts that travel with the data and must reach the
 * user (protocol flags plus the app's own [SIMULATED] marker).
 */
enum class DataQualityFlag {
    SIMULATED,
    TEST_SIGNAL,
    RESPIRATION_UNVERIFIED,
    LEAD_OFF_NOT_MONITORED,
    GAP_BEFORE,
    GSR_UNVALIDATED
}

/** Commands the firmware accepts on its CONTROL characteristic. */
enum class DeviceCommand {
    INIT_ADS1292R,
    START_ECG,
    START_GSR,
    STOP_ALL,
    TEST_SIGNAL_ON,
    TEST_SIGNAL_OFF
}

/**
 * Consecutive raw ECG samples from one packet.
 *
 * Sample i has index [firstSampleIndex] + i. Samples whose bit is set in
 * [invalidMask] are known bad and must not be used. Counts convert to voltage
 * with [SensorDeviceInfo]; they are not a validated ECG amplitude.
 */
data class EcgSampleBatch(
    val source: SensorSourceKind,
    val segment: Int,
    val firstSampleIndex: Long,
    val ecgCounts: List<Int>,
    val ch1Counts: List<Int>?,
    val invalidMask: Int,
    val firstSampleDeviceTimeUs: Long,
    val lastSampleOffsetUs: Long,
    val firstSampleWallClockMillis: Long,
    val qualityFlags: Set<DataQualityFlag>
) {
    fun isValid(i: Int): Boolean = invalidMask and (1 shl i) == 0
}

/**
 * Consecutive raw GSR samples. Values are ADS1115 counts at its input; the
 * sensor's transfer function is unknown, so they are NOT skin conductance.
 */
data class GsrSampleBatch(
    val source: SensorSourceKind,
    val segment: Int,
    val firstSampleIndex: Long,
    val rawCounts: List<Int>,
    val offsetsUs: List<Long>,
    val firstSampleDeviceTimeUs: Long,
    val firstSampleWallClockMillis: Long,
    val qualityFlags: Set<DataQualityFlag>
)

/** Conversion facts reported by the device (protocol DEVICE_INFO). */
data class SensorDeviceInfo(
    val firmwareVersion: String,
    val ecgNominalRateHz: Double,
    val ecgCh2Gain: Int,
    val ecgCh1Gain: Int,
    val ecgVrefMillivolts: Int,
    val gsrFullScaleMillivolts: Int,
    val gsrNominalRateHz: Int,
    val ads1292rRegisters: List<Int>
) {
    /** Input-referred voltage of an ADS1292R channel-2 count (datasheet transfer function). */
    fun ecgCountsToMicrovolts(counts: Int): Double =
        counts * ecgVrefMillivolts * 1000.0 / INT24_MAX / ecgCh2Gain

    /** Voltage at the ADS1115 input. Not skin conductance. */
    fun gsrCountsToMillivolts(counts: Int): Double = counts * gsrFullScaleMillivolts / 32768.0

    private companion object {
        const val INT24_MAX = 8_388_607.0
    }
}

/** The firmware's own counters and state (protocol STATUS). */
data class SensorDeviceStatus(
    val ads1292rReady: Boolean,
    val ecgStreaming: Boolean,
    val testSignalOn: Boolean,
    val ads1115Ready: Boolean,
    val gsrStreaming: Boolean,
    val drdyTimeout: Boolean,
    val leadOffNotMonitored: Boolean,
    val respirationUnverified: Boolean,
    val gsrUnvalidated: Boolean,
    val mtuTooSmall: Boolean,
    val ecgFrames: Long,
    val ecgMissed: Long,
    val ecgBadStatus: Long,
    val gsrSamples: Long,
    val gsrTimeouts: Long,
    val blePacketsDropped: Long,
    val attMtu: Int,
    val controlRejected: Int,
    val deviceTimeUs: Long
)

/** What the app has received in the current connection. */
data class StreamStats(
    val ecgPackets: Long = 0,
    val ecgSamples: Long = 0,
    val ecgInvalidSamples: Long = 0,
    val ecgLostPackets: Long = 0,
    val ecgLostSamples: Long = 0,
    val gsrPackets: Long = 0,
    val gsrSamples: Long = 0,
    val gsrLostPackets: Long = 0,
    val gsrLostSamples: Long = 0,
    val duplicatePackets: Long = 0,
    val decodeErrors: Long = 0,
    val lastDecodeError: String? = null,
    val segments: Int = 0,
    /** Values the transport dropped because its buffer was full; any non-zero value is data loss. */
    val transportOverflowEvents: Long = 0
)
