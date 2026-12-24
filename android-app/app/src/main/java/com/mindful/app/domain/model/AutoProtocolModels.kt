package com.mindful.app.domain.model

/** Where an automatic session is: the three timed phases, then saving. */
enum class AutoProtocolStep {
    BASELINE,
    STRESS_TASK,
    RECOVERY,
    SAVING,
    DONE,
    STOPPED
}

/**
 * An automatic data-collection session: Baseline, Stress task and Recovery for a fixed
 * time each, marked by the app, then Stop and save.
 */
data class AutoProtocolState(
    val running: Boolean = false,
    val step: AutoProtocolStep? = null,
    /** Seconds left in the current phase; 0 while waiting for ECG or saving. */
    val remainingSeconds: Int = 0,
    val phaseSeconds: Int = 0,
    /** The phase is waiting to be marked: no ECG is arriving yet. */
    val waitingForEcg: Boolean = false,
    val taskLabel: String? = null,
    /** Why the session ended early, if it did. */
    val stopReason: String? = null,
    /** The saved recording, once the session has finished. */
    val outcome: SavedRecordingOutcome? = null
)
