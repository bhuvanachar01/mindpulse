package com.mindful.app.data.recording.export

import com.mindful.app.domain.model.CloudUploadResult
import com.mindful.app.domain.model.SavedRecordingOutcome
import com.mindful.app.domain.repository.RecordingArchiveRepository
import com.mindful.app.domain.repository.SavedRecordingPublisher
import java.io.File
import java.io.OutputStream
import javax.inject.Inject

/** Writes a named file to a folder the phone's Files app can open; returns where it went. */
interface PhoneCsvSaver {
    fun save(name: String, write: (OutputStream) -> Unit): String
}

/** Sends a validated export to cloud storage. */
interface CloudRecordingUploader {
    suspend fun upload(file: ExportedEcgFile): CloudUploadResult
}

/**
 * Every save produces the checked JSON export (with its .sha256), then CSV copies of the same
 * samples, then the cloud upload. Each step works from the export that was read back and
 * validated, so the CSV and the cloud copy hold exactly what the export holds.
 */
class DefaultSavedRecordingPublisher @Inject constructor(
    private val archive: RecordingArchiveRepository,
    private val csv: PhoneCsvSaver,
    private val cloud: CloudRecordingUploader
) : SavedRecordingPublisher {

    override suspend fun publish(recordingId: String): SavedRecordingOutcome {
        val export = archive.exportEcgSessions(recordingId)
        val file = EcgExportReader.read(File(export.filePath))
        val written = ArrayList<String>()
        var ecgRows = 0
        var gsrRows = 0
        val csvError = try {
            written += csv.save(RecordingCsvWriter.ecgFileName(file)) { ecgRows = RecordingCsvWriter.writeEcg(file, it) }
            if (file.gsrSeries.isNotEmpty()) {
                written += csv.save(RecordingCsvWriter.gsrFileName(file)) { gsrRows = RecordingCsvWriter.writeGsr(file, it) }
            }
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
        val cloudResult = cloud.upload(file)
        return SavedRecordingOutcome(recordingId, export, written, ecgRows, gsrRows, csvError, cloudResult)
    }

    override suspend fun upload(recordingId: String): CloudUploadResult {
        val export = archive.exportEcgSessions(recordingId)
        return cloud.upload(EcgExportReader.read(File(export.filePath)))
    }
}
