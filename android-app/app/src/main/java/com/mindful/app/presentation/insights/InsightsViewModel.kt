package com.mindful.app.presentation.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.domain.usecase.ObserveCurrentMonitoringUseCase
import com.mindful.app.domain.usecase.ObserveMonitoringHistoryUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Joins the current monitoring snapshot with the stored history so the insights
 * screen can show both the present state and the trend behind it.
 *
 * The view model only observes the two use cases. It does not generate,
 * schedule, analyse or threshold any value.
 */
@HiltViewModel
class InsightsViewModel @Inject constructor(
    observeCurrentMonitoring: ObserveCurrentMonitoringUseCase,
    observeMonitoringHistory: ObserveMonitoringHistoryUseCase
) : ViewModel() {

    val uiState: StateFlow<InsightsUiState> = combine(
        observeCurrentMonitoring(),
        observeMonitoringHistory()
    ) { snapshot, history ->
        InsightsUiState.Content(snapshot = snapshot, history = history)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
        initialValue = InsightsUiState.Loading
    )

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
    }
}
