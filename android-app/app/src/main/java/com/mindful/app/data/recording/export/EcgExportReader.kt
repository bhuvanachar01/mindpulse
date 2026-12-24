package com.mindful.app.data.recording.export

import com.mindful.app.data.recording.EcgSessionAssembler
import com.mindful.app.data.recording.GsrSeriesAssembler
import com.mindful.app.data.recording.PhaseInterval
import com.mindful.app.data.recording.ProtocolPhases
import com.mindful.app.data.recording.store.toHex
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.SegmentEndReason
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** An export file broke the contract; [problems] lists every rule it broke. */
class EcgExportException(val problems: List<String>) :
    IOException(problems.take(5).joinToString("; ") + if (problems.size > 5) "; and ${problems.size - 5} more" else "")

/** One validated session from an export. */
class ExportedEcgSession(
    val sessionId: String,
    val segmentIndex: Int,
    val runIndex: Int,
    val source: String,
    val deviceId: String,
    val nominalSamplingRateHz: Double,
    val measuredSamplingRateHz: Double?,
    val firstSampleIndex: Long,
    val deviceTimeUs: LongArray,
    val ecgCounts: IntArray,
    val qualityFlags: Set<DataQualityFlag>,
    val eligibleForInference: Boolean,
    val eligibilityReasons: List<String>,
    val dataSha256: String,
    /** Marked phases overlapping this session (v2); empty for v1 files. */
    val protocolPhases: List<PhaseInterval> = emptyList(),
    /** The segment's ECG reference voltage and gain (its ecg_conversion); null without DEVICE_INFO. */
    val ecgVrefMv: Long? = null,
    val ecgGain: Long? = null
) {
    /** Input-referred millivolts per sample (datasheet transfer function, not a calibration), or null without DEVICE_INFO. */
    fun millivolts(): DoubleArray? {
        val vref = ecgVrefMv ?: return null
        val gain = ecgGain ?: return null
        return DoubleArray(ecgCounts.size) { ecgCounts[it] * vref.toDouble() / EcgExportContract.COUNTS_FULL_SCALE / gain }
    }
}

/** One validated v3 GSR series: gap-free raw ADS1115 counts with exact device times. */
class ExportedGsrSeries(
    val seriesId: String,
    val segmentIndex: Int,
    val runIndex: Int,
    val source: String,
    val deviceId: String,
    /** From DEVICE_INFO; null when the segment never received it. */
    val nominalSamplingRateHz: Long?,
    val measuredSamplingRateHz: Double?,
    val firstSampleIndex: Long,
    val deviceTimeUs: LongArray,
    val gsrCounts: IntArray,
    /** The ADC's full scale from DEVICE_INFO; null when unknown, and then no voltage can be given. */
    val fullScaleMillivolts: Long?,
    val qualityFlags: Set<DataQualityFlag>,
    val dataSha256: String,
    val protocolPhases: List<PhaseInterval>
) {
    /** Voltage at the ADS1115 input per sample, or null without DEVICE_INFO. Never skin conductance. */
    fun millivolts(): DoubleArray? = fullScaleMillivolts?.let { fs ->
        DoubleArray(gsrCounts.size) { gsrCounts[it] * fs / EcgExportContract.GSR_FULL_SCALE_COUNTS.toDouble() }
    }
}

/** A validated export file. */
class ExportedEcgFile(
    val sha256: String,
    val recordingId: String,
    val storageState: String,
    val recordingStatus: String,
    val integrity: RecordingIntegrity,
    val participantId: String?,
    val sessions: List<ExportedEcgSession>,
    val excludedSessions: Int,
    val schema: String = EcgExportContract.SCHEMA,
    val phaseMarkers: List<PhaseMarker> = emptyList(),
    /** v3: every stored GSR sample, in gap-free series; empty for v1 and v2 files. */
    val gsrSeries: List<ExportedGsrSeries> = emptyList()
)

/**
 * Reads and validates an "aimh.ecg-session-export.v3" file (or a v2 or v1 one)
 * against every rule of `docs/ECG_EXPORT_FORMAT.md`, the same rules the Python
 * reader applies. Any
 * violation rejects the whole file; nothing is repaired or guessed.
 */
object EcgExportReader {

    fun read(file: File, requireChecksumFile: Boolean = true): ExportedEcgFile {
        val bytes = file.readBytes()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
        val sidecar = File(file.path + EcgExportContract.CHECKSUM_SUFFIX)
        if (sidecar.exists()) {
            val declared = sidecar.readText(Charsets.US_ASCII).trim().substringBefore(' ')
            if (!Regex("[0-9a-f]{64}").matches(declared)) throw EcgExportException(listOf("checksum file is malformed"))
            if (declared != sha) throw EcgExportException(listOf("file does not match its checksum file (corrupted or edited)"))
        } else if (requireChecksumFile) {
            throw EcgExportException(listOf("checksum file ${sidecar.name} is missing"))
        }
        return parse(bytes, sha)
    }

    /** Validates export content whose checksum has already been handled by the caller. */
    fun parse(bytes: ByteArray, sha256: String): ExportedEcgFile {
        val root = try {
            StrictJson.parse(bytes)
        } catch (e: JsonSyntaxException) {
            throw EcgExportException(listOf("not valid JSON: ${e.message}"))
        }
        val v = Validator()
        val result = v.file(root, sha256)
        if (v.problems.isNotEmpty() || result == null) throw EcgExportException(v.problems.ifEmpty { listOf("invalid export") })
        return result
    }

    private val TOP = setOf(
        "schema", "exported_at_wall_ms", "exporter", "recording", "participant_id", "participant_id_status",
        "sessions", "excluded_sessions"
    )
    private val EXPORTER = setOf("app_id", "app_version")
    private val RECORDING = setOf(
        "recording_id", "storage_state", "recording_status", "started_at_wall_ms", "ended_at_wall_ms", "integrity", "segments"
    )
    private val COUNTERS = listOf(
        "ecg_samples", "gsr_samples", "ecg_invalid_samples", "lost_packets", "lost_samples", "duplicate_packets",
        "malformed_values", "transport_overflow_events", "samples_discarded_at_capacity", "link_losses", "segments"
    )
    private val PERSISTENCE_FLAGS = listOf("interrupted", "journal_damaged", "storage_write_failed")
    private val INTEGRITY = (COUNTERS + PERSISTENCE_FLAGS + listOf("app_lossless", "stream_complete", "issues")).toSet()
    private val SEGMENT = setOf(
        "segment_index", "source", "device_id", "device_name", "started_at_wall_ms", "ended_at_wall_ms", "end_reason",
        "end_detail", "device_info", "status_reports", "ecg_runs", "gsr_runs"
    )
    private val DEVICE_INFO = setOf(
        "firmware_version", "ecg_nominal_rate_hz", "ecg_ch2_gain", "ecg_ch1_gain", "ecg_vref_mv", "gsr_full_scale_mv",
        "gsr_nominal_rate_hz", "ads1292r_registers"
    )
    private val STATUS_BOOLS = listOf(
        "ads1292r_ready", "ecg_streaming", "test_signal_on", "ads1115_ready", "gsr_streaming", "drdy_timeout",
        "lead_off_not_monitored", "respiration_unverified", "gsr_unvalidated", "mtu_too_small"
    )
    private val STATUS_INTS = listOf(
        "ecg_frames", "ecg_missed", "ecg_bad_status", "gsr_samples", "gsr_timeouts", "ble_packets_dropped", "att_mtu",
        "control_rejected", "device_time_us"
    )
    private val ECG_RUN = setOf(
        "run_index", "stream_segment", "samples", "invalid_samples", "first_sample_index", "last_sample_index",
        "quality_flags", "gaps"
    )
    private val GSR_RUN = ECG_RUN - "invalid_samples"
    private val GAP = setOf("after_sample_index", "lost_samples", "lost_packets")
    private val SESSION = setOf(
        "session_id", "segment_index", "run_index", "source", "device_id", "nominal_sampling_rate_hz",
        "measured_sampling_rate_hz", "n_samples", "first_sample_index", "units", "timing", "ecg_conversion",
        "quality_flags", "start_reason", "end_reason", "inference_eligibility", "data_sha256", "device_time_us", "ecg_counts"
    )
    private val UNITS = setOf("ecg", "device_time")
    private val CONVERSION = setOf("vref_mv", "gain", "full_scale_counts")
    private val ELIGIBILITY = setOf("eligible", "reasons", "shorter_than_one_window")
    private val EXCLUDED = setOf("session_id", "segment_index", "run_index", "n_samples", "reason")
    private val GSR_SERIES = setOf(
        "gsr_series_id", "segment_index", "run_index", "source", "device_id", "nominal_sampling_rate_hz",
        "measured_sampling_rate_hz", "n_samples", "first_sample_index", "units", "timing", "gsr_conversion",
        "quality_flags", "protocol_phases", "data_sha256", "device_time_us", "gsr_counts"
    )
    private val GSR_UNITS = setOf("gsr", "device_time")
    private val GSR_CONVERSION = setOf("full_scale_mv", "full_scale_counts", "quantity")
    private val STORAGE_STATES = setOf("FINALIZED", "RECOVERED", "WRITE_FAILED", "DAMAGED")
    private val RECORDING_STATUSES = setOf("RECORDING", "STOPPED", "STOPPED_CAPACITY")
    private val SOURCES = setOf(EcgExportContract.SOURCE_SIMULATED, EcgExportContract.SOURCE_DEVICE)

    /** A listed run; [gaps] are (after_sample_index, lost_samples) pairs. */
    private class Run(val first: Long?, val last: Long?, val samples: Long?, val gaps: List<Pair<Long, Long>>)
    private class Segment(
        val source: String?,
        val deviceId: String?,
        val rateHz: Double?,
        val vrefMv: Long?,
        val gain: Long?,
        val ecgRuns: List<Run?>,
        val gsrFullScaleMv: Long?,
        val gsrRateHz: Long?,
        val gsrRuns: List<Run?>
    )

    private val MARKER = setOf("index", "phase", "task_label", "wall_ms", "segment_index", "device_time_us", "sample_index")
    private val PHASE = setOf("phase", "task_label", "after_device_time_us", "until_device_time_us")

    private class Validator {
        val problems = ArrayList<String>()
        private var version = EcgExportContract.schemaVersion(EcgExportContract.SCHEMA)!!
        private val v2: Boolean get() = version >= 2
        private val v3: Boolean get() = version >= 3
        private var intervals: List<PhaseInterval> = emptyList()

        fun file(root: Any?, sha256: String): ExportedEcgFile? {
            val schema = (root as? Map<*, *>)?.get("schema")
            val accepted = EcgExportContract.schemaVersion(schema)
            if (root is Map<*, *> && accepted == null) {
                problems += "unsupported schema $schema (expected ${EcgExportContract.SCHEMA}, " +
                    "${EcgExportContract.SCHEMA_V2} or ${EcgExportContract.SCHEMA_V1})"
                return null
            }
            version = accepted ?: version
            val top = obj("file", root, if (v3) TOP + "gsr_series" else TOP) ?: return null
            long("exported_at_wall_ms", top["exported_at_wall_ms"], min = 0)
            obj("exporter", top["exporter"], EXPORTER)?.let { e -> EXPORTER.forEach { str("exporter.$it", e[it]) } }
            val participant = top["participant_id"]
            val participantId = when {
                participant == null -> null
                participant is String && participant.isNotEmpty() -> participant
                else -> null.also { problems += "participant_id must be a non-empty string or null" }
            }
            val expectedStatus = if (participantId == null) EcgExportContract.PARTICIPANT_NOT_COLLECTED else "COLLECTED"
            if (top["participant_id_status"] != expectedStatus) {
                problems += "participant_id_status must be $expectedStatus when participant_id is ${participantId ?: "null"}"
            }

            val rec = obj("recording", top["recording"], if (v2) RECORDING + "phase_markers" else RECORDING) ?: return null
            val recordingId = str("recording.recording_id", rec["recording_id"], nonEmpty = true)
            val storageState = enumStr("recording.storage_state", rec["storage_state"], STORAGE_STATES)
            val status = enumStr("recording.recording_status", rec["recording_status"], RECORDING_STATUSES)
            long("recording.started_at_wall_ms", rec["started_at_wall_ms"], min = 0)
            val ended = rec["ended_at_wall_ms"]?.let { long("recording.ended_at_wall_ms", it, min = 0) }
            if (storageState == "FINALIZED") {
                if (status == "RECORDING") problems += "a FINALIZED recording cannot have status RECORDING"
                if (ended == null) problems += "a FINALIZED recording must have ended_at_wall_ms"
            }
            val integrity = integrity(rec["integrity"], storageState)
            val segments = list("recording.segments", rec["segments"])?.mapIndexed { k, s -> segment(k, s) }.orEmpty()
            if (integrity != null && integrity.segments != segments.size) {
                problems += "integrity.segments is ${integrity.segments} but ${segments.size} segments are listed"
            }
            val markers = if (v2) markers(rec["phase_markers"], segments.size) else emptyList()
            intervals = ProtocolPhases.intervals(markers)

            val ids = HashSet<String>()
            val sessions = list("sessions", top["sessions"])?.mapIndexedNotNull { k, s -> session("sessions[$k]", s, segments, ids) }.orEmpty()
            list("excluded_sessions", top["excluded_sessions"])?.forEachIndexed { k, x -> excluded("excluded_sessions[$k]", x, segments, ids) }
            val excludedCount = (top["excluded_sessions"] as? List<*>)?.size ?: 0
            val gsr = if (v3) {
                list("gsr_series", top["gsr_series"])?.mapIndexedNotNull { k, x -> gsrSeries("gsr_series[$k]", x, segments, ids) }.orEmpty()
            } else {
                emptyList()
            }
            if (v3 && problems.isEmpty()) gsrCoverage(gsr, segments, integrity)
            if (problems.isNotEmpty() || recordingId == null || storageState == null || status == null || integrity == null) return null
            val schemaName = when (version) {
                1 -> EcgExportContract.SCHEMA_V1
                2 -> EcgExportContract.SCHEMA_V2
                else -> EcgExportContract.SCHEMA
            }
            return ExportedEcgFile(sha256, recordingId, storageState, status, integrity, participantId, sessions,
                excludedCount, schemaName, markers, gsr)
        }

        /** v3: one GSR series, every field checked against its segment, its run and its own samples. */
        private fun gsrSeries(p: String, value: Any?, segments: List<Segment?>, ids: MutableSet<String>): ExportedGsrSeries? {
            val m = obj(p, value, GSR_SERIES) ?: return null
            val before = problems.size
            val id = str("$p.gsr_series_id", m["gsr_series_id"], nonEmpty = true)
            if (id != null && !ids.add(id)) problems += "$p.gsr_series_id $id is not unique"
            val segIndex = long("$p.segment_index", m["segment_index"], min = 0)
            val runIndex = long("$p.run_index", m["run_index"], min = 0)
            val seg = segIndex?.let { segments.getOrNull(it.toInt()) }
            val run = runIndex?.let { seg?.gsrRuns?.getOrNull(it.toInt()) }
            if (segIndex != null && runIndex != null && run == null) problems += "$p refers to a segment or GSR run that is not listed"
            val source = enumStr("$p.source", m["source"], SOURCES)
            val deviceId = str("$p.device_id", m["device_id"])
            if (seg != null && (source != seg.source || deviceId != seg.deviceId)) problems += "$p source or device_id differs from its segment"
            val nominal = m["nominal_sampling_rate_hz"]?.let { long("$p.nominal_sampling_rate_hz", it, min = 1) }
            if (seg != null && m["nominal_sampling_rate_hz"] != seg.gsrRateHz) {
                problems += "$p.nominal_sampling_rate_hz must be its segment's DEVICE_INFO gsr_nominal_rate_hz (null without DEVICE_INFO)"
            }
            val n = long("$p.n_samples", m["n_samples"], min = 1)
            val first = long("$p.first_sample_index", m["first_sample_index"])
            if (run?.first != null && run.last != null && first != null && n != null && (first < run.first || first + n - 1 > run.last)) {
                problems += "$p lies outside its run's sample indices"
            }
            obj("$p.units", m["units"], GSR_UNITS)?.let { u ->
                if (u["gsr"] != EcgExportContract.GSR_UNIT || u["device_time"] != EcgExportContract.DEVICE_TIME_UNIT) {
                    problems += "$p.units must be gsr=${EcgExportContract.GSR_UNIT}, device_time=${EcgExportContract.DEVICE_TIME_UNIT}"
                }
            }
            if (m["timing"] != EcgExportContract.GSR_TIMING) problems += "$p.timing must be ${EcgExportContract.GSR_TIMING}"
            var fullScale: Long? = null
            val conv = m["gsr_conversion"]
            if (conv == null) {
                if (seg?.gsrFullScaleMv != null) problems += "$p.gsr_conversion is null although its segment has DEVICE_INFO"
            } else {
                obj("$p.gsr_conversion", conv, GSR_CONVERSION)?.let { c ->
                    fullScale = c["full_scale_mv"] as? Long
                    if (seg != null && c["full_scale_mv"] != seg.gsrFullScaleMv) problems += "$p.gsr_conversion differs from its segment's DEVICE_INFO"
                    if (c["full_scale_counts"] != EcgExportContract.GSR_FULL_SCALE_COUNTS) {
                        problems += "$p.gsr_conversion.full_scale_counts must be ${EcgExportContract.GSR_FULL_SCALE_COUNTS}"
                    }
                    if (c["quantity"] != EcgExportContract.GSR_QUANTITY) problems += "$p.gsr_conversion.quantity must be ${EcgExportContract.GSR_QUANTITY}"
                }
            }
            val flags = flags("$p.quality_flags", m["quality_flags"])
            if (flags != null && source != null && (DataQualityFlag.SIMULATED in flags) != (source == EcgExportContract.SOURCE_SIMULATED)) {
                problems += "$p: the SIMULATED flag and source \"$source\" disagree (provenance inconsistent)"
            }
            val times = longArray("$p.device_time_us", m["device_time_us"], 0, Long.MAX_VALUE)
            val counts = longArray("$p.gsr_counts", m["gsr_counts"], EcgExportContract.GSR_COUNTS_MIN, EcgExportContract.GSR_COUNTS_MAX)
                ?.let { a -> IntArray(a.size) { a[it].toInt() } }
            if (n != null && (times?.size?.toLong() != n || counts?.size?.toLong() != n)) {
                problems += "$p: n_samples is $n but device_time_us has ${times?.size} and gsr_counts ${counts?.size} entries"
            }
            var measured: Double? = null
            if (times != null) {
                for (k in 1 until times.size) {
                    if (times[k] < times[k - 1]) {
                        problems += "$p.device_time_us goes back at position $k"
                        break
                    }
                }
                val recomputed = GsrSeriesAssembler.measuredRateHz(times)
                val declared = m["measured_sampling_rate_hz"]
                measured = if (declared == null) null else positive("$p.measured_sampling_rate_hz", declared)
                if ((recomputed == null) != (declared == null)) {
                    problems += "$p.measured_sampling_rate_hz must be null exactly when there is one sample or no time span"
                } else if (recomputed != null && measured != null &&
                    kotlin.math.abs(measured - recomputed) > EcgExportContract.MEASURED_RATE_TOLERANCE * recomputed
                ) {
                    problems += "$p.measured_sampling_rate_hz $measured contradicts the timestamps ($recomputed)"
                }
            }
            val sha = str("$p.data_sha256", m["data_sha256"])
            if (times != null && counts != null && sha != null && sha != EcgExportContract.dataSha256(times, counts)) {
                problems += "$p.data_sha256 does not match the samples"
            }
            val phases = if (times != null && times.isNotEmpty() && segIndex != null) {
                phases(p, m["protocol_phases"], segIndex.toInt(), times)
            } else {
                emptyList()
            }
            if (problems.size > before) return null
            return ExportedGsrSeries(id!!, segIndex!!.toInt(), runIndex!!.toInt(), source!!, deviceId!!, nominal, measured,
                first!!, times!!, counts!!, fullScale, flags!!, sha!!, phases)
        }

        /**
         * v3: the series of each GSR run hold exactly its samples, in order, starting and ending with
         * the run, and break only at the run's listed gaps (those that lost samples); together they hold
         * every stored GSR sample.
         */
        private fun gsrCoverage(series: List<ExportedGsrSeries>, segments: List<Segment?>, integrity: RecordingIntegrity?) {
            val byRun = series.groupBy { it.segmentIndex to it.runIndex }
            segments.forEachIndexed { s, seg ->
                seg?.gsrRuns?.forEachIndexed eachRun@{ r, run ->
                    if (run?.samples == null) return@eachRun
                    val p = "recording.segments[$s].gsr_runs[$r]"
                    val list = byRun[s to r].orEmpty()
                    val held = list.sumOf { it.gsrCounts.size.toLong() }
                    if (held != run.samples) {
                        problems += "$p has ${run.samples} samples but its gsr_series hold $held"
                        return@eachRun
                    }
                    if (list.isEmpty()) return@eachRun
                    val lastOf = { x: ExportedGsrSeries -> x.firstSampleIndex + x.gsrCounts.size - 1 }
                    if (list.first().firstSampleIndex != run.first || lastOf(list.last()) != run.last) {
                        problems += "$p: its gsr_series do not start and end with the run"
                    }
                    val breaks = list.zipWithNext { a, b -> lastOf(a) to (b.firstSampleIndex - lastOf(a) - 1) }
                    if (breaks.any { it.second <= 0 }) {
                        problems += "$p: its gsr_series overlap, touch or are out of order"
                    } else if (breaks != run.gaps.filter { it.second > 0 }) {
                        problems += "$p: its gsr_series break where the run lists no gap, or a gap has no break"
                    }
                }
            }
            val total = series.sumOf { it.gsrCounts.size.toLong() }
            if (integrity != null && total != integrity.gsrSamples) {
                problems += "integrity.gsr_samples is ${integrity.gsrSamples} but the gsr_series hold $total"
            }
        }

        /** v2 phase marks: in order, known phases, labels only on starts, device time never going back per segment. */
        private fun markers(value: Any?, segmentCount: Int): List<PhaseMarker> {
            val out = ArrayList<PhaseMarker>()
            val lastTime = HashMap<Long, Long>()
            list("recording.phase_markers", value)?.forEachIndexed { k, x ->
                val p = "recording.phase_markers[$k]"
                val m = obj(p, x, MARKER) ?: return@forEachIndexed
                if (long("$p.index", m["index"]) != k.toLong()) problems += "$p.index must be $k"
                val phase = m["phase"]?.let { enumStr("$p.phase", it, ProtocolPhase.entries.map { e -> e.name }.toSet()) }
                val label = m["task_label"]?.let { str("$p.task_label", it, nonEmpty = true) }
                if (label != null && (m["phase"] == null || label.length > ProtocolPhases.MAX_TASK_LABEL_CHARS)) {
                    problems += "$p.task_label is allowed only on a phase start, up to ${ProtocolPhases.MAX_TASK_LABEL_CHARS} characters"
                }
                val wall = long("$p.wall_ms", m["wall_ms"], min = 0)
                val seg = long("$p.segment_index", m["segment_index"], min = 0, max = segmentCount - 1L)
                val t = long("$p.device_time_us", m["device_time_us"], min = 0)
                val idx = long("$p.sample_index", m["sample_index"], min = 0)
                if (seg != null && t != null) {
                    lastTime[seg]?.let { if (t < it) problems += "$p goes back in device time within segment $seg" }
                    lastTime[seg] = t
                }
                if (wall != null && seg != null && t != null && idx != null && (m["phase"] == null || phase != null)) {
                    out += PhaseMarker(k, phase?.let { ProtocolPhase.valueOf(it) }, label, wall, seg.toInt(), t, idx)
                }
            }
            return out
        }

        /** v2: the session's phases must be exactly those its segment's marks give over its time span. */
        private fun phases(p: String, value: Any?, segIndex: Int, times: LongArray): List<PhaseInterval> {
            val listed = ArrayList<PhaseInterval>()
            list("$p.protocol_phases", value)?.forEachIndexed { k, x ->
                val q = "$p.protocol_phases[$k]"
                val m = obj(q, x, PHASE) ?: return@forEachIndexed
                val phase = enumStr("$q.phase", m["phase"], ProtocolPhase.entries.map { it.name }.toSet())
                val label = m["task_label"]?.let { str("$q.task_label", it, nonEmpty = true) }
                val after = long("$q.after_device_time_us", m["after_device_time_us"], min = 0)
                val until = m["until_device_time_us"]?.let { long("$q.until_device_time_us", it, min = 0) }
                if (phase != null && after != null && (m["until_device_time_us"] == null || until != null)) {
                    listed += PhaseInterval(segIndex, ProtocolPhase.valueOf(phase), label, after, until)
                }
            }
            val expected = ProtocolPhases.overlapping(intervals, segIndex, times.first(), times.last())
            if (listed != expected) problems += "$p.protocol_phases do not match the phase marks for this session's time span"
            return expected
        }

        private fun integrity(value: Any?, storageState: String?): RecordingIntegrity? {
            val m = obj("recording.integrity", value, INTEGRITY) ?: return null
            val c = COUNTERS.associateWith { long("integrity.$it", m[it], min = 0) }
            val f = PERSISTENCE_FLAGS.associateWith { bool("integrity.$it", m[it]) }
            if (c.values.any { it == null } || f.values.any { it == null }) return null
            if (c.getValue("link_losses")!! > Int.MAX_VALUE || c.getValue("segments")!! > Int.MAX_VALUE) {
                problems += "integrity counters out of range"
                return null
            }
            val i = RecordingIntegrity(
                ecgSamples = c.getValue("ecg_samples")!!, gsrSamples = c.getValue("gsr_samples")!!,
                ecgInvalidSamples = c.getValue("ecg_invalid_samples")!!, lostPackets = c.getValue("lost_packets")!!,
                lostSamples = c.getValue("lost_samples")!!, duplicatePackets = c.getValue("duplicate_packets")!!,
                malformedValues = c.getValue("malformed_values")!!,
                transportOverflowEvents = c.getValue("transport_overflow_events")!!,
                samplesDiscardedAtCapacity = c.getValue("samples_discarded_at_capacity")!!,
                linkLosses = c.getValue("link_losses")!!.toInt(), segments = c.getValue("segments")!!.toInt(),
                interrupted = f.getValue("interrupted")!!, journalDamaged = f.getValue("journal_damaged")!!,
                storageWriteFailed = f.getValue("storage_write_failed")!!
            )
            if (m["app_lossless"] != i.appLossless) problems += "integrity.app_lossless contradicts the counters (must be ${i.appLossless})"
            if (m["stream_complete"] != i.streamComplete) problems += "integrity.stream_complete contradicts the counters (must be ${i.streamComplete})"
            if (m["issues"] != i.issues.map { it.name }) problems += "integrity.issues must be ${i.issues.map { it.name }}"
            when (storageState) {
                "RECOVERED" -> if (!i.interrupted) problems += "a RECOVERED recording must be marked interrupted"
                "WRITE_FAILED" -> if (!i.storageWriteFailed) problems += "a WRITE_FAILED recording must be marked storage_write_failed"
                "DAMAGED" -> if (!i.journalDamaged) problems += "a DAMAGED recording must be marked journal_damaged"
                "FINALIZED" -> if (i.interrupted || i.storageWriteFailed || i.journalDamaged) {
                    problems += "a FINALIZED recording cannot be interrupted, damaged or write-failed"
                }
            }
            return i
        }

        private fun segment(k: Int, value: Any?): Segment? {
            val p = "recording.segments[$k]"
            val m = obj(p, value, SEGMENT) ?: return null
            if (long("$p.segment_index", m["segment_index"]) != k.toLong()) problems += "$p.segment_index must be $k"
            val source = enumStr("$p.source", m["source"], SOURCES)
            val deviceId = str("$p.device_id", m["device_id"])
            str("$p.device_name", m["device_name"])
            long("$p.started_at_wall_ms", m["started_at_wall_ms"], min = 0)
            m["ended_at_wall_ms"]?.let { long("$p.ended_at_wall_ms", it, min = 0) }
            m["end_reason"]?.let { enumStr("$p.end_reason", it, SegmentEndReason.entries.map { e -> e.name }.toSet()) }
            m["end_detail"]?.let { str("$p.end_detail", it) }
            var rate: Double? = null
            var vref: Long? = null
            var gain: Long? = null
            var gsrFullScale: Long? = null
            var gsrRate: Long? = null
            m["device_info"]?.let { di ->
                obj("$p.device_info", di, DEVICE_INFO)?.let { d ->
                    str("$p.device_info.firmware_version", d["firmware_version"])
                    rate = positive("$p.device_info.ecg_nominal_rate_hz", d["ecg_nominal_rate_hz"])
                    gain = long("$p.device_info.ecg_ch2_gain", d["ecg_ch2_gain"], min = 1)
                    long("$p.device_info.ecg_ch1_gain", d["ecg_ch1_gain"], min = 1)
                    vref = long("$p.device_info.ecg_vref_mv", d["ecg_vref_mv"], min = 1)
                    gsrFullScale = long("$p.device_info.gsr_full_scale_mv", d["gsr_full_scale_mv"], min = 1)
                    gsrRate = long("$p.device_info.gsr_nominal_rate_hz", d["gsr_nominal_rate_hz"], min = 1)
                    list("$p.device_info.ads1292r_registers", d["ads1292r_registers"])?.forEachIndexed { r, x ->
                        long("$p.device_info.ads1292r_registers[$r]", x, min = 0, max = 255)
                    }
                }
            }
            list("$p.status_reports", m["status_reports"])?.forEachIndexed { r, s ->
                val q = "$p.status_reports[$r]"
                obj(q, s, (STATUS_BOOLS + STATUS_INTS).toSet())?.let { st ->
                    STATUS_BOOLS.forEach { bool("$q.$it", st[it]) }
                    STATUS_INTS.forEach { long("$q.$it", st[it], min = 0) }
                }
            }
            val ecgRuns = list("$p.ecg_runs", m["ecg_runs"])?.mapIndexed { r, x -> run("$p.ecg_runs[$r]", r, x, ECG_RUN) }.orEmpty()
            val gsrRuns = list("$p.gsr_runs", m["gsr_runs"])?.mapIndexed { r, x -> run("$p.gsr_runs[$r]", r, x, GSR_RUN) }.orEmpty()
            return Segment(source, deviceId, rate, vref, gain, ecgRuns, gsrFullScale, gsrRate, gsrRuns)
        }

        private fun run(p: String, k: Int, value: Any?, keys: Set<String>): Run? {
            val m = obj(p, value, keys) ?: return null
            if (long("$p.run_index", m["run_index"]) != k.toLong()) problems += "$p.run_index must be $k"
            long("$p.stream_segment", m["stream_segment"])
            val samples = long("$p.samples", m["samples"], min = 0)
            if ("invalid_samples" in keys) {
                val invalid = long("$p.invalid_samples", m["invalid_samples"], min = 0)
                if (invalid != null && samples != null && invalid > samples) problems += "$p.invalid_samples exceeds samples"
            }
            val first = m["first_sample_index"]?.let { long("$p.first_sample_index", it) }
            val last = m["last_sample_index"]?.let { long("$p.last_sample_index", it) }
            if (samples != null && (samples == 0L) != (first == null || last == null)) {
                problems += "$p first/last_sample_index must be null exactly when the run is empty"
            }
            if (first != null && last != null && last < first) problems += "$p.last_sample_index precedes first_sample_index"
            flags("$p.quality_flags", m["quality_flags"])
            val gaps = ArrayList<Pair<Long, Long>>()
            list("$p.gaps", m["gaps"])?.forEachIndexed { g, x ->
                obj("$p.gaps[$g]", x, GAP)?.let { gap ->
                    val after = long("$p.gaps[$g].after_sample_index", gap["after_sample_index"])
                    val lost = long("$p.gaps[$g].lost_samples", gap["lost_samples"], min = 0)
                    long("$p.gaps[$g].lost_packets", gap["lost_packets"], min = 0)
                    if (after != null && lost != null) gaps += after to lost
                }
            }
            return Run(first, last, samples, gaps)
        }

        private fun session(p: String, value: Any?, segments: List<Segment?>, ids: MutableSet<String>): ExportedEcgSession? {
            val m = obj(p, value, if (v2) SESSION + "protocol_phases" else SESSION) ?: return null
            val before = problems.size
            val id = str("$p.session_id", m["session_id"], nonEmpty = true)
            if (id != null && !ids.add(id)) problems += "$p.session_id $id is not unique"
            val segIndex = long("$p.segment_index", m["segment_index"], min = 0)
            val runIndex = long("$p.run_index", m["run_index"], min = 0)
            val seg = segIndex?.let { segments.getOrNull(it.toInt()) }
            val run = runIndex?.let { seg?.ecgRuns?.getOrNull(it.toInt()) }
            if (segIndex != null && runIndex != null && run == null) problems += "$p refers to a segment or ECG run that is not listed"
            val source = enumStr("$p.source", m["source"], SOURCES)
            val deviceId = str("$p.device_id", m["device_id"])
            if (seg != null && (source != seg.source || deviceId != seg.deviceId)) problems += "$p source or device_id differs from its segment"
            val rate = positive("$p.nominal_sampling_rate_hz", m["nominal_sampling_rate_hz"])
            if (seg != null && rate != null && rate != seg.rateHz) problems += "$p.nominal_sampling_rate_hz differs from its segment's DEVICE_INFO"
            val n = long("$p.n_samples", m["n_samples"], min = 1)
            val first = long("$p.first_sample_index", m["first_sample_index"])
            if (run?.first != null && run.last != null && first != null && n != null && (first < run.first || first + n - 1 > run.last)) {
                problems += "$p lies outside its run's sample indices"
            }
            obj("$p.units", m["units"], UNITS)?.let { u ->
                if (u["ecg"] != EcgExportContract.ECG_UNIT || u["device_time"] != EcgExportContract.DEVICE_TIME_UNIT) {
                    problems += "$p.units must be ecg=${EcgExportContract.ECG_UNIT}, device_time=${EcgExportContract.DEVICE_TIME_UNIT}"
                }
            }
            if (m["timing"] != EcgExportContract.TIMING) problems += "$p.timing must be ${EcgExportContract.TIMING}"
            obj("$p.ecg_conversion", m["ecg_conversion"], CONVERSION)?.let { c ->
                if (seg != null && (c["vref_mv"] != seg.vrefMv || c["gain"] != seg.gain)) problems += "$p.ecg_conversion differs from its segment's DEVICE_INFO"
                if (c["full_scale_counts"] != EcgExportContract.COUNTS_FULL_SCALE) problems += "$p.ecg_conversion.full_scale_counts must be ${EcgExportContract.COUNTS_FULL_SCALE}"
            }
            val flags = flags("$p.quality_flags", m["quality_flags"])
            if (flags != null && source != null && (DataQualityFlag.SIMULATED in flags) != (source == EcgExportContract.SOURCE_SIMULATED)) {
                problems += "$p: the SIMULATED flag and source \"$source\" disagree (provenance inconsistent)"
            }
            str("$p.start_reason", m["start_reason"])
            str("$p.end_reason", m["end_reason"])

            val times = longArray("$p.device_time_us", m["device_time_us"], 0, Long.MAX_VALUE)
            val counts = longArray("$p.ecg_counts", m["ecg_counts"], EcgExportContract.COUNTS_MIN, EcgExportContract.COUNTS_FULL_SCALE)
                ?.let { a -> IntArray(a.size) { a[it].toInt() } }
            if (n != null && (times?.size?.toLong() != n || counts?.size?.toLong() != n)) {
                problems += "$p: n_samples is $n but device_time_us has ${times?.size} and ecg_counts ${counts?.size} entries"
            }
            var measured: Double? = null
            if (times != null && rate != null) {
                val maxStep = EcgExportContract.GAP_TOLERANCE_FACTOR * 1_000_000.0 / rate
                for (k in 1 until times.size) {
                    val step = times[k] - times[k - 1]
                    if (step <= 0) {
                        problems += "$p.device_time_us is not strictly increasing at position $k"
                        break
                    }
                    if (step > maxStep) {
                        problems += "$p.device_time_us step of $step us at position $k exceeds ${EcgExportContract.GAP_TOLERANCE_FACTOR}x the nominal period"
                        break
                    }
                }
                val recomputed = EcgSessionAssembler.measuredRateHz(times)
                val declared = m["measured_sampling_rate_hz"]
                measured = if (declared == null) null else positive("$p.measured_sampling_rate_hz", declared)
                if ((recomputed == null) != (declared == null)) {
                    problems += "$p.measured_sampling_rate_hz must be null exactly when there is one sample"
                } else if (recomputed != null && measured != null &&
                    kotlin.math.abs(measured - recomputed) > EcgExportContract.MEASURED_RATE_TOLERANCE * recomputed
                ) {
                    problems += "$p.measured_sampling_rate_hz $measured contradicts the timestamps ($recomputed)"
                }
            }
            val sha = str("$p.data_sha256", m["data_sha256"])
            if (times != null && counts != null && sha != null && sha != EcgExportContract.dataSha256(times, counts)) {
                problems += "$p.data_sha256 does not match the samples"
            }

            var eligible: Boolean? = null
            var reasons: List<String>? = null
            obj("$p.inference_eligibility", m["inference_eligibility"], ELIGIBILITY)?.let { e ->
                eligible = bool("$p.inference_eligibility.eligible", e["eligible"])
                reasons = list("$p.inference_eligibility.reasons", e["reasons"])?.mapIndexedNotNull { r, x ->
                    str("$p.inference_eligibility.reasons[$r]", x)
                }
                val short = bool("$p.inference_eligibility.shorter_than_one_window", e["shorter_than_one_window"])
                if (eligible != null && reasons != null && eligible != reasons!!.isEmpty()) {
                    problems += "$p.inference_eligibility: eligible must be true exactly when there are no reasons"
                }
                if (short != null && n != null && rate != null && short != (n < EcgSessionAssembler.WINDOW_SECONDS * rate)) {
                    problems += "$p.inference_eligibility.shorter_than_one_window contradicts n_samples and rate"
                }
                if (eligible == true) {
                    val allowed = source in EcgExportContract.INFERENCE_VALIDATED_SOURCES &&
                        EcgExportContract.SUPPORTED_SAMPLING_RATES_HZ.any { it == rate } &&
                        flags != null && DataQualityFlag.SIMULATED !in flags && DataQualityFlag.TEST_SIGNAL !in flags
                    if (!allowed) problems += "$p claims eligibility for inference that the contract does not allow (source $source, $rate Hz)"
                }
            }
            val phases = if (v2 && times != null && times.isNotEmpty() && segIndex != null) {
                phases(p, m["protocol_phases"], segIndex.toInt(), times)
            } else {
                emptyList()
            }
            if (problems.size > before) return null
            return ExportedEcgSession(
                id!!, segIndex!!.toInt(), runIndex!!.toInt(), source!!, deviceId!!, rate!!, measured, first!!,
                times!!, counts!!, flags!!, eligible!!, reasons!!, sha!!, phases, seg?.vrefMv, seg?.gain
            )
        }

        private fun excluded(p: String, value: Any?, segments: List<Segment?>, ids: MutableSet<String>) {
            val m = obj(p, value, EXCLUDED) ?: return
            val id = str("$p.session_id", m["session_id"], nonEmpty = true)
            if (id != null && !ids.add(id)) problems += "$p.session_id $id is not unique"
            val seg = long("$p.segment_index", m["segment_index"], min = 0)?.let { segments.getOrNull(it.toInt()) }
            val runIndex = long("$p.run_index", m["run_index"], min = 0)
            if (seg == null || runIndex == null || seg.ecgRuns.getOrNull(runIndex.toInt()) == null) {
                problems += "$p refers to a segment or ECG run that is not listed"
            } else if (seg.rateHz != null) {
                problems += "$p is excluded for an unknown rate, but its segment declares one"
            }
            long("$p.n_samples", m["n_samples"], min = 1)
            str("$p.reason", m["reason"], nonEmpty = true)
        }

        // ---- typed access ----------------------------------------------------

        fun obj(path: String, value: Any?, keys: Set<String>): Map<String, Any?>? {
            if (value !is Map<*, *>) {
                problems += "$path must be an object"
                return null
            }
            @Suppress("UNCHECKED_CAST")
            val m = value as Map<String, Any?>
            val missing = keys - m.keys
            val unknown = m.keys - keys
            if (missing.isNotEmpty()) problems += "$path is missing ${missing.sorted()}"
            if (unknown.isNotEmpty()) problems += "$path has unknown keys ${unknown.sorted()}"
            return if (missing.isEmpty()) m else null
        }

        fun str(path: String, value: Any?, nonEmpty: Boolean = false): String? {
            if (value !is String || (nonEmpty && value.isEmpty())) {
                problems += "$path must be a${if (nonEmpty) " non-empty" else ""} string"
                return null
            }
            return value
        }

        fun enumStr(path: String, value: Any?, allowed: Set<String>): String? {
            if (value !is String || value !in allowed) {
                problems += "$path must be one of ${allowed.sorted()}"
                return null
            }
            return value
        }

        fun long(path: String, value: Any?, min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE): Long? {
            if (value !is Long || value < min || value > max) {
                problems += "$path must be an integer in [$min, $max]"
                return null
            }
            return value
        }

        fun positive(path: String, value: Any?): Double? {
            val d = when (value) {
                is Long -> value.toDouble()
                is Double -> value
                else -> null
            }
            if (d == null || !d.isFinite() || d <= 0.0) {
                problems += "$path must be a finite number > 0"
                return null
            }
            return d
        }

        fun bool(path: String, value: Any?): Boolean? {
            if (value !is Boolean) {
                problems += "$path must be true or false"
                return null
            }
            return value
        }

        fun list(path: String, value: Any?): List<Any?>? {
            if (value !is List<*>) {
                problems += "$path must be an array"
                return null
            }
            return value
        }

        fun longArray(path: String, value: Any?, min: Long, max: Long): LongArray? {
            val l = list(path, value) ?: return null
            val out = LongArray(l.size)
            for ((k, x) in l.withIndex()) {
                if (x !is Long || x < min || x > max) {
                    problems += "$path[$k] must be an integer in [$min, $max]"
                    return null
                }
                out[k] = x
            }
            return out
        }

        fun flags(path: String, value: Any?): Set<DataQualityFlag>? {
            val l = list(path, value) ?: return null
            val names = DataQualityFlag.entries.associateBy { it.name }
            val out = LinkedHashSet<DataQualityFlag>()
            for (x in l) {
                val f = (x as? String)?.let(names::get)
                if (f == null || !out.add(f)) {
                    problems += "$path must list known quality flags, each once"
                    return null
                }
            }
            return out
        }
    }
}
