package com.mindful.app.data.recording.export

import com.mindful.app.data.recording.PhaseInterval
import java.io.OutputStream
import java.util.Locale

/**
 * Writes a validated export as CSV files that open in Excel: one for ECG and, from format v3,
 * one for GSR. Every exported sample becomes one row; nothing is resampled or filled in.
 * time_s counts from the recording's first exported sample, on the board's clock.
 */
object RecordingCsvWriter {

    const val ECG_HEADER = "session_id,sample_index,device_time_us,time_s,ecg_counts,ecg_mV,phase,flags"
    const val GSR_HEADER = "series_id,sample_index,device_time_us,time_s,gsr_counts,gsr_mV_at_adc_input,phase,flags"

    fun ecgFileName(file: ExportedEcgFile) = "${file.recordingId}_ecg.csv"
    fun gsrFileName(file: ExportedEcgFile) = "${file.recordingId}_gsr.csv"

    /** The first device time across ECG and GSR, so both files share one time axis. */
    fun startTimeUs(file: ExportedEcgFile): Long =
        (file.sessions.mapNotNull { it.deviceTimeUs.firstOrNull() } + file.gsrSeries.mapNotNull { it.deviceTimeUs.firstOrNull() })
            .minOrNull() ?: 0L

    /** Returns the number of data rows written. */
    fun writeEcg(file: ExportedEcgFile, out: OutputStream): Int {
        val t0 = startTimeUs(file)
        var rows = 0
        out.bufferedWriter(Charsets.UTF_8).let { w ->
            w.write(ECG_HEADER); w.write("\n")
            for (s in file.sessions) {
                val mv = s.millivolts()
                val flags = s.qualityFlags.joinToString(";") { it.name }
                for (i in s.ecgCounts.indices) {
                    val t = s.deviceTimeUs[i]
                    w.write(s.sessionId); w.write(",")
                    w.write((s.firstSampleIndex + i).toString()); w.write(",")
                    w.write(t.toString()); w.write(",")
                    w.write(seconds(t - t0)); w.write(",")
                    w.write(s.ecgCounts[i].toString()); w.write(",")
                    w.write(mv?.let { String.format(Locale.ROOT, "%.6f", it[i]) } ?: ""); w.write(",")
                    w.write(csv(phaseAt(t, s.protocolPhases))); w.write(",")
                    w.write(flags); w.write("\n")
                    rows++
                }
            }
            w.flush()
        }
        return rows
    }

    /** Returns the number of data rows written; 0 (header only) for files before format v3. */
    fun writeGsr(file: ExportedEcgFile, out: OutputStream): Int {
        val t0 = startTimeUs(file)
        var rows = 0
        out.bufferedWriter(Charsets.UTF_8).let { w ->
            w.write(GSR_HEADER); w.write("\n")
            for (g in file.gsrSeries) {
                val mv = g.millivolts()
                val flags = g.qualityFlags.joinToString(";") { it.name }
                for (i in g.gsrCounts.indices) {
                    val t = g.deviceTimeUs[i]
                    w.write(g.seriesId); w.write(",")
                    w.write((g.firstSampleIndex + i).toString()); w.write(",")
                    w.write(t.toString()); w.write(",")
                    w.write(seconds(t - t0)); w.write(",")
                    w.write(g.gsrCounts[i].toString()); w.write(",")
                    w.write(mv?.let { String.format(Locale.ROOT, "%.3f", it[i]) } ?: ""); w.write(",")
                    w.write(csv(phaseAt(t, g.protocolPhases))); w.write(",")
                    w.write(flags); w.write("\n")
                    rows++
                }
            }
            w.flush()
        }
        return rows
    }

    private fun seconds(us: Long) = String.format(Locale.ROOT, "%.6f", us / 1e6)

    private fun phaseAt(t: Long, phases: List<PhaseInterval>): String =
        phases.firstOrNull { t >= it.afterDeviceTimeUs && (it.untilDeviceTimeUs == null || t < it.untilDeviceTimeUs) }
            ?.let { p -> p.phase.name + (p.taskLabel?.let { " ($it)" } ?: "") } ?: ""

    /** Task labels are typed by the operator, so quote anything that would break a CSV cell. */
    private fun csv(v: String) = if (v.any { it == ',' || it == '"' || it == '\n' }) "\"" + v.replace("\"", "\"\"") + "\"" else v
}
