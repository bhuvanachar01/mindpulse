package com.mindful.app.data.recording.export

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.gsr
import com.mindful.app.data.recording.RecordingFixtures.info
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.data.recording.store.InMemoryRecordingCatalog
import com.mindful.app.data.recording.store.RecordingStorageLocations
import com.mindful.app.data.recording.store.RecordingStore
import com.mindful.app.domain.model.CloudUploadResult
import com.mindful.app.domain.model.SensorSourceKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Saving a recording writes CSV copies of exactly the exported samples, then hands the export to the uploader. */
class SavedRecordingCsvTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private val clock = WallClock { now++ }

    private class MemorySaver : PhoneCsvSaver {
        val files = LinkedHashMap<String, String>()
        override fun save(name: String, write: (OutputStream) -> Unit): String {
            val out = ByteArrayOutputStream()
            write(out)
            files[name] = out.toString(Charsets.UTF_8.name())
            return "Download/Mindpulse/$name"
        }
    }

    private class FakeUploader(val result: CloudUploadResult) : CloudRecordingUploader {
        var uploaded: ExportedEcgFile? = null
        override suspend fun upload(file: ExportedEcgFile): CloudUploadResult {
            uploaded = file
            return result
        }
    }

    private fun recordOne(store: RecordingStore, withGsr: Boolean): String {
        val rec = SensorRecorder(RecorderCapacity(), clock, store)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(20) { k ->
            rec.onEcg(ecg(1L + 10 * k), 0, 0)
            if (withGsr) rec.onGsr(gsr(1L + 10 * k), 0, 0)
        }
        val id = rec.snapshot()!!.recordingId
        rec.stop()
        return id
    }

    private fun store() = RecordingStore(
        RecordingStorageLocations(File(tmp.root, "journals"), File(tmp.root, "exports")),
        InMemoryRecordingCatalog(), clock, ExportProvenance("com.mindful.app.test", "test"), Dispatchers.Unconfined
    )

    @Test
    fun `a save writes one CSV row per exported sample and uploads the same export`() = runBlocking {
        val s = store()
        val id = recordOne(s, withGsr = true)
        val saver = MemorySaver()
        val uploader = FakeUploader(CloudUploadResult.Queued(3))
        val outcome = DefaultSavedRecordingPublisher(s, saver, uploader).publish(id)

        val export = EcgExportReader.read(File(outcome.export.filePath))
        val ecgRows = export.sessions.sumOf { it.ecgCounts.size }
        val gsrRows = export.gsrSeries.sumOf { it.gsrCounts.size }
        assertTrue(ecgRows > 0 && gsrRows > 0)
        assertEquals(ecgRows, outcome.ecgRows)
        assertEquals(gsrRows, outcome.gsrRows)
        assertNull(outcome.csvError)
        assertEquals(listOf("Download/Mindpulse/${id}_ecg.csv", "Download/Mindpulse/${id}_gsr.csv"), outcome.csvFiles)

        val ecgLines = saver.files.getValue("${id}_ecg.csv").trimEnd().lines()
        assertEquals(RecordingCsvWriter.ECG_HEADER, ecgLines[0])
        assertEquals(ecgRows + 1, ecgLines.size)
        val first = ecgLines[1].split(",")
        val session = export.sessions[0]
        assertEquals(session.ecgCounts[0].toString(), first[4])
        val mv = session.ecgCounts[0] * session.ecgVrefMv!!.toDouble() / EcgExportContract.COUNTS_FULL_SCALE / session.ecgGain!!
        assertEquals(mv, first[5].toDouble(), 1e-6)

        val gsrLines = saver.files.getValue("${id}_gsr.csv").trimEnd().lines()
        assertEquals(RecordingCsvWriter.GSR_HEADER, gsrLines[0])
        assertEquals(gsrRows + 1, gsrLines.size)

        assertEquals(export.sha256, uploader.uploaded!!.sha256)
        assertEquals(CloudUploadResult.Queued(3), outcome.cloud)
    }

    @Test
    fun `without GSR samples only the ECG file is written`() = runBlocking {
        val s = store()
        val id = recordOne(s, withGsr = false)
        val saver = MemorySaver()
        val outcome = DefaultSavedRecordingPublisher(s, saver, FakeUploader(CloudUploadResult.NotConfigured)).publish(id)
        assertEquals(listOf("${id}_ecg.csv"), saver.files.keys.toList())
        assertEquals(0, outcome.gsrRows)
        assertEquals(CloudUploadResult.NotConfigured, outcome.cloud)
    }

    @Test
    fun `a CSV failure is reported and the upload still runs`() = runBlocking {
        val s = store()
        val id = recordOne(s, withGsr = true)
        val broken = object : PhoneCsvSaver {
            override fun save(name: String, write: (OutputStream) -> Unit): String = throw java.io.IOException("storage full")
        }
        val uploader = FakeUploader(CloudUploadResult.Uploaded(4))
        val outcome = DefaultSavedRecordingPublisher(s, broken, uploader).publish(id)
        assertEquals("storage full", outcome.csvError)
        assertTrue(outcome.csvFiles.isEmpty())
        assertEquals(CloudUploadResult.Uploaded(4), outcome.cloud)
    }
}
