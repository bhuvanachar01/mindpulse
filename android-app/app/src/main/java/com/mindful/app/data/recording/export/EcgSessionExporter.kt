package com.mindful.app.data.recording.export

import com.mindful.app.data.recording.AssembledGsrSeries
import com.mindful.app.data.recording.EcgSessionAssembler
import com.mindful.app.data.recording.GsrSeriesAssembler
import com.mindful.app.data.recording.PhaseInterval
import com.mindful.app.data.recording.ProtocolPhases
import com.mindful.app.data.recording.store.toHex
import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.EcgExportResult
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.RecordingSegment
import com.mindful.app.domain.model.StoredRecordingState
import com.mindful.app.domain.model.StreamGap
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * Writes a recording's ECG sessions and raw GSR series as one
 * "aimh.ecg-session-export.v3" file (`<recording id>.aimh-ecg.json`) plus a
 * checksum file (`.sha256`), then reads the file back with [EcgExportReader]
 * and compares it with the sessions and series it came from. Both files are written to a temporary name, synced and renamed, so
 * a reader never sees a partial export. Samples are streamed to the file, never
 * built as one string.
 */
object EcgSessionExporter {

    fun export(
        recording: Recording,
        storageState: StoredRecordingState,
        provenance: ExportProvenance,
        exportedAtWallMillis: Long,
        directory: File,
        participantId: String? = null
    ): EcgExportResult {
        require(storageState != StoredRecordingState.OPEN) { "a recording still being written cannot be exported" }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create ${directory.path}")
        val sessions = EcgSessionAssembler.assemble(recording)
        val (exported, excluded) = sessions.partition { it.nominalSamplingRateHz != null }
        val gsr = GsrSeriesAssembler.assemble(recording)

        val target = File(directory, recording.recordingId + EcgExportContract.FILE_SUFFIX)
        val sha = writeAtomically(target) { w ->
            writeDocument(JsonWriter(w), recording, storageState, provenance, exportedAtWallMillis, exported, excluded, gsr, participantId)
        }
        val sidecar = File(directory, target.name + EcgExportContract.CHECKSUM_SUFFIX)
        writeAtomically(sidecar) { w -> w.write("$sha  ${target.name}\n") }

        val readBack = try {
            EcgExportReader.read(target)
        } catch (e: EcgExportException) {
            throw RecordingArchiveException("export of ${recording.recordingId} failed its own validation: ${e.message}", e)
        }
        val matches = readBack.sha256 == sha && readBack.participantId == participantId &&
            readBack.sessions.size == exported.size &&
            readBack.sessions.zip(exported).all { (r, s) ->
                r.sessionId == s.sessionId && r.dataSha256 == EcgExportContract.dataSha256(s.deviceTimeUs, s.ecgCounts) &&
                    r.ecgCounts.contentEquals(s.ecgCounts) && r.deviceTimeUs.contentEquals(s.deviceTimeUs)
            } && readBack.gsrSeries.size == gsr.size &&
            readBack.gsrSeries.zip(gsr).all { (r, s) ->
                r.seriesId == s.seriesId && r.gsrCounts.contentEquals(s.rawCounts) && r.deviceTimeUs.contentEquals(s.deviceTimeUs)
            }
        if (!matches) throw RecordingArchiveException("export of ${recording.recordingId} does not match the recording it came from")
        return EcgExportResult(
            recordingId = recording.recordingId,
            filePath = target.absolutePath,
            checksumFilePath = sidecar.absolutePath,
            bytes = target.length(),
            sessionsExported = exported.size,
            sessionsExcluded = excluded.size,
            sessionsEligibleForInference = exported.count { it.eligibility.eligibleForInference },
            verified = true,
            gsrSeriesExported = gsr.size,
            gsrSamplesExported = gsr.sumOf { it.size.toLong() }
        )
    }

    /** Writes through a temporary file, syncs, renames over [target]; returns the SHA-256 of what was written. */
    private fun writeAtomically(target: File, body: (BufferedWriter) -> Unit): String {
        val tmp = File(target.path + ".tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            FileOutputStream(tmp).use { fos ->
                val w = BufferedWriter(OutputStreamWriter(DigestOutputStream(fos, digest), Charsets.UTF_8), 64 * 1024)
                body(w)
                w.flush()
                fos.fd.sync()
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete()
        }
        return digest.digest().toHex()
    }

    private fun writeDocument(
        w: JsonWriter,
        recording: Recording,
        storageState: StoredRecordingState,
        provenance: ExportProvenance,
        exportedAt: Long,
        exported: List<AssembledEcgSession>,
        excluded: List<AssembledEcgSession>,
        gsr: List<AssembledGsrSeries>,
        participantId: String?
    ) {
        w.beginObject()
        w.name("schema").value(EcgExportContract.SCHEMA)
        w.name("exported_at_wall_ms").value(exportedAt)
        w.name("exporter").beginObject()
            .name("app_id").value(provenance.appId)
            .name("app_version").value(provenance.appVersion)
            .endObject()
        w.name("recording")
        writeRecording(w, recording, storageState)
        if (participantId == null) {
            w.name("participant_id").nullValue()
            w.name("participant_id_status").value(EcgExportContract.PARTICIPANT_NOT_COLLECTED)
        } else {
            w.name("participant_id").value(participantId)
            w.name("participant_id_status").value(EcgExportContract.PARTICIPANT_COLLECTED)
        }
        w.name("sessions").beginArray()
        val intervals = ProtocolPhases.intervals(recording.phaseMarkers)
        exported.forEach { writeSession(w, it, recording.segments[it.segmentIndex], intervals) }
        w.endArray()
        w.name("excluded_sessions").beginArray()
        excluded.forEach { s ->
            w.beginObject()
                .name("session_id").value(s.sessionId)
                .name("segment_index").value(s.segmentIndex)
                .name("run_index").value(s.runIndex)
                .name("n_samples").value(s.size)
                .name("reason").value("no nominal sampling rate: DEVICE_INFO was not received for this segment")
                .endObject()
        }
        w.endArray()
        w.name("gsr_series").beginArray()
        gsr.forEach { writeGsrSeries(w, it, intervals) }
        w.endArray()
        w.endObject()
    }

    /** v3: one gap-free GSR series, raw counts with exact device times; rate and conversion only from DEVICE_INFO. */
    private fun writeGsrSeries(w: JsonWriter, s: AssembledGsrSeries, intervals: List<PhaseInterval>) {
        val info = s.deviceInfo
        w.beginObject()
        w.name("gsr_series_id").value(s.seriesId)
        w.name("segment_index").value(s.segmentIndex)
        w.name("run_index").value(s.runIndex)
        w.name("source").value(EcgExportContract.sourceName(s.source))
        w.name("device_id").value(s.deviceId)
        w.name("nominal_sampling_rate_hz").value(info?.gsrNominalRateHz?.toLong())
        w.name("measured_sampling_rate_hz").value(s.measuredSamplingRateHz)
        w.name("n_samples").value(s.size)
        w.name("first_sample_index").value(s.firstSampleIndex)
        w.name("units").beginObject()
            .name("gsr").value(EcgExportContract.GSR_UNIT)
            .name("device_time").value(EcgExportContract.DEVICE_TIME_UNIT)
            .endObject()
        w.name("timing").value(EcgExportContract.GSR_TIMING)
        w.name("gsr_conversion")
        if (info == null) {
            w.nullValue()
        } else {
            w.beginObject()
                .name("full_scale_mv").value(info.gsrFullScaleMillivolts)
                .name("full_scale_counts").value(EcgExportContract.GSR_FULL_SCALE_COUNTS)
                .name("quantity").value(EcgExportContract.GSR_QUANTITY)
                .endObject()
        }
        flags(w, s.qualityFlags)
        w.name("protocol_phases").beginArray()
        ProtocolPhases.overlapping(intervals, s.segmentIndex, s.deviceTimeUs.first(), s.deviceTimeUs.last()).forEach { ph ->
            w.beginObject()
                .name("phase").value(ph.phase.name)
                .name("task_label").value(ph.taskLabel)
                .name("after_device_time_us").value(ph.afterDeviceTimeUs)
                .name("until_device_time_us").value(ph.untilDeviceTimeUs)
                .endObject()
        }
        w.endArray()
        w.name("data_sha256").value(EcgExportContract.dataSha256(s.deviceTimeUs, s.rawCounts))
        w.name("device_time_us").beginArray(inline = true)
        s.deviceTimeUs.forEach { w.value(it) }
        w.endArray()
        w.name("gsr_counts").beginArray(inline = true)
        s.rawCounts.forEach { w.value(it) }
        w.endArray()
        w.endObject()
    }

    private fun writeRecording(w: JsonWriter, r: Recording, storageState: StoredRecordingState) {
        val i = r.integrity
        w.beginObject()
        w.name("recording_id").value(r.recordingId)
        w.name("storage_state").value(storageState.name)
        w.name("recording_status").value(r.status.name)
        w.name("started_at_wall_ms").value(r.startedAtWallMillis)
        w.name("ended_at_wall_ms").value(r.endedAtWallMillis)
        w.name("integrity").beginObject()
            .name("ecg_samples").value(i.ecgSamples)
            .name("gsr_samples").value(i.gsrSamples)
            .name("ecg_invalid_samples").value(i.ecgInvalidSamples)
            .name("lost_packets").value(i.lostPackets)
            .name("lost_samples").value(i.lostSamples)
            .name("duplicate_packets").value(i.duplicatePackets)
            .name("malformed_values").value(i.malformedValues)
            .name("transport_overflow_events").value(i.transportOverflowEvents)
            .name("samples_discarded_at_capacity").value(i.samplesDiscardedAtCapacity)
            .name("link_losses").value(i.linkLosses)
            .name("segments").value(i.segments)
            .name("interrupted").value(i.interrupted)
            .name("journal_damaged").value(i.journalDamaged)
            .name("storage_write_failed").value(i.storageWriteFailed)
            .name("app_lossless").value(i.appLossless)
            .name("stream_complete").value(i.streamComplete)
            .name("issues").beginArray(inline = true)
        i.issues.forEach { w.value(it.name) }
        w.endArray().endObject()
        w.name("segments").beginArray()
        r.segments.forEach { writeSegment(w, it) }
        w.endArray()
        w.name("phase_markers").beginArray()
        r.phaseMarkers.forEach { mk ->
            w.beginObject()
                .name("index").value(mk.index)
                .name("phase").value(mk.phase?.name)
                .name("task_label").value(mk.taskLabel)
                .name("wall_ms").value(mk.wallMillis)
                .name("segment_index").value(mk.segmentIndex)
                .name("device_time_us").value(mk.deviceTimeUs)
                .name("sample_index").value(mk.sampleIndex)
                .endObject()
        }
        w.endArray()
        w.endObject()
    }

    private fun writeSegment(w: JsonWriter, s: RecordingSegment) {
        w.beginObject()
        w.name("segment_index").value(s.index)
        w.name("source").value(EcgExportContract.sourceName(s.source))
        w.name("device_id").value(s.deviceId)
        w.name("device_name").value(s.deviceName)
        w.name("started_at_wall_ms").value(s.startedAtWallMillis)
        w.name("ended_at_wall_ms").value(s.endedAtWallMillis)
        w.name("end_reason").value(s.endReason?.name)
        w.name("end_detail").value(s.endDetail)
        w.name("device_info")
        val info = s.deviceInfo
        if (info == null) {
            w.nullValue()
        } else {
            w.beginObject()
                .name("firmware_version").value(info.firmwareVersion)
                .name("ecg_nominal_rate_hz").value(info.ecgNominalRateHz)
                .name("ecg_ch2_gain").value(info.ecgCh2Gain)
                .name("ecg_ch1_gain").value(info.ecgCh1Gain)
                .name("ecg_vref_mv").value(info.ecgVrefMillivolts)
                .name("gsr_full_scale_mv").value(info.gsrFullScaleMillivolts)
                .name("gsr_nominal_rate_hz").value(info.gsrNominalRateHz)
                .name("ads1292r_registers").beginArray(inline = true)
            info.ads1292rRegisters.forEach { w.value(it) }
            w.endArray().endObject()
        }
        w.name("status_reports").beginArray()
        s.statusReports.forEach { d ->
            w.beginObject()
                .name("ads1292r_ready").value(d.ads1292rReady)
                .name("ecg_streaming").value(d.ecgStreaming)
                .name("test_signal_on").value(d.testSignalOn)
                .name("ads1115_ready").value(d.ads1115Ready)
                .name("gsr_streaming").value(d.gsrStreaming)
                .name("drdy_timeout").value(d.drdyTimeout)
                .name("lead_off_not_monitored").value(d.leadOffNotMonitored)
                .name("respiration_unverified").value(d.respirationUnverified)
                .name("gsr_unvalidated").value(d.gsrUnvalidated)
                .name("mtu_too_small").value(d.mtuTooSmall)
                .name("ecg_frames").value(d.ecgFrames)
                .name("ecg_missed").value(d.ecgMissed)
                .name("ecg_bad_status").value(d.ecgBadStatus)
                .name("gsr_samples").value(d.gsrSamples)
                .name("gsr_timeouts").value(d.gsrTimeouts)
                .name("ble_packets_dropped").value(d.blePacketsDropped)
                .name("att_mtu").value(d.attMtu)
                .name("control_rejected").value(d.controlRejected)
                .name("device_time_us").value(d.deviceTimeUs)
                .endObject()
        }
        w.endArray()
        w.name("ecg_runs").beginArray()
        s.ecgRuns.forEachIndexed { k, run ->
            w.beginObject()
                .name("run_index").value(k)
                .name("stream_segment").value(run.streamSegment)
                .name("samples").value(run.size)
                .name("invalid_samples").value(run.valid.count { !it })
                .name("first_sample_index").value(run.sampleIndex.firstOrNull())
                .name("last_sample_index").value(run.sampleIndex.lastOrNull())
            flags(w, run.flags.flatMapTo(HashSet()) { it })
            gaps(w, run.gaps)
            w.endObject()
        }
        w.endArray()
        w.name("gsr_runs").beginArray()
        s.gsrRuns.forEachIndexed { k, run ->
            w.beginObject()
                .name("run_index").value(k)
                .name("stream_segment").value(run.streamSegment)
                .name("samples").value(run.size)
                .name("first_sample_index").value(run.sampleIndex.firstOrNull())
                .name("last_sample_index").value(run.sampleIndex.lastOrNull())
            flags(w, run.qualityFlags)
            gaps(w, run.gaps)
            w.endObject()
        }
        w.endArray()
        w.endObject()
    }

    private fun writeSession(w: JsonWriter, s: AssembledEcgSession, segment: RecordingSegment, intervals: List<PhaseInterval>) {
        val info = checkNotNull(segment.deviceInfo) { "an exported session needs DEVICE_INFO" }
        w.beginObject()
        w.name("session_id").value(s.sessionId)
        w.name("segment_index").value(s.segmentIndex)
        w.name("run_index").value(s.runIndex)
        w.name("source").value(EcgExportContract.sourceName(s.source))
        w.name("device_id").value(s.deviceId)
        w.name("nominal_sampling_rate_hz").value(s.nominalSamplingRateHz)
        w.name("measured_sampling_rate_hz").value(s.measuredSamplingRateHz)
        w.name("n_samples").value(s.size)
        w.name("first_sample_index").value(s.firstSampleIndex)
        w.name("units").beginObject()
            .name("ecg").value(EcgExportContract.ECG_UNIT)
            .name("device_time").value(EcgExportContract.DEVICE_TIME_UNIT)
            .endObject()
        w.name("timing").value(EcgExportContract.TIMING)
        w.name("ecg_conversion").beginObject()
            .name("vref_mv").value(info.ecgVrefMillivolts)
            .name("gain").value(info.ecgCh2Gain)
            .name("full_scale_counts").value(EcgExportContract.COUNTS_FULL_SCALE)
            .endObject()
        flags(w, s.qualityFlags)
        w.name("start_reason").value(s.startReason)
        w.name("end_reason").value(s.endReason)
        w.name("inference_eligibility").beginObject()
            .name("eligible").value(s.eligibility.eligibleForInference)
            .name("reasons").beginArray()
        s.eligibility.reasons.forEach { w.value(it) }
        w.endArray()
            .name("shorter_than_one_window").value(s.eligibility.shorterThanOneWindow)
            .endObject()
        w.name("protocol_phases").beginArray()
        ProtocolPhases.overlapping(intervals, s.segmentIndex, s.deviceTimeUs.first(), s.deviceTimeUs.last()).forEach { ph ->
            w.beginObject()
                .name("phase").value(ph.phase.name)
                .name("task_label").value(ph.taskLabel)
                .name("after_device_time_us").value(ph.afterDeviceTimeUs)
                .name("until_device_time_us").value(ph.untilDeviceTimeUs)
                .endObject()
        }
        w.endArray()
        w.name("data_sha256").value(EcgExportContract.dataSha256(s.deviceTimeUs, s.ecgCounts))
        w.name("device_time_us").beginArray(inline = true)
        s.deviceTimeUs.forEach { w.value(it) }
        w.endArray()
        w.name("ecg_counts").beginArray(inline = true)
        s.ecgCounts.forEach { w.value(it) }
        w.endArray()
        w.endObject()
    }

    /** Flags in the enum's declaration order, so the output does not depend on set iteration order. */
    private fun flags(w: JsonWriter, flags: Set<DataQualityFlag>) {
        w.name("quality_flags").beginArray(inline = true)
        DataQualityFlag.entries.filter { it in flags }.forEach { w.value(it.name) }
        w.endArray()
    }

    private fun gaps(w: JsonWriter, gaps: List<StreamGap>) {
        w.name("gaps").beginArray()
        gaps.forEach { g ->
            w.beginObject()
                .name("after_sample_index").value(g.afterSampleIndex)
                .name("lost_samples").value(g.lostSamples)
                .name("lost_packets").value(g.lostPackets)
                .endObject()
        }
        w.endArray()
    }
}
