package com.mindful.app.domain.repository

import com.mindful.app.domain.model.LiveAnalysisState
import com.mindful.app.domain.model.RecordingAnalysis
import kotlinx.coroutines.flow.StateFlow

/** Model output and heart rate computed on the phone from the live ECG stream. */
interface LiveAnalysisRepository {
    val state: StateFlow<LiveAnalysisState>
}

/** The model run over saved recordings (cached; recomputed when the model changes). */
interface RecordingAnalysisRepository {
    /** One entry per saved recording that could be read, newest first. */
    val analyses: StateFlow<List<RecordingAnalysis>>

    /** True while recordings are being analysed. */
    val analysing: StateFlow<Boolean>
}
