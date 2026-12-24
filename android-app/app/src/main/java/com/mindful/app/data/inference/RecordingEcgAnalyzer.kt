package com.mindful.app.data.inference

import android.content.Context
import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.data.recording.export.JsonWriter
import com.mindful.app.data.recording.export.StrictJson
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingAnalysis
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.model.StoredRecordingState
import com.mindful.app.domain.repository.RecordingAnalysisRepository
import com.mindful.app.domain.repository.RecordingArchiveRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Scores a saved recording with the same 60 s windows every 30 s as the live analyser.
 * Windows stay inside one uninterrupted run of valid samples, so gaps and invalid samples
 * are never bridged. Test-signal samples are never scored; simulator data is scored but
 * the result is marked as not human ECG.
 */
internal object RecordingScorer {
    fun score(recording: Recording, analyzers: EcgAnalyzers, weightsSha256: String): RecordingAnalysis {
        val n = analyzers.windowSamples
        val stride = analyzers.strideSamples
        var scored = 0
        var skipped = 0
        var above = 0
        var sumP = 0.0
        var sumHr = 0.0
        var hrWindows = 0
        var nonHuman = false
        val sources = HashSet<SensorSourceKind>()
        for (segment in recording.segments) {
            sources += segment.source
            if (segment.source == SensorSourceKind.SIMULATED) nonHuman = true
            val rate = segment.deviceInfo?.ecgNominalRateHz
            if (rate != null && abs(rate - analyzers.rateHz) > LiveEcgAnalyzer.RATE_TOLERANCE_HZ) {
                skipped += segment.ecgRuns.sumOf { maxOf(0, (it.size - n) / stride + 1) }
                continue
            }
            for (run in segment.ecgRuns) {
                var start = 0
                while (start < run.size) {
                    // extend while samples are valid, consecutive, and not the test signal
                    var end = start
                    while (end < run.size && run.valid[end] && DataQualityFlag.TEST_SIGNAL !in run.flags[end] &&
                        (end == start || run.sampleIndex[end] == run.sampleIndex[end - 1] + 1)
                    ) end++
                    if (end == start) {
                        if (DataQualityFlag.TEST_SIGNAL in run.flags[start]) nonHuman = true
                        start++
                        continue
                    }
                    var a = start
                    while (a + n <= end) {
                        val raw = DoubleArray(n) { run.ecgCounts[a + it].toDouble() }
                        val p = analyzers.stressProbability(raw)
                        if (p == null) {
                            skipped++
                        } else {
                            scored++
                            sumP += p
                            if (p >= analyzers.info.threshold) above++
                            val (bpm, _) = analyzers.heartRate(raw)
                            if (bpm != null) {
                                sumHr += bpm
                                hrWindows++
                            }
                        }
                        a += stride
                    }
                    start = end
                }
            }
        }
        return RecordingAnalysis(
            recordingId = recording.recordingId,
            startedAtWallMillis = recording.startedAtWallMillis,
            endedAtWallMillis = recording.endedAtWallMillis,
            sources = sources,
            windowsScored = scored,
            windowsSkipped = skipped,
            meanProbability = if (scored > 0) sumP / scored else null,
            fractionAboveThreshold = if (scored > 0) above.toDouble() / scored else null,
            meanHeartRateBpm = if (hrWindows > 0) sumHr / hrWindows else null,
            heartRateWindows = hrWindows,
            modelWeightsSha256 = weightsSha256,
            includesNonHumanData = nonHuman
        )
    }

    fun toJson(a: RecordingAnalysis, journalSha256: String?): String {
        val sb = StringBuilder()
        JsonWriter(sb).beginObject()
            .name("recording_id").value(a.recordingId)
            .name("journal_sha256").value(journalSha256)
            .name("started_at_wall_ms").value(a.startedAtWallMillis)
            .name("ended_at_wall_ms").value(a.endedAtWallMillis)
            .name("sources").beginArray(inline = true).apply { a.sources.sortedBy { it.name }.forEach { value(it.name) } }.endArray()
            .name("windows_scored").value(a.windowsScored)
            .name("windows_skipped").value(a.windowsSkipped)
            .name("mean_probability").value(a.meanProbability)
            .name("fraction_above_threshold").value(a.fractionAboveThreshold)
            .name("mean_heart_rate_bpm").value(a.meanHeartRateBpm)
            .name("heart_rate_windows").value(a.heartRateWindows)
            .name("model_weights_sha256").value(a.modelWeightsSha256)
            .name("includes_non_human_data").value(a.includesNonHumanData)
            .endObject()
        return sb.toString()
    }

    /** Null when the file is unreadable or belongs to another journal or model version. */
    fun fromJson(text: String, journalSha256: String?, weightsSha256: String): RecordingAnalysis? = try {
        val m = StrictJson.parse(text) as Map<*, *>
        if (m["journal_sha256"] != journalSha256 || m["model_weights_sha256"] != weightsSha256) null
        else RecordingAnalysis(
            recordingId = m["recording_id"] as String,
            startedAtWallMillis = (m["started_at_wall_ms"] as Number).toLong(),
            endedAtWallMillis = (m["ended_at_wall_ms"] as Number?)?.toLong(),
            sources = (m["sources"] as List<*>).map { SensorSourceKind.valueOf(it as String) }.toSet(),
            windowsScored = (m["windows_scored"] as Number).toInt(),
            windowsSkipped = (m["windows_skipped"] as Number).toInt(),
            meanProbability = (m["mean_probability"] as Number?)?.toDouble(),
            fractionAboveThreshold = (m["fraction_above_threshold"] as Number?)?.toDouble(),
            meanHeartRateBpm = (m["mean_heart_rate_bpm"] as Number?)?.toDouble(),
            heartRateWindows = (m["heart_rate_windows"] as Number).toInt(),
            modelWeightsSha256 = m["model_weights_sha256"] as String,
            includesNonHumanData = m["includes_non_human_data"] as Boolean
        )
    } catch (e: Exception) {
        null
    }
}

/** Keeps [analyses] in step with the saved recordings; each recording is scored once per model version. */
@Singleton
class RecordingEcgAnalyzer @Inject constructor(
    @ApplicationContext context: Context,
    private val archive: RecordingArchiveRepository,
    private val provider: EcgAnalyzerProvider,
    @ApplicationScope private val scope: CoroutineScope
) : RecordingAnalysisRepository {

    private val dir = File(context.filesDir, "analysis")
    private val _analyses = MutableStateFlow<List<RecordingAnalysis>>(emptyList())
    override val analyses: StateFlow<List<RecordingAnalysis>> = _analyses.asStateFlow()
    private val _analysing = MutableStateFlow(false)
    override val analysing: StateFlow<Boolean> = _analysing.asStateFlow()

    init {
        scope.launch {
            val analyzers = try {
                provider.get()
            } catch (e: Exception) {
                return@launch
            }
            // The archive lists saved recordings only after a refresh; without this, History would stay
            // empty after a restart until Device Connection was opened.
            try {
                archive.refresh()
            } catch (e: Exception) {
                // an unreadable catalogue leaves the list empty; Device Connection reports the error
            }
            archive.recordings.collect { list -> update(list, analyzers) }
        }
    }

    private suspend fun update(list: List<StoredRecording>, analyzers: EcgAnalyzers) = withContext(Dispatchers.Default) {
        val usable = list.filter { it.state == StoredRecordingState.FINALIZED || it.state == StoredRecordingState.RECOVERED }
        val sha = analyzers.info.weightsSha256
        val results = ArrayList<RecordingAnalysis>()
        dir.mkdirs()
        for (rec in usable) {
            val cache = File(dir, "${rec.recordingId}.json")
            val cached = if (cache.isFile) RecordingScorer.fromJson(cache.readText(), rec.journalSha256, sha) else null
            if (cached != null) {
                results += cached
                continue
            }
            _analysing.value = true
            val analysed = try {
                RecordingScorer.score(archive.load(rec.recordingId), analyzers, sha)
            } catch (e: Exception) {
                null
            }
            if (analysed != null) {
                cache.writeText(RecordingScorer.toJson(analysed, rec.journalSha256))
                results += analysed
                _analyses.value = results.sortedByDescending { it.startedAtWallMillis }
            }
        }
        _analyses.value = results.sortedByDescending { it.startedAtWallMillis }
        _analysing.value = false
        // remove analyses of recordings that no longer exist
        val keep = usable.map { "${it.recordingId}.json" }.toSet()
        dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
    }
}
