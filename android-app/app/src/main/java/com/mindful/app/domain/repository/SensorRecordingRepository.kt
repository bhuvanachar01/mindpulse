package com.mindful.app.domain.repository

import com.mindful.app.domain.model.AssembledEcgSession
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingSummary
import kotlinx.coroutines.flow.StateFlow

/**
 * The lossless recording path for raw sensor data.
 *
 * Every successfully received and decoded sample is stored while recording,
 * independently of how often the UI renders. Anything not stored - an undecodable
 * value, a transport overflow, a capacity discard - is counted in the summary's
 * integrity, never silently dropped.
 */
interface SensorRecordingRepository {
    val summary: StateFlow<RecordingSummary>

    /** Starts a new, empty recording. Ignored while one is running. */
    fun start()

    /** Ends the recording; its data stays available through [snapshot]. */
    fun stop()

    /** An immutable copy of the current or last recording, or null if none was made. */
    fun snapshot(): Recording?

    /**
     * Gap-free ECG sessions cut from the current or last recording, each with the
     * reasons the inference input contract would refuse it.
     */
    fun assembleEcgSessions(): List<AssembledEcgSession>

    /**
     * Marks the start of [phase] (null: ends the current phase), anchored to the newest
     * ECG sample received. Refused (false) unless recording with ECG arriving, when
     * [taskLabel] is longer than allowed, or when ending a phase that is not running.
     * Writes to storage, so call it off the main thread.
     */
    fun markPhase(phase: ProtocolPhase?, taskLabel: String?): Boolean
}
