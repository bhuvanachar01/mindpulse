package com.mindful.app.data.device.protocol

import com.mindful.app.data.device.protocol.AimhBleProtocol.DATA_HEADER_BYTES
import com.mindful.app.data.device.protocol.AimhBleProtocol.DEVICE_INFO_BYTES
import com.mindful.app.data.device.protocol.AimhBleProtocol.STATUS_BYTES

/**
 * Decodes AIMH BLE protocol v1 values (spec sections 4 to 6).
 *
 * A value that breaks any rule is rejected whole with the spec's error code;
 * nothing is partially used, repaired or guessed.
 */
object AimhPacketDecoder {

    fun decode(bytes: ByteArray): DecodeResult {
        if (bytes.size < 2) return fail(DecodeErrorCode.TOO_SHORT, "${bytes.size} bytes")
        val r = LeReader(bytes)
        val version = r.u8(0)
        if (version != AimhBleProtocol.VERSION) {
            return fail(DecodeErrorCode.UNSUPPORTED_VERSION, "version $version")
        }
        return when (val type = r.u8(1)) {
            AimhBleProtocol.TYPE_STATUS -> decodeStatus(r)
            AimhBleProtocol.TYPE_DEVICE_INFO -> decodeDeviceInfo(r)
            AimhBleProtocol.TYPE_ECG, AimhBleProtocol.TYPE_GSR -> decodeData(r, type)
            else -> fail(DecodeErrorCode.UNKNOWN_TYPE, "type 0x%02x".format(type))
        }
    }

    private fun decodeStatus(r: LeReader): DecodeResult {
        if (r.size != STATUS_BYTES) {
            return fail(DecodeErrorCode.LENGTH_MISMATCH, "STATUS needs $STATUS_BYTES, got ${r.size}")
        }
        return DecodeResult.Success(
            AimhPacket.Status(
                statusFlags = r.u16(2),
                statusSeq = r.u32(4),
                deviceTimeUs = r.u64(8),
                ecgFrames = r.u32(16),
                ecgMissed = r.u32(20),
                ecgBadStatus = r.u32(24),
                gsrSamples = r.u32(28),
                gsrTimeouts = r.u32(32),
                blePacketsDropped = r.u32(36),
                attMtu = r.u16(40),
                controlRejected = r.u16(42)
            )
        )
    }

    private fun decodeDeviceInfo(r: LeReader): DecodeResult {
        if (r.size != DEVICE_INFO_BYTES) {
            return fail(
                DecodeErrorCode.LENGTH_MISMATCH,
                "DEVICE_INFO needs $DEVICE_INFO_BYTES, got ${r.size}"
            )
        }
        val versionBytes = (24 until 56).map { r.u8(it) }.takeWhile { it != 0 }
        if (versionBytes.any { it > 0x7E || it < 0x20 }) {
            return fail(DecodeErrorCode.BAD_FIELD, "firmware version is not printable ASCII")
        }
        return DecodeResult.Success(
            AimhPacket.DeviceInfo(
                ecgRateCentiHz = r.u16(4),
                ecgCh2Gain = r.u8(6),
                ecgCh1Gain = r.u8(7),
                ecgVrefMillivolts = r.u16(8),
                gsrFullScaleMillivolts = r.u16(10),
                gsrRateHz = r.u16(12),
                gsrAds1115Input = r.u8(14),
                gsrAds1115Address = r.u8(15),
                ads1292rRegisters = (16 until 22).map { r.u8(it) },
                ecgSamplesPerPacket = r.u8(22),
                gsrSamplesPerPacket = r.u8(23),
                firmwareVersion = String(versionBytes.map { it.toByte() }.toByteArray(), Charsets.US_ASCII)
            )
        )
    }

    private fun decodeData(r: LeReader, type: Int): DecodeResult {
        if (r.size < DATA_HEADER_BYTES) {
            return fail(DecodeErrorCode.TOO_SHORT, "data header needs $DATA_HEADER_BYTES, got ${r.size}")
        }
        val flags = r.u16(2)
        val seq = r.u32(4)
        val firstIndex = r.u32(8)
        val firstTimeUs = r.u64(12)
        val lastOffsetUs = r.u32(20)
        val n = r.u8(24)
        val mask = r.u8(25)
        val invalid = r.u16(26)

        if (n < 1 || n > AimhBleProtocol.MAX_SAMPLES_PER_PACKET) {
            return fail(DecodeErrorCode.BAD_SAMPLE_COUNT, "$n samples")
        }
        val bytesPerSample = if (type == AimhBleProtocol.TYPE_ECG) {
            if (mask == 0 || mask and AimhBleProtocol.ECG_CHANNEL_MASK_ALLOWED.inv() != 0) {
                return fail(DecodeErrorCode.BAD_CHANNEL_MASK, "ECG mask 0x%02x".format(mask))
            }
            3 * Integer.bitCount(mask)
        } else {
            if (mask == 0 || mask and 0x0F.inv() != 0 || mask and (mask - 1) != 0) {
                return fail(DecodeErrorCode.BAD_CHANNEL_MASK, "GSR mask 0x%02x".format(mask))
            }
            4
        }
        val expected = DATA_HEADER_BYTES + n * bytesPerSample
        if (r.size != expected) {
            return fail(DecodeErrorCode.LENGTH_MISMATCH, "$n samples need $expected, got ${r.size}")
        }
        if (invalid ushr n != 0) {
            return fail(DecodeErrorCode.BAD_INVALID_MASK, "mask 0x%04x for $n samples".format(invalid))
        }
        if ((n == 1) != (lastOffsetUs == 0L)) {
            return fail(DecodeErrorCode.BAD_TIMESTAMP, "last_sample_offset_us=$lastOffsetUs with $n samples")
        }

        return if (type == AimhBleProtocol.TYPE_ECG) {
            val hasEcg = mask and 0x01 != 0
            val hasCh1 = mask and 0x02 != 0
            val ecg = ArrayList<Int>(n)
            val ch1 = ArrayList<Int>(n)
            var off = DATA_HEADER_BYTES
            repeat(n) {
                if (hasEcg) { ecg += r.i24(off); off += 3 }
                if (hasCh1) { ch1 += r.i24(off); off += 3 }
            }
            DecodeResult.Success(
                AimhPacket.Ecg(
                    flags, seq, firstIndex, firstTimeUs, lastOffsetUs, mask, invalid,
                    ecgCounts = if (hasEcg) ecg else null,
                    ch1Counts = if (hasCh1) ch1 else null
                )
            )
        } else {
            val raw = ArrayList<Int>(n)
            val offsets = ArrayList<Long>(n)
            var off = DATA_HEADER_BYTES
            var previous = -1L
            for (i in 0 until n) {
                val counts = r.i16(off)
                val us = r.u16(off + 2).toLong() * AimhBleProtocol.GSR_TIME_UNIT_US
                off += 4
                if ((i == 0 && us != 0L) || us < previous) {
                    return fail(DecodeErrorCode.BAD_TIMESTAMP, "GSR offset $us us at sample $i")
                }
                previous = us
                raw += counts
                offsets += us
            }
            if (offsets.last() != lastOffsetUs) {
                return fail(DecodeErrorCode.BAD_TIMESTAMP, "last GSR offset ${offsets.last()} != header $lastOffsetUs")
            }
            DecodeResult.Success(
                AimhPacket.Gsr(flags, seq, firstIndex, firstTimeUs, lastOffsetUs, mask, invalid, raw, offsets)
            )
        }
    }

    private fun fail(code: DecodeErrorCode, detail: String) = DecodeResult.Failure(code, detail)

    /** Little-endian field reads over a fixed buffer. */
    private class LeReader(private val b: ByteArray) {
        val size: Int get() = b.size
        fun u8(i: Int): Int = b[i].toInt() and 0xFF
        fun u16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
        fun i16(i: Int): Int = u16(i).toShort().toInt()
        fun u32(i: Int): Long = (u16(i).toLong()) or (u16(i + 2).toLong() shl 16)
        fun u64(i: Int): Long = u32(i) or (u32(i + 4) shl 32)
        fun i24(i: Int): Int {
            val u = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16)
            return if (u and 0x800000 != 0) u or 0xFF000000.toInt() else u
        }
    }
}
