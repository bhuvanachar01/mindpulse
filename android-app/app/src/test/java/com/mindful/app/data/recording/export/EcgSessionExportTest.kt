package com.mindful.app.data.recording.export

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.EcgSessionAssembler
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.SIM
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.gsr
import com.mindful.app.data.recording.RecordingFixtures.info
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.data.recording.store.toHex
import com.mindful.app.data.recording.PhaseInterval
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecordingState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class EcgSessionExportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `the golden export is reproduced byte for byte`() {
        val result = goldenExport(tmp.newFolder("golden"))
        val actual = File(result.filePath).readBytes()
        val expected = javaClass.getResourceAsStream("/$GOLDEN")?.readBytes()
        if (expected == null || !expected.contentEquals(actual)) {
            val out = File("build/golden").apply { mkdirs() }
            File(out, GOLDEN).writeBytes(actual)
            File(out, "$GOLDEN.sha256").writeBytes(File(result.checksumFilePath).readBytes())
            fail("export differs from src/test/resources/$GOLDEN; the new output is in ${out.absolutePath}. " +
                "Update the golden file (and the Python fixture) only for an intended format change.")
        }
        assertEquals(String(javaClass.getResourceAsStream("/$GOLDEN.sha256")!!.readBytes()), File(result.checksumFilePath).readText())
    }

    @Test
    fun `an export reads back with exactly the sessions it was written from`() {
        val recording = goldenRecording()
        val assembled = EcgSessionAssembler.assemble(recording)
        val result = EcgSessionExporter.export(recording, StoredRecordingState.FINALIZED, PROVENANCE, EXPORTED_AT, tmp.root)
        assertTrue(result.verified)
        assertEquals(3, result.sessionsExported)
        assertEquals(1, result.sessionsExcluded)
        assertEquals(0, result.sessionsEligibleForInference)

        val file = EcgExportReader.read(File(result.filePath))
        assertEquals(recording.recordingId, file.recordingId)
        assertEquals(recording.integrity, file.integrity)
        assertEquals(null, file.participantId)
        val exported = assembled.filter { it.nominalSamplingRateHz != null }
        assertEquals(exported.size, file.sessions.size)
        exported.zip(file.sessions).forEach { (a, r) ->
            assertEquals(a.sessionId, r.sessionId)
            assertEquals(a.segmentIndex, r.segmentIndex)
            assertEquals(a.runIndex, r.runIndex)
            assertEquals(EcgExportContract.sourceName(a.source), r.source)
            assertEquals(a.deviceId, r.deviceId)
            assertEquals(a.nominalSamplingRateHz!!, r.nominalSamplingRateHz, 0.0)
            assertEquals(a.measuredSamplingRateHz!!, r.measuredSamplingRateHz!!, 0.0)
            assertEquals(a.firstSampleIndex, r.firstSampleIndex)
            assertArrayEquals(a.ecgCounts, r.ecgCounts)
            assertArrayEquals(a.deviceTimeUs, r.deviceTimeUs)
            assertEquals(a.qualityFlags, r.qualityFlags)
            assertEquals(a.eligibility.eligibleForInference, r.eligibleForInference)
            assertEquals(a.eligibility.reasons, r.eligibilityReasons)
        }
    }

    @Test
    fun `gaps, provenance and refusals are carried, and an unknown rate is never guessed`() {
        val file = EcgExportReader.read(File(goldenExport(tmp.root).filePath))
        val (beforeGap, afterGap, simulated) = file.sessions
        assertEquals(40, beforeGap.ecgCounts.size)
        assertEquals(30, afterGap.ecgCounts.size)
        assertEquals(61L, afterGap.firstSampleIndex)   // the 20 lost samples are not there
        assertEquals("aimh-device", beforeGap.source)
        assertTrue(beforeGap.eligibilityReasons.any { it.startsWith("AIMH device ECG path is not validated") })
        assertTrue(beforeGap.eligibilityReasons.any { it.startsWith("sampling rate 125 Hz is not supported") })
        assertEquals("simulated", simulated.source)
        assertTrue(DataQualityFlag.SIMULATED in simulated.qualityFlags)
        assertTrue(simulated.eligibilityReasons.contains("simulated data is never processed for inference"))
        assertTrue(file.sessions.none { it.eligibleForInference })
        assertEquals(1, file.excludedSessions)   // the segment without DEVICE_INFO
        assertEquals(40L, file.integrity.lostSamples)   // 20 ECG and 20 GSR samples
        assertFalse(file.integrity.streamComplete)
        assertTrue(file.integrity.appLossless)
    }

    @Test
    fun `a corrupted or edited file is refused`() {
        val dir = tmp.newFolder("corrupt")
        goldenExport(dir)
        val good = File(dir, "rec-1700000000000${EcgExportContract.FILE_SUFFIX}")
        val bytes = good.readBytes()

        val flipped = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x04).toByte() }
        good.writeBytes(flipped)
        assertRefused(good, "does not match its checksum file")

        good.writeBytes(bytes.copyOf(bytes.size - 40))
        File(good.path + EcgExportContract.CHECKSUM_SUFFIX).writeText(sha256(bytes.copyOf(bytes.size - 40)) + "  x\n")
        assertRefused(good, "not valid JSON")

        good.writeBytes(bytes)
        File(good.path + EcgExportContract.CHECKSUM_SUFFIX).delete()
        assertRefused(good, "checksum file")
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `every rule of the contract rejects the file that breaks it`() {
        val cases: List<Pair<String, (MutableMap<String, Any?>) -> Unit>> = listOf(
            "unsupported schema" to { r -> r["schema"] = "aimh.ecg-session-export.v4" },
            "file has unknown keys [gsr_series]" to { r -> r["schema"] = EcgExportContract.SCHEMA_V2 },
            "file is missing [gsr_series]" to { r -> r.remove("gsr_series") },
            "gsr_counts[2] must be an integer in [-32768, 32767]" to { r -> gsrCounts(r, 0)[2] = 40_000L },
            "gsr_series[0]: n_samples is 11" to { r -> gsr(r, 0)["n_samples"] = 11L },
            "gsr_series[0].device_time_us goes back at position 3" to { r -> gsrTimes(r, 0)[3] = (gsrTimes(r, 0)[2] as Long) - 1 },
            "gsr_series[0].measured_sampling_rate_hz 128.0 contradicts the timestamps" to { r ->
                gsr(r, 0)["measured_sampling_rate_hz"] = 128.0
            },
            "gsr_series[0].nominal_sampling_rate_hz must be its segment's DEVICE_INFO" to { r -> gsr(r, 0)["nominal_sampling_rate_hz"] = 100L },
            "gsr_series[2].nominal_sampling_rate_hz must be its segment's DEVICE_INFO" to { r -> gsr(r, 2)["nominal_sampling_rate_hz"] = 128L },
            "gsr_series[0].gsr_conversion differs from its segment's DEVICE_INFO" to { r -> gsrConversion(r, 0)["full_scale_mv"] = 2_048L },
            "gsr_series[0].gsr_conversion is null although its segment has DEVICE_INFO" to { r -> gsr(r, 0)["gsr_conversion"] = null },
            "gsr_conversion.quantity must be" to { r -> gsrConversion(r, 0)["quantity"] = "MICROSIEMENS" },
            "gsr_series[0].units must be gsr=" to { r -> (gsr(r, 0)["units"] as MutableMap<String, Any?>)["gsr"] = "uS" },
            "gsr_series[0] refers to a segment or GSR run that is not listed" to { r -> gsr(r, 0)["run_index"] = 5L },
            "gsr_series[0]: the SIMULATED flag" to { r -> (gsr(r, 0)["quality_flags"] as MutableList<Any?>).add(0, "SIMULATED") },
            "gsr_series[1].protocol_phases do not match" to { r -> (gsr(r, 1)["protocol_phases"] as MutableList<Any?>).clear() },
            "gsr_series[1].gsr_series_id" to { r -> gsr(r, 1)["gsr_series_id"] = gsr(r, 0)["gsr_series_id"] },
            "gsr_series[1] lies outside its run's sample indices" to { r -> gsr(r, 1)["first_sample_index"] = 35L },
            "gsr_runs[0] has 20 samples but its gsr_series hold 10" to { r -> (r["gsr_series"] as MutableList<Any?>).removeAt(1) },
            "break where the run lists no gap" to { r -> gsrRunGap(r)["lost_samples"] = 19L },
            "integrity.gsr_samples is 31 but the gsr_series hold 30" to { r -> integrity(r)["gsr_samples"] = 31L },
            "protocol_phases do not match the phase marks" to { r ->
                ((session(r, 1)["protocol_phases"] as MutableList<Any?>)[0] as MutableMap<String, Any?>)["after_device_time_us"] = 1L
            },
            "protocol_phases do not match the phase marks" to { r -> (session(r, 0)["protocol_phases"] as MutableList<Any?>).clear() },
            "phase must be one of" to { r -> marker(r, 0)["phase"] = "STRESS" },
            "segment_index must be an integer in [0, 2]" to { r -> marker(r, 0)["segment_index"] = 7L },
            "goes back in device time" to { r -> marker(r, 1)["device_time_us"] = 1_000L },
            "allowed only on a phase start" to { r -> marker(r, 4)["task_label"] = "end" },
            "index must be 1" to { r -> marker(r, 1)["index"] = 5L },
            "is missing [timing]" to { r -> session(r, 0).remove("timing") },
            "has unknown keys [extra]" to { r -> session(r, 0)["extra"] = 1L },
            "n_samples must be an integer" to { r -> session(r, 0)["n_samples"] = "40" },
            "n_samples is 41" to { r -> session(r, 0)["n_samples"] = 41L },
            "not strictly increasing" to { r -> times(r, 0)[5] = times(r, 0)[4] },
            "exceeds 2.0x the nominal period" to { r -> shiftTail(times(r, 0), from = 20, byUs = 30_000) },
            "contradicts the timestamps" to { r -> session(r, 0)["measured_sampling_rate_hz"] = 125.0 },
            "nominal_sampling_rate_hz must be a finite number > 0" to { r -> session(r, 0)["nominal_sampling_rate_hz"] = 0L },
            "differs from its segment's DEVICE_INFO" to { r -> session(r, 0)["nominal_sampling_rate_hz"] = 256.0 },
            "ecg_counts[3] must be an integer" to { r -> counts(r, 0)[3] = 8_388_608L },
            "claims eligibility for inference" to { r ->
                (session(r, 2)["inference_eligibility"] as MutableMap<String, Any?>).apply { put("eligible", true); put("reasons", mutableListOf<Any?>()) }
            },
            "eligible must be true exactly when there are no reasons" to { r ->
                (session(r, 0)["inference_eligibility"] as MutableMap<String, Any?>)["eligible"] = true
            },
            "provenance inconsistent" to { r -> (session(r, 2)["quality_flags"] as MutableList<Any?>).remove("SIMULATED") },
            "source or device_id differs from its segment" to { r -> session(r, 2)["source"] = "aimh-device" },
            "app_lossless contradicts the counters" to { r -> integrity(r)["malformed_values"] = 1L },
            "must be marked interrupted" to { r -> recording(r)["storage_state"] = "RECOVERED" },
            "storage_state must be one of" to { r -> recording(r)["storage_state"] = "OPEN" },
            "units must be" to { r -> (session(r, 0)["units"] as MutableMap<String, Any?>)["ecg"] = "mV" },
            "is not unique" to { r -> session(r, 1)["session_id"] = session(r, 0)["session_id"] },
            "lies outside its run" to { r -> session(r, 1)["first_sample_index"] = 70L },
            "participant_id_status must be" to { r -> r["participant_id"] = "P-01" },
            "excluded for an unknown rate, but its segment declares one" to { r ->
                ((r["excluded_sessions"] as MutableList<Any?>)[0] as MutableMap<String, Any?>)["segment_index"] = 0L
            }
        )
        val dir = tmp.newFolder("rules")
        for ((expected, change) in cases) {
            val f = rewrite(dir, change = change)
            try {
                EcgExportReader.read(f)
                fail("accepted a file that should fail with '$expected'")
            } catch (e: EcgExportException) {
                assertTrue("expected '$expected' in ${e.problems}", e.problems.any { it.contains(expected) })
            }
        }
    }

    @Test
    fun `phase marks and each session's phase intervals are exported and read back`() {
        val file = EcgExportReader.read(File(goldenExport(tmp.root).filePath))
        assertEquals(EcgExportContract.SCHEMA, file.schema)
        assertEquals(listOf(ProtocolPhase.BASELINE, ProtocolPhase.STRESS_TASK, ProtocolPhase.RECOVERY, ProtocolPhase.STRESS_TASK, null),
            file.phaseMarkers.map { it.phase })
        fun t(index: Long) = 1_000_000L + (index - 1) * 8_021
        val (s0, s1, sim) = file.sessions
        assertEquals(listOf(PhaseInterval(0, ProtocolPhase.BASELINE, "seated rest", t(20), t(40))), s0.protocolPhases)
        assertEquals(listOf(PhaseInterval(0, ProtocolPhase.STRESS_TASK, "Stroop", t(40), t(80)),
            PhaseInterval(0, ProtocolPhase.RECOVERY, null, t(80), null)), s1.protocolPhases)
        assertEquals(listOf(PhaseInterval(1, ProtocolPhase.STRESS_TASK, "simulated task", t(10), t(20))), sim.protocolPhases)
    }

    @Test
    fun `every stored GSR sample is exported in gap-free series with its device time`() {
        val recording = goldenRecording()
        val result = goldenExport(tmp.root)
        assertEquals(3, result.gsrSeriesExported)
        assertEquals(30L, result.gsrSamplesExported)
        val file = EcgExportReader.read(File(result.filePath))
        val id = recording.recordingId
        assertEquals(listOf("$id/seg0/gsr0/s0", "$id/seg0/gsr0/s1", "$id/seg2/gsr0/s0"), file.gsrSeries.map { it.seriesId })
        val (beforeGap, afterGap, noInfo) = file.gsrSeries
        assertEquals(0L, beforeGap.firstSampleIndex)
        assertEquals(30L, afterGap.firstSampleIndex)   // the 20 lost samples are not there, and nothing fills them
        assertArrayEquals(IntArray(10) { 900 + it }, beforeGap.gsrCounts)
        assertArrayEquals(LongArray(10) { 1_000_000L + it * 9_410L }, beforeGap.deviceTimeUs)
        assertEquals(128L, beforeGap.nominalSamplingRateHz)
        assertEquals(9 * 1e6 / (9 * 9_410), beforeGap.measuredSamplingRateHz!!, 1e-9)
        assertEquals(909 * 4096 / 32768.0, beforeGap.millivolts()!!.last(), 1e-12)   // voltage at the ADC input
        assertTrue(DataQualityFlag.GSR_UNVALIDATED in beforeGap.qualityFlags)
        fun t(index: Long) = 1_000_000L + (index - 1) * 8_021
        assertTrue("before the first mark", beforeGap.protocolPhases.isEmpty())
        assertEquals(listOf(PhaseInterval(0, ProtocolPhase.BASELINE, "seated rest", t(20), t(40)),
            PhaseInterval(0, ProtocolPhase.STRESS_TASK, "Stroop", t(40), t(80))), afterGap.protocolPhases)
        assertNull("no DEVICE_INFO: no rate", noInfo.nominalSamplingRateHz)
        assertNull("no DEVICE_INFO: no voltage", noInfo.millivolts())
        assertEquals(file.integrity.gsrSamples, file.gsrSeries.sumOf { it.gsrCounts.size.toLong() })
    }

    @Test
    fun `a v2 export without GSR series is still read`() {
        val dir = tmp.newFolder("v2")
        val f = File(dir, GOLDEN_V2)
        f.writeBytes(javaClass.getResourceAsStream("/$GOLDEN_V2")!!.readBytes())
        File(f.path + EcgExportContract.CHECKSUM_SUFFIX).writeBytes(javaClass.getResourceAsStream("/$GOLDEN_V2.sha256")!!.readBytes())
        val read = EcgExportReader.read(f)
        assertEquals(EcgExportContract.SCHEMA_V2, read.schema)
        assertEquals(3, read.sessions.size)
        assertEquals(5, read.phaseMarkers.size)
        assertTrue(read.gsrSeries.isEmpty())
    }

    @Test
    fun `a v1 export without phases is still read`() {
        val dir = tmp.newFolder("v1")
        val f = File(dir, GOLDEN_V1)
        f.writeBytes(javaClass.getResourceAsStream("/$GOLDEN_V1")!!.readBytes())
        File(f.path + EcgExportContract.CHECKSUM_SUFFIX).writeBytes(javaClass.getResourceAsStream("/$GOLDEN_V1.sha256")!!.readBytes())
        val read = EcgExportReader.read(f)
        assertEquals(EcgExportContract.SCHEMA_V1, read.schema)
        assertEquals(3, read.sessions.size)
        assertTrue(read.sessions.all { it.protocolPhases.isEmpty() } && read.phaseMarkers.isEmpty())
    }

    @Test
    fun `the data checksum protects the samples even when the file checksum is redone`() {
        val f = rewrite(tmp.root, resignData = false) { r -> counts(r, 0)[0] = 4L }
        assertRefused(f, "data_sha256 does not match the samples")
        val g = rewrite(tmp.newFolder("gsr-data"), resignData = false) { r -> gsrCounts(r, 1)[0] = 1L }
        assertRefused(g, "gsr_series[1].data_sha256 does not match the samples")
    }

    @Test
    fun `duplicate keys and non-finite numbers are refused before any rule is checked`() {
        val dir = tmp.newFolder("syntax")
        val text = String(File(goldenExport(dir).filePath).readBytes())
        for ((edit, expected) in listOf(
            text.replaceFirst("\"exported_at_wall_ms\"", "\"schema\": \"x\",\n  \"exported_at_wall_ms\"") to "duplicate key",
            text.replaceFirst("\"measured_sampling_rate_hz\": 124", "\"measured_sampling_rate_hz\": NaN, \"x\": 124") to "not valid JSON"
        )) {
            val f = File(dir, "edited.json")
            f.writeText(edit)
            File(f.path + EcgExportContract.CHECKSUM_SUFFIX).writeText(sha256(f.readBytes()) + "  edited.json\n")
            assertRefused(f, expected)
        }
    }

    // ---- helpers -------------------------------------------------------------

    private fun assertRefused(f: File, expected: String) {
        try {
            EcgExportReader.read(f)
            fail("accepted ${f.name}; expected '$expected'")
        } catch (e: EcgExportException) {
            assertTrue("expected '$expected' in ${e.problems}", e.problems.any { it.contains(expected) })
        }
    }

    /** The golden file, parsed, changed, re-signed (data checksums unless told not to, and the file checksum). */
    private fun rewrite(dir: File, resignData: Boolean = true, change: (MutableMap<String, Any?>) -> Unit): File {
        val source = File(goldenExport(tmp.newFolder()).filePath).readBytes()
        @Suppress("UNCHECKED_CAST")
        val root = mutableCopy(StrictJson.parse(source)) as MutableMap<String, Any?>
        change(root)
        if (resignData) {
            for ((block, countsKey) in listOf("sessions" to "ecg_counts", "gsr_series" to "gsr_counts")) {
                (root[block] as? List<*>)?.forEach { s ->
                    @Suppress("UNCHECKED_CAST")
                    val m = s as MutableMap<String, Any?>
                    val t = (m["device_time_us"] as? List<*>)?.map { it as? Long ?: return@forEach }
                    val c = (m[countsKey] as? List<*>)?.map { (it as? Long)?.toInt() ?: return@forEach }
                    if (t != null && c != null) m["data_sha256"] = EcgExportContract.dataSha256(t.toLongArray(), c.toIntArray())
                }
            }
        }
        val sb = StringBuilder()
        writeAny(JsonWriter(sb), root)
        val f = File(dir, "case${dir.list()!!.size}.json")
        f.writeText(sb.toString())
        File(f.path + EcgExportContract.CHECKSUM_SUFFIX).writeText(sha256(f.readBytes()) + "  ${f.name}\n")
        return f
    }

    private fun writeAny(w: JsonWriter, v: Any?) {
        when (v) {
            null -> w.nullValue()
            is String -> w.value(v)
            is Long -> w.value(v)
            is Double -> w.value(v)
            is Boolean -> w.value(v)
            is Map<*, *> -> {
                w.beginObject()
                v.forEach { (k, x) -> w.name(k as String); writeAny(w, x) }
                w.endObject()
            }
            is List<*> -> {
                w.beginArray(inline = v.all { it !is Map<*, *> })
                v.forEach { writeAny(w, it) }
                w.endArray()
            }
            else -> error("unexpected $v")
        }
    }

    private fun mutableCopy(v: Any?): Any? = when (v) {
        is Map<*, *> -> v.entries.associateTo(LinkedHashMap<String, Any?>()) { (k, x) -> k as String to mutableCopy(x) }
        is List<*> -> v.mapTo(ArrayList()) { mutableCopy(it) }
        else -> v
    }

    @Suppress("UNCHECKED_CAST")
    private fun session(r: MutableMap<String, Any?>, k: Int) = (r["sessions"] as MutableList<Any?>)[k] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun recording(r: MutableMap<String, Any?>) = r["recording"] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun marker(r: MutableMap<String, Any?>, k: Int) =
        (recording(r)["phase_markers"] as MutableList<Any?>)[k] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun integrity(r: MutableMap<String, Any?>) = recording(r)["integrity"] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun gsr(r: MutableMap<String, Any?>, k: Int) = (r["gsr_series"] as MutableList<Any?>)[k] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun gsrTimes(r: MutableMap<String, Any?>, k: Int) = gsr(r, k)["device_time_us"] as MutableList<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun gsrCounts(r: MutableMap<String, Any?>, k: Int) = gsr(r, k)["gsr_counts"] as MutableList<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun gsrConversion(r: MutableMap<String, Any?>, k: Int) = gsr(r, k)["gsr_conversion"] as MutableMap<String, Any?>

    /** The listed gap of segment 0's GSR run (20 samples lost after sample 9). */
    @Suppress("UNCHECKED_CAST")
    private fun gsrRunGap(r: MutableMap<String, Any?>): MutableMap<String, Any?> {
        val seg = (recording(r)["segments"] as MutableList<Any?>)[0] as MutableMap<String, Any?>
        val run = (seg["gsr_runs"] as MutableList<Any?>)[0] as MutableMap<String, Any?>
        return (run["gaps"] as MutableList<Any?>)[0] as MutableMap<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun times(r: MutableMap<String, Any?>, k: Int) = session(r, k)["device_time_us"] as MutableList<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun counts(r: MutableMap<String, Any?>, k: Int) = session(r, k)["ecg_counts"] as MutableList<Any?>

    private fun shiftTail(times: MutableList<Any?>, from: Int, byUs: Long) {
        for (k in from until times.size) times[k] = (times[k] as Long) + byUs
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHex()

    companion object {
        const val GOLDEN = "aimh_ecg_export_v3_golden.json"
        const val GOLDEN_V2 = "aimh_ecg_export_v2_golden.json"
        const val GOLDEN_V1 = "aimh_ecg_export_v1_golden.json"
        val PROVENANCE = ExportProvenance("com.mindful.app", "1.0")
        const val EXPORTED_AT = 1_700_000_100_000L

        /**
         * The recording behind the golden file. Values are arbitrary test data, not
         * physiology: counts are 3 x sample index, times 1 s + (index - 1) x 8,021 us.
         * Segment 0 (device): samples 1-40, a 20-sample gap, samples 61-90, GSR samples 0-9,
         * a 20-sample GSR gap, GSR samples 30-39, and one STATUS report, then link loss.
         * Segment 1: 20 simulated samples. Segment 2 (device): 10 ECG and 10 GSR samples
         * but no DEVICE_INFO, so neither rate (nor a GSR voltage) is known.
         * Phase marks (v2): baseline after sample 20, stress task after 40, recovery after
         * 80, then the link loss ends it; in segment 1 a stress task after 10, ended after 20.
         */
        fun goldenRecording(): Recording {
            var now = 1_700_000_000_000L
            val rec = SensorRecorder(RecorderCapacity(), WallClock { now++ })
            rec.start()
            rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
            rec.onDeviceInfo(info())
            repeat(2) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
            check(rec.markPhase(ProtocolPhase.BASELINE, "seated rest"))
            repeat(2) { k -> rec.onEcg(ecg(21L + 10 * k), 0, 0) }
            check(rec.markPhase(ProtocolPhase.STRESS_TASK, "Stroop"))
            rec.onGsr(gsr(0), 0, 0)
            rec.onGsr(gsr(30), lostPackets = 2, lostSamples = 20)
            rec.onDeviceStatus(SensorDeviceStatus(true, true, false, true, true, false, true, true, true, false,
                40, 0, 0, 10, 0, 0, 185, 0, 1_320_000))
            rec.onEcg(ecg(61), lostPackets = 2, lostSamples = 20)
            rec.onEcg(ecg(71), 0, 0)
            check(rec.markPhase(ProtocolPhase.RECOVERY, null))
            rec.onEcg(ecg(81), 0, 0)
            rec.onLinkEnded(SegmentEndReason.LINK_LOST, "GATT status 8")
            rec.onLinkStarting(SIM, SensorSourceKind.SIMULATED)
            rec.onDeviceInfo(info().copy(firmwareVersion = "simulated (in-app)"))
            rec.onEcg(ecg(1, source = SensorSourceKind.SIMULATED, segment = 2), 0, 0)
            check(rec.markPhase(ProtocolPhase.STRESS_TASK, "simulated task"))
            rec.onEcg(ecg(11, source = SensorSourceKind.SIMULATED, segment = 2), 0, 0)
            check(rec.markPhase(null, null))
            rec.onLinkEnded(SegmentEndReason.SOURCE_CHANGED, null)
            rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)   // DEVICE_INFO never arrives
            rec.onEcg(ecg(1, segment = 3), 0, 0)
            rec.onGsr(gsr(0, segment = 3), 0, 0)
            rec.stop()
            return rec.snapshot()!!
        }

        fun goldenExport(dir: File) =
            EcgSessionExporter.export(goldenRecording(), StoredRecordingState.FINALIZED, PROVENANCE, EXPORTED_AT, dir)
    }
}
