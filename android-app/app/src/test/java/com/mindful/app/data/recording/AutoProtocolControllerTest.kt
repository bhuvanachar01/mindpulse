package com.mindful.app.data.recording

import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.AutoProtocolStep
import com.mindful.app.domain.model.CloudUploadResult
import com.mindful.app.domain.model.EcgExportResult
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.model.SavedRecordingOutcome
import com.mindful.app.domain.repository.SavedRecordingPublisher
import com.mindful.app.domain.repository.SensorRecordingRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The automatic session marks Baseline, Stress task and Recovery for 5 min each, then stops and saves. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoProtocolControllerTest {

    private class FakeRecorder : SensorRecordingRepository {
        val marks = ArrayList<Pair<ProtocolPhase?, String?>>()
        var ecgArriving = true
        var stops = 0
        private val _summary = MutableStateFlow(RecordingSummary())
        override val summary: StateFlow<RecordingSummary> = _summary

        override fun start() {
            _summary.value = RecordingSummary(status = RecordingStatus.RECORDING, recordingId = "rec-1",
                phaseMarkingAvailable = ecgArriving)
        }

        override fun stop() {
            stops++
            _summary.value = _summary.value.copy(status = RecordingStatus.STOPPED, phaseMarkingAvailable = false)
        }

        override fun snapshot(): Recording? = null
        override fun assembleEcgSessions(): List<AssembledEcgSession> = emptyList()

        override fun markPhase(phase: ProtocolPhase?, taskLabel: String?): Boolean {
            val s = _summary.value
            if (s.status != RecordingStatus.RECORDING || !ecgArriving) return false
            marks += phase to taskLabel
            _summary.value = s.copy(currentPhase = phase?.let { PhaseMarker(marks.size, it, taskLabel, 0, 0, 0, 0) })
            return true
        }

        /** The link drops: the recorder ends the running phase and no ECG arrives. */
        fun linkLost() {
            ecgArriving = false
            _summary.value = _summary.value.copy(currentPhase = null, phaseMarkingAvailable = false)
        }

        fun linkBack() {
            ecgArriving = true
            _summary.value = _summary.value.copy(phaseMarkingAvailable = true)
        }

        fun stopByHand() {
            _summary.value = _summary.value.copy(status = RecordingStatus.STOPPED)
        }
    }

    private class FakePublisher : SavedRecordingPublisher {
        val published = ArrayList<String>()
        override suspend fun publish(recordingId: String): SavedRecordingOutcome {
            published += recordingId
            return SavedRecordingOutcome(recordingId, EcgExportResult(recordingId, "x.json", "x.json.sha256", 1, 1, 0, 0, true),
                listOf("Download/Mindpulse/${recordingId}_ecg.csv"), 112500, 95000, null, CloudUploadResult.NotConfigured)
        }

        override suspend fun upload(recordingId: String) = CloudUploadResult.NotConfigured
    }

    private fun TestScope.controller(rec: FakeRecorder, pub: FakePublisher) = AutoProtocolController(
        rec, pub, WallClock { testScheduler.currentTime }, backgroundScope, StandardTestDispatcher(testScheduler),
        phaseSeconds = 300, pollMillis = 500
    )

    @Test
    fun `three 5-minute phases are marked in order, then the recording is stopped and saved`() = runTest {
        val rec = FakeRecorder()
        val pub = FakePublisher()
        val c = controller(rec, pub)
        c.start("Stroop")
        runCurrent()
        assertEquals(listOf(ProtocolPhase.BASELINE to null), rec.marks)
        assertEquals(AutoProtocolStep.BASELINE, c.state.value.step)

        advanceTimeBy(299_000)
        assertEquals("still in Baseline at 4:59", AutoProtocolStep.BASELINE, c.state.value.step)
        assertTrue(c.state.value.remainingSeconds in 1..2)

        advanceTimeBy(1_600)
        assertEquals(AutoProtocolStep.STRESS_TASK, c.state.value.step)
        assertEquals(ProtocolPhase.STRESS_TASK to "Stroop", rec.marks.last())

        advanceTimeBy(300_600)
        assertEquals(AutoProtocolStep.RECOVERY, c.state.value.step)
        advanceTimeBy(300_600)
        runCurrent()

        assertEquals(listOf(ProtocolPhase.BASELINE to null, ProtocolPhase.STRESS_TASK to "Stroop",
            ProtocolPhase.RECOVERY to null, null to null), rec.marks)
        assertEquals(1, rec.stops)
        assertEquals(listOf("rec-1"), pub.published)
        assertEquals(AutoProtocolStep.DONE, c.state.value.step)
        assertEquals(false, c.state.value.running)
        assertEquals("rec-1", c.state.value.outcome?.recordingId)
    }

    @Test
    fun `the Baseline timer starts only when ECG arrives`() = runTest {
        val rec = FakeRecorder().apply { ecgArriving = false }
        val c = controller(rec, FakePublisher())
        c.start("")
        advanceTimeBy(20_000)
        assertTrue("nothing marked without ECG", rec.marks.isEmpty())
        assertTrue(c.state.value.waitingForEcg)

        rec.linkBack()
        advanceTimeBy(1_000)
        assertEquals(listOf(ProtocolPhase.BASELINE to null), rec.marks)
        assertEquals(false, c.state.value.waitingForEcg)
        assertTrue("the full 5 minutes are still ahead", c.state.value.remainingSeconds >= 299)
    }

    @Test
    fun `after a link drop the running phase is marked again and still ends on time`() = runTest {
        val rec = FakeRecorder()
        val c = controller(rec, FakePublisher())
        c.start("Stroop")
        advanceTimeBy(301_000)
        assertEquals(AutoProtocolStep.STRESS_TASK, c.state.value.step)

        rec.linkLost()
        advanceTimeBy(10_000)
        assertTrue(c.state.value.waitingForEcg)
        rec.linkBack()
        advanceTimeBy(1_000)
        assertEquals(ProtocolPhase.STRESS_TASK to "Stroop", rec.marks.last())
        assertEquals(2, rec.marks.count { it.first == ProtocolPhase.STRESS_TASK })

        advanceTimeBy(290_000)
        assertEquals("Stress task ended 5 min after it began, not after the drop", AutoProtocolStep.RECOVERY, c.state.value.step)
    }

    @Test
    fun `stopping the recording by hand ends the session without saving it again`() = runTest {
        val rec = FakeRecorder()
        val pub = FakePublisher()
        val c = controller(rec, pub)
        c.start("Stroop")
        advanceTimeBy(60_000)
        rec.stopByHand()
        advanceTimeBy(1_000)
        assertEquals(AutoProtocolStep.STOPPED, c.state.value.step)
        assertEquals(false, c.state.value.running)
        assertTrue(pub.published.isEmpty())
    }

    @Test
    fun `cancel ends the session and keeps the recording running`() = runTest {
        val rec = FakeRecorder()
        val c = controller(rec, FakePublisher())
        c.start("Stroop")
        advanceTimeBy(10_000)
        c.cancel()
        advanceTimeBy(400_000)
        assertEquals(AutoProtocolStep.STOPPED, c.state.value.step)
        assertEquals(RecordingStatus.RECORDING, rec.summary.value.status)
        assertEquals(listOf(ProtocolPhase.BASELINE to null), rec.marks)
    }
}
