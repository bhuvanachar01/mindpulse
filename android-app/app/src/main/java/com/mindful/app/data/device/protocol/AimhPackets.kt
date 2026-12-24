package com.mindful.app.data.device.protocol

/**
 * One decoded characteristic value of AIMH BLE protocol v1.
 *
 * Values are raw ADC counts exactly as the firmware sent them. Unsigned 32-bit
 * protocol fields are carried as [Long] so they never turn negative.
 */
sealed interface AimhPacket {

    /** Fields shared by ECG and GSR data packets (spec section 4.1). */
    interface DataHeader {
        val flags: Int
        val packetSeq: Long
        val firstSampleIndex: Long
        val firstSampleTimeUs: Long
        val lastSampleOffsetUs: Long
        val channelMask: Int
        val invalidMask: Int
        val sampleCount: Int
    }

    /**
     * ECG samples. [ecgCounts] is ADS1292R channel 2. [ch1Counts] is the
     * respiration path (unverified), present when bit 1 of [channelMask] is set.
     */
    data class Ecg(
        override val flags: Int,
        override val packetSeq: Long,
        override val firstSampleIndex: Long,
        override val firstSampleTimeUs: Long,
        override val lastSampleOffsetUs: Long,
        override val channelMask: Int,
        override val invalidMask: Int,
        val ecgCounts: List<Int>?,
        val ch1Counts: List<Int>?
    ) : AimhPacket, DataHeader {
        override val sampleCount: Int get() = (ecgCounts ?: ch1Counts).orEmpty().size
    }

    /** GSR samples: raw ADS1115 counts and each sample's offset from the first. */
    data class Gsr(
        override val flags: Int,
        override val packetSeq: Long,
        override val firstSampleIndex: Long,
        override val firstSampleTimeUs: Long,
        override val lastSampleOffsetUs: Long,
        override val channelMask: Int,
        override val invalidMask: Int,
        val rawCounts: List<Int>,
        val offsetsUs: List<Long>
    ) : AimhPacket, DataHeader {
        override val sampleCount: Int get() = rawCounts.size
    }

    data class Status(
        val statusFlags: Int,
        val statusSeq: Long,
        val deviceTimeUs: Long,
        val ecgFrames: Long,
        val ecgMissed: Long,
        val ecgBadStatus: Long,
        val gsrSamples: Long,
        val gsrTimeouts: Long,
        val blePacketsDropped: Long,
        val attMtu: Int,
        val controlRejected: Int
    ) : AimhPacket

    data class DeviceInfo(
        val ecgRateCentiHz: Int,
        val ecgCh2Gain: Int,
        val ecgCh1Gain: Int,
        val ecgVrefMillivolts: Int,
        val gsrFullScaleMillivolts: Int,
        val gsrRateHz: Int,
        val gsrAds1115Input: Int,
        val gsrAds1115Address: Int,
        /** CONFIG1, CONFIG2, CH1SET, CH2SET, RESP1, RESP2 as configured. */
        val ads1292rRegisters: List<Int>,
        val ecgSamplesPerPacket: Int,
        val gsrSamplesPerPacket: Int,
        val firmwareVersion: String
    ) : AimhPacket
}

/** Reasons a value is rejected, as named in spec section 8. */
enum class DecodeErrorCode {
    TOO_SHORT,
    UNSUPPORTED_VERSION,
    UNKNOWN_TYPE,
    BAD_SAMPLE_COUNT,
    BAD_CHANNEL_MASK,
    LENGTH_MISMATCH,
    BAD_INVALID_MASK,
    BAD_TIMESTAMP,
    BAD_FIELD
}

sealed interface DecodeResult {
    data class Success(val packet: AimhPacket) : DecodeResult
    data class Failure(val code: DecodeErrorCode, val detail: String) : DecodeResult
}
