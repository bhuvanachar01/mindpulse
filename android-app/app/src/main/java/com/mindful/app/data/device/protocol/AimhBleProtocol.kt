package com.mindful.app.data.device.protocol

import java.util.UUID

/**
 * Constants of the AIMH BLE protocol, version 1.
 *
 * The normative specification lives with the firmware:
 * `firmware/protocol/AIMH_BLE_PROTOCOL_v1.md`, with golden vectors in
 * `golden_vectors_v1.json`. This file must match it field for field.
 */
object AimhBleProtocol {
    const val VERSION: Int = 1

    val SERVICE_UUID: UUID = UUID.fromString("28aa0001-a512-410a-b948-c2e51a5ed046")
    val DEVICE_INFO_UUID: UUID = UUID.fromString("28aa0002-a512-410a-b948-c2e51a5ed046")
    val STATUS_UUID: UUID = UUID.fromString("28aa0003-a512-410a-b948-c2e51a5ed046")
    val ECG_DATA_UUID: UUID = UUID.fromString("28aa0004-a512-410a-b948-c2e51a5ed046")
    val GSR_DATA_UUID: UUID = UUID.fromString("28aa0005-a512-410a-b948-c2e51a5ed046")
    val CONTROL_UUID: UUID = UUID.fromString("28aa0006-a512-410a-b948-c2e51a5ed046")

    /** Standard Client Characteristic Configuration Descriptor. */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val TYPE_ECG: Int = 0x01
    const val TYPE_GSR: Int = 0x02
    const val TYPE_STATUS: Int = 0x03
    const val TYPE_DEVICE_INFO: Int = 0x04

    const val FLAG_TEST_SIGNAL: Int = 1 shl 0
    const val FLAG_RESPIRATION_UNVERIFIED: Int = 1 shl 1
    const val FLAG_LEAD_OFF_NOT_MONITORED: Int = 1 shl 2
    const val FLAG_GAP_BEFORE: Int = 1 shl 3
    const val FLAG_GSR_UNVALIDATED: Int = 1 shl 4

    const val STATUS_ADS1292R_READY: Int = 1 shl 0
    const val STATUS_ECG_STREAMING: Int = 1 shl 1
    const val STATUS_TEST_SIGNAL: Int = 1 shl 2
    const val STATUS_ADS1115_READY: Int = 1 shl 3
    const val STATUS_GSR_STREAMING: Int = 1 shl 4
    const val STATUS_DRDY_TIMEOUT: Int = 1 shl 5
    const val STATUS_LEAD_OFF_NOT_MONITORED: Int = 1 shl 6
    const val STATUS_RESPIRATION_UNVERIFIED: Int = 1 shl 7
    const val STATUS_GSR_UNVALIDATED: Int = 1 shl 8
    const val STATUS_MTU_TOO_SMALL: Int = 1 shl 9

    const val OP_INIT_ADS1292R: Int = 0x01
    const val OP_START_ECG: Int = 0x02
    const val OP_START_GSR: Int = 0x03
    const val OP_STOP_ALL: Int = 0x04
    const val OP_TEST_SIGNAL_ON: Int = 0x05
    const val OP_TEST_SIGNAL_OFF: Int = 0x06

    const val DATA_HEADER_BYTES: Int = 28
    const val STATUS_BYTES: Int = 44
    const val DEVICE_INFO_BYTES: Int = 56
    const val MAX_SAMPLES_PER_PACKET: Int = 16
    const val ECG_CHANNEL_MASK_ALLOWED: Int = 0x03
    const val GSR_TIME_UNIT_US: Int = 10

    /** Smallest ATT MTU at which the firmware sends data packets. */
    const val MIN_ATT_MTU: Int = 91

    /** MTU the app requests; the firmware prefers the same. */
    const val REQUESTED_ATT_MTU: Int = 185

    const val INT24_MAX: Int = (1 shl 23) - 1
    const val INT24_MIN: Int = -(1 shl 23)
}
