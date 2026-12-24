package com.mindful.app.data.device.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-implementation check against the protocol's executable reference
 * (firmware/tools/aimh_ble_protocol.py, `--write-cross-check`): 300 random
 * valid packets plus 300 mutated ones. For every value this decoder must reach
 * exactly the reference's outcome - the same fields, or the same error code.
 *
 * The resource file is generated, never edited by hand. A failure means the
 * Android decoder and the reference (which the firmware encoder mirrors) disagree.
 */
class AimhCrossImplementationTest {

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    /** Same canonical one-line form as `describe()` in the reference. */
    private fun describe(bytes: ByteArray): String = when (val r = AimhPacketDecoder.decode(bytes)) {
        is DecodeResult.Failure -> "ERR ${r.code}"
        is DecodeResult.Success -> when (val p = r.packet) {
            is AimhPacket.Ecg -> {
                val body = (0 until p.sampleCount).joinToString(";") { i ->
                    listOfNotNull(p.ecgCounts?.get(i), p.ch1Counts?.get(i)).joinToString(",")
                }
                "ECG ${p.flags} ${p.packetSeq} ${p.firstSampleIndex} ${p.firstSampleTimeUs.toULong()} " +
                    "${p.lastSampleOffsetUs} ${p.channelMask} ${p.invalidMask} $body"
            }
            is AimhPacket.Gsr -> {
                val body = p.rawCounts.indices.joinToString(";") { "${p.rawCounts[it]},${p.offsetsUs[it]}" }
                "GSR ${p.flags} ${p.packetSeq} ${p.firstSampleIndex} ${p.firstSampleTimeUs.toULong()} " +
                    "${p.lastSampleOffsetUs} ${p.channelMask} ${p.invalidMask} $body"
            }
            is AimhPacket.Status -> listOf(
                p.statusFlags, p.statusSeq, p.deviceTimeUs.toULong(), p.ecgFrames, p.ecgMissed, p.ecgBadStatus,
                p.gsrSamples, p.gsrTimeouts, p.blePacketsDropped, p.attMtu, p.controlRejected
            ).joinToString(" ", prefix = "STATUS ")
            is AimhPacket.DeviceInfo -> listOf(
                p.ecgRateCentiHz, p.ecgCh2Gain, p.ecgCh1Gain, p.ecgVrefMillivolts, p.gsrFullScaleMillivolts,
                p.gsrRateHz, p.gsrAds1115Input, p.gsrAds1115Address,
                p.ads1292rRegisters.joinToString("") { "%02x".format(it) },
                p.ecgSamplesPerPacket, p.gsrSamplesPerPacket, p.firmwareVersion
            ).joinToString("|", prefix = "INFO ")
        }
    }

    @Test
    fun `decoder agrees with the reference on 600 random and mutated values`() {
        val lines = javaClass.classLoader!!.getResourceAsStream("aimh_ble_v1_cross_check.tsv")!!
            .bufferedReader().readLines().filter { it.isNotBlank() }
        assertEquals(600, lines.size)
        val mismatches = lines.mapIndexedNotNull { i, line ->
            val (h, expected) = line.split('\t', limit = 2)
            val actual = describe(hex(h))
            if (actual == expected) null else "line ${i + 1}: expected <$expected> got <$actual>"
        }
        assertTrue(mismatches.take(5).joinToString("\n"), mismatches.isEmpty())
    }

    @Test
    fun `every valid reference value re-encodes byte for byte`() {
        val lines = javaClass.classLoader!!.getResourceAsStream("aimh_ble_v1_cross_check.tsv")!!
            .bufferedReader().readLines().filter { it.isNotBlank() }
        var checked = 0
        for (line in lines) {
            val bytes = hex(line.substringBefore('\t'))
            val r = AimhPacketDecoder.decode(bytes) as? DecodeResult.Success ?: continue
            assertTrue("re-encode differs: ${line.take(80)}", AimhPacketEncoder.encode(r.packet).contentEquals(bytes))
            checked++
        }
        assertTrue("too few valid values ($checked)", checked >= 300)
    }
}
