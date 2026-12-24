package com.mindful.app.data.recording.store

import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingFixtures.BLE
import com.mindful.app.data.recording.RecordingFixtures.ecg
import com.mindful.app.data.recording.RecordingFixtures.info
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.data.recording.export.EcgExportReader
import com.mindful.app.data.recording.export.ExportProvenance
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StudyIds
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Recordings carry a pseudonymous participant ID from the study profile into their export; names are refused. */
class ParticipantIdTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private val clock = WallClock { now++ }
    private val catalog = InMemoryRecordingCatalog()

    private fun store(participant: String?) = RecordingStore(
        RecordingStorageLocations(File(tmp.root, "journals"), File(tmp.root, "exports")),
        catalog, clock, ExportProvenance("com.mindful.app.test", "test"), Dispatchers.Unconfined,
        participantForNewRecording = { participant }
    )

    private fun record(store: RecordingStore): String {
        val rec = SensorRecorder(RecorderCapacity(), clock, store)
        rec.start()
        rec.onLinkStarting(BLE, SensorSourceKind.BLE_DEVICE)
        rec.onDeviceInfo(info())
        repeat(20) { k -> rec.onEcg(ecg(1L + 10 * k), 0, 0) }
        val id = rec.snapshot()!!.recordingId
        rec.stop()
        return id
    }

    @Test
    fun `study codes are accepted and names are not`() {
        listOf("AIMH-P001", "AIMH-P050", "AIMH-T01").forEach { assertTrue(it, StudyIds.isParticipantId(it)) }
        listOf("John Smith", "AIMH-P1", "AIMH-T001", "aimh-p001", "P001", "").forEach { assertFalse(it, StudyIds.isParticipantId(it)) }
        assertEquals("AIMH-P001", StudyIds.normalise("  aimh-p001 "))
        assertTrue(StudyIds.isInitials("AB"))
        assertFalse(StudyIds.isInitials("A"))
    }

    @Test
    fun `a new recording is tagged with the profile's participant`() {
        val s = store("AIMH-P007")
        val id = record(s)
        assertEquals("AIMH-P007", catalog.get(id)!!.participantId)
    }

    @Test
    fun `an invalid profile value never reaches a recording`() {
        val s = store("John Smith")
        val id = record(s)
        assertNull(catalog.get(id)!!.participantId)
    }

    @Test
    fun `a saved recording's participant can be corrected, and names are refused`() = runBlocking {
        val s = store(null)
        val id = record(s)
        s.setParticipantId(id, "aimh-t03")
        assertEquals("AIMH-T03", catalog.get(id)!!.participantId)
        try {
            s.setParticipantId(id, "Jane Doe")
            fail("a name was accepted")
        } catch (e: RecordingArchiveException) {
            assertTrue(e.message!!.contains("never a name"))
        }
        assertEquals("unchanged after a refusal", "AIMH-T03", catalog.get(id)!!.participantId)
        s.setParticipantId(id, null)
        assertNull(catalog.get(id)!!.participantId)
    }

    @Test
    fun `the export carries the participant and passes the strict reader`() = runBlocking {
        val s = store("AIMH-P012")
        val id = record(s)
        val result = s.exportEcgSessions(id)
        assertTrue(result.verified)
        val file = EcgExportReader.read(File(result.filePath))
        assertEquals("AIMH-P012", file.participantId)
        assertTrue(File(result.filePath).readText().contains("\"participant_id_status\": \"COLLECTED\""))
    }

    @Test
    fun `without a participant the export says not collected`() = runBlocking {
        val s = store(null)
        val id = record(s)
        val result = s.exportEcgSessions(id)
        assertNull(EcgExportReader.read(File(result.filePath)).participantId)
        assertTrue(File(result.filePath).readText().contains("\"participant_id_status\": \"NOT_COLLECTED\""))
    }
}
