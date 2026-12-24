package com.mindful.app.data.cloud

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.mindful.app.data.recording.PhaseInterval
import com.mindful.app.data.recording.export.CloudRecordingUploader
import com.mindful.app.data.recording.export.EcgExportContract
import com.mindful.app.data.recording.export.ExportedEcgFile
import com.mindful.app.domain.model.CloudUploadResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Uploads a saved recording to Cloud Firestore (works on Firebase's free Spark plan):
 *
 *   recordings/{recordingId}                 participant, integrity, conversions, phases, sample counts
 *   recordings/{recordingId}/chunks/{id}     up to [CHUNK_SAMPLES] samples of one ECG session or GSR series
 *
 * The phone signs in anonymously; firebase/firestore.rules lets signed-in phones write and nobody read
 * from a phone. Firestore keeps writes made offline and sends them when the phone is back online.
 * Without google-services.json in app/, no Firebase app exists and nothing is sent.
 */
class FirestoreRecordingUploader @Inject constructor(
    @ApplicationContext private val context: Context
) : CloudRecordingUploader {

    override suspend fun upload(file: ExportedEcgFile): CloudUploadResult = withContext(Dispatchers.IO) {
        if (FirebaseApp.getApps(context).isEmpty()) return@withContext CloudUploadResult.NotConfigured
        val uid = try {
            val auth = FirebaseAuth.getInstance()
            (auth.currentUser ?: Tasks.await(auth.signInAnonymously(), SIGN_IN_SECONDS, TimeUnit.SECONDS).user)?.uid
                ?: return@withContext CloudUploadResult.Failed("Firebase sign-in returned no user")
        } catch (e: Exception) {
            return@withContext CloudUploadResult.Failed(
                "Could not sign in to Firebase (${e.cause?.message ?: e.message}). The first upload needs internet, " +
                    "and Anonymous sign-in must be enabled in the Firebase console."
            )
        }
        try {
            val db = FirebaseFirestore.getInstance()
            val doc = db.collection(COLLECTION).document(file.recordingId)
            val chunks = chunksOf(file)
            val writes = ArrayList<Task<Void>>()
            writes += doc.set(metadata(file, uid, chunks.size))
            chunks.forEach { (id, data) -> writes += doc.collection(CHUNKS).document(id).set(data) }
            try {
                Tasks.await(Tasks.whenAll(writes), COMMIT_SECONDS, TimeUnit.SECONDS)
                CloudUploadResult.Uploaded(writes.size)
            } catch (e: TimeoutException) {
                CloudUploadResult.Queued(writes.size)
            }
        } catch (e: Exception) {
            CloudUploadResult.Failed("Firebase upload failed: ${e.cause?.message ?: e.message}")
        }
    }

    private fun metadata(file: ExportedEcgFile, uid: String, chunkCount: Int): Map<String, Any?> {
        val first = file.sessions.firstOrNull()
        val phases = (file.sessions.flatMap { it.protocolPhases } + file.gsrSeries.flatMap { it.protocolPhases }).distinct()
        return mapOf(
            "recording_id" to file.recordingId,
            "started_at_wall_ms" to file.recordingId.removePrefix("rec-").toLongOrNull(),
            "participant_id" to file.participantId,
            "export_schema" to file.schema,
            "export_sha256" to file.sha256,
            "storage_state" to file.storageState,
            "recording_status" to file.recordingStatus,
            "sources" to (file.sessions.map { it.source } + file.gsrSeries.map { it.source }).distinct(),
            "quality_flags" to (file.sessions.flatMap { it.qualityFlags } + file.gsrSeries.flatMap { it.qualityFlags }).map { it.name }.distinct(),
            "ecg_sessions" to file.sessions.size,
            "ecg_samples" to file.sessions.sumOf { it.ecgCounts.size },
            "ecg_nominal_rate_hz" to first?.nominalSamplingRateHz,
            "ecg_vref_mv" to first?.ecgVrefMv,
            "ecg_gain" to first?.ecgGain,
            "ecg_full_scale_counts" to EcgExportContract.COUNTS_FULL_SCALE,
            "gsr_series" to file.gsrSeries.size,
            "gsr_samples" to file.gsrSeries.sumOf { it.gsrCounts.size },
            "gsr_full_scale_mv" to file.gsrSeries.firstOrNull()?.fullScaleMillivolts,
            "gsr_quantity" to "VOLTAGE_AT_ADC_INPUT_NOT_SKIN_CONDUCTANCE",
            "integrity" to mapOf(
                "ecg_samples" to file.integrity.ecgSamples,
                "gsr_samples" to file.integrity.gsrSamples,
                "ecg_invalid_samples" to file.integrity.ecgInvalidSamples,
                "lost_packets" to file.integrity.lostPackets,
                "lost_samples" to file.integrity.lostSamples
            ),
            "phases" to phases.map(::phaseMap),
            "chunk_count" to chunkCount,
            "chunk_samples" to CHUNK_SAMPLES,
            "uploaded_by" to uid,
            "uploaded_at" to FieldValue.serverTimestamp()
        )
    }

    private fun chunksOf(file: ExportedEcgFile): List<Pair<String, Map<String, Any?>>> {
        val out = ArrayList<Pair<String, Map<String, Any?>>>()
        file.sessions.forEachIndexed { s, session ->
            for ((c, from) in (session.ecgCounts.indices step CHUNK_SAMPLES).withIndex()) {
                val to = minOf(from + CHUNK_SAMPLES, session.ecgCounts.size)
                out += "ecg_s${pad(s)}_c${pad(c)}" to mapOf(
                    "signal" to "ecg",
                    "session_id" to session.sessionId,
                    "chunk_index" to c,
                    "first_sample_index" to session.firstSampleIndex + from,
                    "device_time_us" to session.deviceTimeUs.slice(from until to),
                    "counts" to session.ecgCounts.slice(from until to).map { it.toLong() }
                )
            }
        }
        file.gsrSeries.forEachIndexed { s, series ->
            for ((c, from) in (series.gsrCounts.indices step CHUNK_SAMPLES).withIndex()) {
                val to = minOf(from + CHUNK_SAMPLES, series.gsrCounts.size)
                out += "gsr_s${pad(s)}_c${pad(c)}" to mapOf(
                    "signal" to "gsr",
                    "series_id" to series.seriesId,
                    "chunk_index" to c,
                    "first_sample_index" to series.firstSampleIndex + from,
                    "device_time_us" to series.deviceTimeUs.slice(from until to),
                    "counts" to series.gsrCounts.slice(from until to).map { it.toLong() }
                )
            }
        }
        return out
    }

    private fun phaseMap(p: PhaseInterval) = mapOf(
        "segment_index" to p.segmentIndex,
        "phase" to p.phase.name,
        "task_label" to p.taskLabel,
        "after_device_time_us" to p.afterDeviceTimeUs,
        "until_device_time_us" to p.untilDeviceTimeUs
    )

    private fun pad(i: Int) = i.toString().padStart(3, '0')

    companion object {
        const val COLLECTION = "recordings"
        const val CHUNKS = "chunks"
        /** About 180 KB per document, well under Firestore's 1 MiB document limit. */
        const val CHUNK_SAMPLES = 10_000
        private const val SIGN_IN_SECONDS = 20L
        private const val COMMIT_SECONDS = 60L
    }
}
