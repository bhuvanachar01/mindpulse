package com.mindful.app.presentation.dashboard

import com.mindful.app.domain.model.CurrentMonitoringSnapshot

/**
 * What the dashboard can show at any moment.
 */
sealed interface DashboardUiState {

    /** No monitoring snapshot has arrived yet. */
    data object Loading : DashboardUiState

    /** A monitoring snapshot is available and ready to render. */
    data class Content(val snapshot: CurrentMonitoringSnapshot) : DashboardUiState
}
