package com.mindful.app.presentation.insights

import com.mindful.app.domain.model.CurrentMonitoringSnapshot
import com.mindful.app.domain.model.MonitoringHistoryItem

/**
 * What the insights screen can show at any moment.
 */
sealed interface InsightsUiState {

    /** Neither the current snapshot nor the history has arrived yet. */
    data object Loading : InsightsUiState

    /** Both the current snapshot and the history are available. */
    data class Content(
        val snapshot: CurrentMonitoringSnapshot,
        val history: List<MonitoringHistoryItem>
    ) : InsightsUiState
}
