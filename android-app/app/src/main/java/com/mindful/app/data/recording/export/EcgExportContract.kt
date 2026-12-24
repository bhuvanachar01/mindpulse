package com.mindful.app.data.recording.export

import com.mindful.app.data.recording.EcgSessionAssembler
import com.mindful.app.domain.model.SensorSourceKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Constants and rules of the session export, "aimh.ecg-session-export.v3"
 * (v2 without GSR samples and v1 without protocol phases are still read).
 * The normative description is `docs/ECG_EXPORT_FORMAT.md`; the Python reader
 * is `mindpulse-python/mindpulse_models/aimh_export.py`. Both sides check the
 * same rules against the same golden file.
 */
object EcgExportContract {
    /** v3 adds the raw GSR samples; v2 added operator-marked protocol phases. v1 and v2 files stay readable. */
    const val SCHEMA = "aimh.ecg-session-export.v3"
    const val SCHEMA_V2 = "aimh.ecg-session-export.v2"
    const val SCHEMA_V1 = "aimh.ecg-session-export.v1"

    /** 1, 2 or 3 for a schema this reader accepts, otherwise null. */
    fun schemaVersion(schema: Any?): Int? = when (schema) {
        SCHEMA_V1 -> 1
        SCHEMA_V2 -> 2
        SCHEMA -> 3
        else -> null
    }
    const val FILE_SUFFIX = ".aimh-ecg.json"
    const val CHECKSUM_SUFFIX = ".sha256"

    const val ECG_UNIT = "adc_counts"
    const val DEVICE_TIME_UNIT = "us_since_device_boot"

    /** Protocol v1 spec 4.2: each packet's first sample time is exact, the rest are spread evenly over its span. */
    const val TIMING = "PACKET_FIRST_SAMPLE_EXACT_INTRA_PACKET_EVENLY_SPACED"

    /** ADS1292R 24-bit two's complement range. */
    const val COUNTS_FULL_SCALE = 8_388_607L
    const val COUNTS_MIN = -8_388_608L

    const val PARTICIPANT_NOT_COLLECTED = "NOT_COLLECTED"
    const val PARTICIPANT_COLLECTED = "COLLECTED"

    /** v3 GSR series: raw ADS1115 counts (int16), each sample with its own device time. */
    const val GSR_UNIT = "ads1115_counts"
    const val GSR_TIMING = "PER_SAMPLE_EXACT"
    const val GSR_COUNTS_MIN = -32_768L
    const val GSR_COUNTS_MAX = 32_767L
    const val GSR_FULL_SCALE_COUNTS = 32_768L

    /** What `counts x full_scale_mv / 32768` gives: the voltage at the ADC input, not skin conductance. */
    const val GSR_QUANTITY = "VOLTAGE_AT_ADC_INPUT_NOT_SKIN_CONDUCTANCE"

    /** Must equal the Python pipeline's `qc.gap.tolerance_factor`. */
    const val GAP_TOLERANCE_FACTOR = EcgSessionAssembler.GAP_TOLERANCE_FACTOR

    /** A declared measured rate must equal the one recomputed from the timestamps this closely (relative). */
    const val MEASURED_RATE_TOLERANCE = 1e-9

    /** Rates the inference path accepts; mirrors the Python `SUPPORTED_SAMPLING_RATES_HZ`. */
    val SUPPORTED_SAMPLING_RATES_HZ: List<Double> = EcgSessionAssembler.SUPPORTED_SAMPLING_RATES_HZ

    /**
     * Sources whose ECG path is validated for inference. None yet, so every
     * exported session must say eligible = false; a file claiming otherwise is refused.
     */
    val INFERENCE_VALIDATED_SOURCES: Set<String> = emptySet()

    const val SOURCE_SIMULATED = "simulated"
    const val SOURCE_DEVICE = "aimh-device"

    fun sourceName(s: SensorSourceKind): String = when (s) {
        SensorSourceKind.SIMULATED -> SOURCE_SIMULATED
        SensorSourceKind.BLE_DEVICE -> SOURCE_DEVICE
    }

    /**
     * SHA-256 (hex) of a session's or GSR series' samples: every time as int64
     * little-endian, then every count as int32 little-endian.
     */
    fun dataSha256(deviceTimeUs: LongArray, ecgCounts: IntArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteBuffer.allocate(8 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        fun drain() {
            digest.update(buf.array(), 0, buf.position())
            buf.clear()
        }
        for (t in deviceTimeUs) {
            if (buf.remaining() < 8) drain()
            buf.putLong(t)
        }
        for (c in ecgCounts) {
            if (buf.remaining() < 4) drain()
            buf.putInt(c)
        }
        drain()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Who wrote an export, recorded in its provenance. */
data class ExportProvenance(val appId: String, val appVersion: String)
