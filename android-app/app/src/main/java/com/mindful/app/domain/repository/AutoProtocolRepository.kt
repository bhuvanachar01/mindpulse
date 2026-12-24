package com.mindful.app.domain.repository

import com.mindful.app.domain.model.AutoProtocolState
import kotlinx.coroutines.flow.StateFlow

/** Runs the automatic session: 2 min 10 s each of Baseline, Stress task and Recovery, then Stop and save. */
interface AutoProtocolRepository {
    val state: StateFlow<AutoProtocolState>

    /** Starts recording if needed and runs the three phases; ignored while a session is running. */
    fun start(taskLabel: String)

    /** Ends the automatic session; the recording keeps running until Stop and save. */
    fun cancel()
}
