package com.mindful.app.data.device.protocol

/**
 * Encodes AIMH BLE protocol v1 values, byte for byte as the firmware does.
 *
 * The app never sends data packets to the device. This encoder exists for the
 * simulated device and for tests, so both exercise the same decoder as real
 * hardware does.
 */
object AimhPacketEncoder {

    fun encode(packet: AimhPacket): ByteArray = when (packet) {
        is AimhPacket.Ecg -> encodeEcg(packet)
        is AimhPacket.Gsr -> encodeGsr(packet)
        is AimhPacket.Status -> encodeStatus(packet)
        is AimhPacket.DeviceInfo -> encodeDeviceInfo(packet)
    }

    private fun encodeEcg(p: AimhPacket.Ecg): ByteArray {
        val n = p.sampleCount
        val perSample = 3 * Integer.bitCount(p.channelMask)
        val w = LeWriter(AimhBleProtocol.DATA_HEADER_BYTES + n * perSample)
        header(w, AimhBleProtocol.TYPE_ECG, p)
        for (i in 0 until n) {
            p.ecgCounts?.let { w.i24(it[i]) }
            p.ch1Counts?.let { w.i24(it[i]) }
        }
        return w.bytes
    }

    private fun encodeGsr(p: AimhPacket.Gsr): ByteArray {
        val w = LeWriter(AimhBleProtocol.DATA_HEADER_BYTES + p.sampleCount * 4)
        header(w, AimhBleProtocol.TYPE_GSR, p)
        for (i in 0 until p.sampleCount) {
            require(p.offsetsUs[i] % AimhBleProtocol.GSR_TIME_UNIT_US == 0L) { "GSR offsets are 10 us units" }
            w.u16(p.rawCounts[i] and 0xFFFF)
            w.u16((p.offsetsUs[i] / AimhBleProtocol.GSR_TIME_UNIT_US).toInt())
        }
        return w.bytes
    }

    private fun header(w: LeWriter, type: Int, h: AimhPacket.DataHeader) {
        w.u8(AimhBleProtocol.VERSION)
        w.u8(type)
        w.u16(h.flags)
        w.u32(h.packetSeq)
        w.u32(h.firstSampleIndex)
        w.u64(h.firstSampleTimeUs)
        w.u32(h.lastSampleOffsetUs)
        w.u8(h.sampleCount)
        w.u8(h.channelMask)
        w.u16(h.invalidMask)
    }

    private fun encodeStatus(s: AimhPacket.Status): ByteArray {
        val w = LeWriter(AimhBleProtocol.STATUS_BYTES)
        w.u8(AimhBleProtocol.VERSION)
        w.u8(AimhBleProtocol.TYPE_STATUS)
        w.u16(s.statusFlags)
        w.u32(s.statusSeq)
        w.u64(s.deviceTimeUs)
        w.u32(s.ecgFrames)
        w.u32(s.ecgMissed)
        w.u32(s.ecgBadStatus)
        w.u32(s.gsrSamples)
        w.u32(s.gsrTimeouts)
        w.u32(s.blePacketsDropped)
        w.u16(s.attMtu)
        w.u16(s.controlRejected)
        return w.bytes
    }

    private fun encodeDeviceInfo(d: AimhPacket.DeviceInfo): ByteArray {
        val w = LeWriter(AimhBleProtocol.DEVICE_INFO_BYTES)
        w.u8(AimhBleProtocol.VERSION)
        w.u8(AimhBleProtocol.TYPE_DEVICE_INFO)
        w.u16(0)
        w.u16(d.ecgRateCentiHz)
        w.u8(d.ecgCh2Gain)
        w.u8(d.ecgCh1Gain)
        w.u16(d.ecgVrefMillivolts)
        w.u16(d.gsrFullScaleMillivolts)
        w.u16(d.gsrRateHz)
        w.u8(d.gsrAds1115Input)
        w.u8(d.gsrAds1115Address)
        require(d.ads1292rRegisters.size == 6) { "six ADS1292R registers" }
        d.ads1292rRegisters.forEach { w.u8(it) }
        w.u8(d.ecgSamplesPerPacket)
        w.u8(d.gsrSamplesPerPacket)
        val version = d.firmwareVersion.toByteArray(Charsets.US_ASCII)
        require(version.size <= 32) { "firmware version is at most 32 bytes" }
        for (i in 0 until 32) w.u8(if (i < version.size) version[i].toInt() else 0)
        return w.bytes
    }

    private class LeWriter(size: Int) {
        val bytes = ByteArray(size)
        private var pos = 0
        fun u8(v: Int) { bytes[pos++] = v.toByte() }
        fun u16(v: Int) { u8(v); u8(v ushr 8) }
        fun u32(v: Long) { for (i in 0 until 4) u8((v ushr (8 * i)).toInt()) }
        fun u64(v: Long) { for (i in 0 until 8) u8((v ushr (8 * i)).toInt()) }
        fun i24(v: Int) {
            require(v in AimhBleProtocol.INT24_MIN..AimhBleProtocol.INT24_MAX) { "int24 out of range: $v" }
            u8(v); u8(v ushr 8); u8(v ushr 16)
        }
    }
}
