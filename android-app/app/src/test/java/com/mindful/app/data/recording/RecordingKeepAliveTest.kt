package com.mindful.app.data.recording

import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.BackgroundProtection
import com.mindful.app.domain.model.PersistenceStatus
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.repository.SensorRecordingRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingKeepAliveTest {

    private class FakeRecorder : SensorRecordingRepository {
        override val summary = MutableStateFlow(RecordingSummary())
        override fun start() = Unit
        override fun stop() = Unit
        override fun snapshot(): Recording? = null
        override fun assembleEcgSessions(): List<AssembledEcgSession> = emptyList()
        override fun markPhase(phase: ProtocolPhase?, taskLabel: String?) = false
    }

    /** Records calls; [allowed] decides whether the keep-alive can actually run. */
    private class FakeController(var allowed: Boolean = true) : KeepAliveController {
        val calls = mutableListOf<String>()
        override val running = MutableStateFlow(false)
        override fun start(): Boolean {
            calls += "start"
            running.value = allowed
            return allowed
        }
        override fun stop() {
            calls += "stop"
            running.value = false
        }
    }

    private class Rig(private val scope: TestScope, allowed: Boolean = true) {
        val recorder = FakeRecorder()
        val controller = FakeController(allowed)
        val keepAlive = RecordingKeepAlive(recorder, controller, scope.backgroundScope)

        fun set(status: RecordingStatus, persistence: PersistenceStatus) {
            recorder.summary.value = RecordingSummary(status = status, persistence = persistence)
            scope.runCurrent()   // a StateFlow keeps only the latest value: let the follower see each one
        }
    }

    private val TestScope.protection: (Rig) -> BackgroundProtection get() = { rig -> runCurrent(); rig.keepAlive.protection.value }

    @Test
    fun `the app is kept alive from recording start until the journal is saved`() = runTest {
        val rig = Rig(this)
        rig.keepAlive.observe()
        runCurrent()
        assertEquals(listOf("stop"), rig.controller.calls)   // idle at start: nothing to keep alive
        assertEquals(BackgroundProtection.NOT_NEEDED, protection(rig))

        rig.set(RecordingStatus.RECORDING, PersistenceStatus.SAVING)
        assertEquals(BackgroundProtection.PROTECTED, protection(rig))
        rig.set(RecordingStatus.STOPPED, PersistenceStatus.SAVING)   // stopping: the journal is still being closed
        assertEquals(BackgroundProtection.PROTECTED, protection(rig))
        rig.set(RecordingStatus.STOPPED, PersistenceStatus.SAVED)
        assertEquals(BackgroundProtection.NOT_NEEDED, protection(rig))
        assertEquals(listOf("stop", "start", "stop"), rig.controller.calls)
    }

    @Test
    fun `a capacity stop stays protected until the user stops and the journal is closed`() = runTest {
        val rig = Rig(this)
        rig.keepAlive.observe()
        runCurrent()
        rig.set(RecordingStatus.RECORDING, PersistenceStatus.SAVING)
        rig.set(RecordingStatus.STOPPED_CAPACITY, PersistenceStatus.SAVING)   // later samples still counted
        assertEquals(BackgroundProtection.PROTECTED, protection(rig))
        rig.set(RecordingStatus.STOPPED_CAPACITY, PersistenceStatus.SAVED)
        assertEquals(BackgroundProtection.NOT_NEEDED, protection(rig))
        assertEquals(listOf("stop", "start", "stop"), rig.controller.calls)
    }

    @Test
    fun `a recording that continues in memory after a storage failure is still kept alive`() = runTest {
        val rig = Rig(this)
        rig.keepAlive.observe()
        runCurrent()
        rig.set(RecordingStatus.RECORDING, PersistenceStatus.FAILED)
        assertEquals(BackgroundProtection.PROTECTED, protection(rig))
        rig.set(RecordingStatus.RECORDING, PersistenceStatus.MEMORY_ONLY)
        assertEquals(BackgroundProtection.PROTECTED, protection(rig))
        assertEquals(listOf("stop", "start"), rig.controller.calls)
    }

    @Test
    fun `without the keep-alive the recording is reported unprotected, never as protected`() = runTest {
        val rig = Rig(this, allowed = false)
        rig.keepAlive.observe()
        runCurrent()
        rig.set(RecordingStatus.RECORDING, PersistenceStatus.SAVING)
        assertEquals(BackgroundProtection.UNPROTECTED, protection(rig))
    }

    @Test
    fun `observing twice does not double the start and stop calls`() = runTest {
        val rig = Rig(this)
        rig.keepAlive.observe()
        rig.keepAlive.observe()
        runCurrent()
        rig.set(RecordingStatus.RECORDING, PersistenceStatus.SAVING)
        rig.set(RecordingStatus.STOPPED, PersistenceStatus.SAVED)
        runCurrent()
        assertEquals(listOf("stop", "start", "stop"), rig.controller.calls)
    }

    @Test
    fun `the keep-alive rule follows the recording and the open journal`() {
        fun needed(s: RecordingStatus, p: PersistenceStatus) = RecordingKeepAlive.needed(RecordingSummary(status = s, persistence = p))
        assertEquals(false, needed(RecordingStatus.IDLE, PersistenceStatus.MEMORY_ONLY))
        assertEquals(true, needed(RecordingStatus.RECORDING, PersistenceStatus.MEMORY_ONLY))
        assertEquals(true, needed(RecordingStatus.STOPPED_CAPACITY, PersistenceStatus.SAVING))
        assertEquals(false, needed(RecordingStatus.STOPPED_CAPACITY, PersistenceStatus.FAILED))
        assertEquals(false, needed(RecordingStatus.STOPPED, PersistenceStatus.SAVED))
    }
}
