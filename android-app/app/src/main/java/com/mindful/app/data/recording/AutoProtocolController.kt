package com.mindful.app.data.recording

import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.core.time.WallClock
import com.mindful.app.domain.model.AutoProtocolState
import com.mindful.app.domain.model.AutoProtocolStep
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.repository.AutoProtocolRepository
import com.mindful.app.domain.repository.SavedRecordingPublisher
import com.mindful.app.domain.repository.SensorRecordingRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Marks Baseline, Stress task and Recovery for [phaseSeconds] each, then stops and saves.
 *
 * A phase's time starts when its mark is accepted, which needs ECG arriving; until then the
 * session waits. If the link drops, the recorder ends the current phase, so the session marks
 * it again as soon as ECG arrives; the phase still ends on time. Stopping the recording by hand
 * ends the session. Runs in the application scope, so it continues on other screens.
 */
@Singleton
class AutoProtocolController(
    private val recording: SensorRecordingRepository,
    private val publisher: SavedRecordingPublisher,
    private val clock: WallClock,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val phaseSeconds: Int,
    private val pollMillis: Long
) : AutoProtocolRepository {

    @Inject
    constructor(
        recording: SensorRecordingRepository,
        publisher: SavedRecordingPublisher,
        clock: WallClock,
        @ApplicationScope scope: CoroutineScope
    ) : this(recording, publisher, clock, scope, Dispatchers.IO, PHASE_SECONDS, POLL_MILLIS)

    private val _state = MutableStateFlow(AutoProtocolState())
    override val state: StateFlow<AutoProtocolState> = _state.asStateFlow()
    private var job: Job? = null

    override fun start(taskLabel: String) {
        if (_state.value.running) return
        val label = taskLabel.trim().take(ProtocolPhases.MAX_TASK_LABEL_CHARS).ifEmpty { null }
        _state.value = AutoProtocolState(running = true, step = AutoProtocolStep.BASELINE, phaseSeconds = phaseSeconds,
            waitingForEcg = true, taskLabel = label)
        job = scope.launch { run(label) }
    }

    override fun cancel() {
        job?.cancel()
        job = null
        if (_state.value.running) {
            _state.update { it.copy(running = false, step = AutoProtocolStep.STOPPED, remainingSeconds = 0,
                waitingForEcg = false, stopReason = "Automatic session cancelled; the recording keeps running until Stop and save.") }
        }
    }

    private suspend fun run(label: String?) {
        if (recording.summary.value.status != RecordingStatus.RECORDING) withContext(io) { recording.start() }
        val phases = listOf(
            AutoProtocolStep.BASELINE to ProtocolPhase.BASELINE,
            AutoProtocolStep.STRESS_TASK to ProtocolPhase.STRESS_TASK,
            AutoProtocolStep.RECOVERY to ProtocolPhase.RECOVERY
        )
        for ((step, phase) in phases) {
            val phaseLabel = if (phase == ProtocolPhase.STRESS_TASK) label else null
            _state.update { it.copy(step = step, remainingSeconds = phaseSeconds, waitingForEcg = true) }
            while (!mark(phase, phaseLabel)) {
                if (stoppedByHand()) return
                delay(pollMillis)
            }
            val endAt = clock.nowMillis() + phaseSeconds * 1000L
            while (true) {
                if (stoppedByHand()) return
                val left = endAt - clock.nowMillis()
                if (left <= 0) break
                val summary = recording.summary.value
                val marked = summary.currentPhase?.phase == phase
                // The recorder ends the phase when the link drops: mark it again once ECG is back.
                if (!marked && summary.phaseMarkingAvailable) mark(phase, phaseLabel)
                _state.update { it.copy(remainingSeconds = ((left + 999) / 1000).toInt(),
                    waitingForEcg = recording.summary.value.currentPhase?.phase != phase) }
                delay(minOf(pollMillis, left))
            }
        }
        withContext(io) { recording.markPhase(null, null) }
        _state.update { it.copy(step = AutoProtocolStep.SAVING, remainingSeconds = 0, waitingForEcg = false) }
        val id = recording.summary.value.recordingId
        withContext(io) { recording.stop() }
        val outcome = try {
            id?.let { publisher.publish(it) }
        } catch (e: RecordingArchiveException) {
            _state.update { it.copy(running = false, step = AutoProtocolStep.STOPPED, stopReason = e.message) }
            return
        }
        _state.update { it.copy(running = false, step = AutoProtocolStep.DONE, outcome = outcome) }
    }

    private suspend fun mark(phase: ProtocolPhase, label: String?): Boolean =
        withContext(io) { recording.markPhase(phase, label) }

    /** The recording was stopped by hand or by the storage limit: the session ends there. */
    private fun stoppedByHand(): Boolean {
        val status = recording.summary.value.status
        if (status == RecordingStatus.RECORDING) return false
        _state.update { it.copy(running = false, step = AutoProtocolStep.STOPPED, remainingSeconds = 0, waitingForEcg = false,
            stopReason = if (status == RecordingStatus.STOPPED_CAPACITY) "The recording reached its storage limit."
            else "The recording was stopped before the session finished.") }
        return true
    }

    companion object {
        /**
         * 2 min 10 s per phase (6.5 min in all). A phase holds a few samples less than its wall time, and 3 model
         * windows (60 s every 30 s) need 120 s of data, so 120 s phases gave only 2; the extra 10 s give 3.
         */
        const val PHASE_SECONDS = 130
        private const val POLL_MILLIS = 500L
    }
}
