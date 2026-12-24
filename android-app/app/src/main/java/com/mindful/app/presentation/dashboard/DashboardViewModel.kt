package com.mindful.app.presentation.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.domain.usecase.ObserveCurrentMonitoringUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Exposes the current monitoring snapshot to the dashboard.
 *
 * The view model depends only on the use case, so the underlying data source
 * can be replaced without changing this class.
 */
@HiltViewModel
class DashboardViewModel @Inject constructor(
    observeCurrentMonitoring: ObserveCurrentMonitoringUseCase
) : ViewModel() {

    val uiState: StateFlow<DashboardUiState> = observeCurrentMonitoring()
        .map<_, DashboardUiState> { snapshot -> DashboardUiState.Content(snapshot) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
            initialValue = DashboardUiState.Loading
        )

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
    }
}
