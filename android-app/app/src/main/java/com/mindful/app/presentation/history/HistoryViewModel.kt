package com.mindful.app.presentation.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.domain.usecase.ObserveMonitoringHistoryUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Exposes the stored history, together with the range the user is viewing and
 * the record they have selected.
 *
 * Both of those are view preferences, not data: the view model narrows and
 * selects records that already exist, and never creates or derives a value.
 */
@HiltViewModel
class HistoryViewModel @Inject constructor(
    observeMonitoringHistory: ObserveMonitoringHistoryUseCase
) : ViewModel() {

    private val selectedRange = MutableStateFlow(HistoryRange.ALL)
    private val selectedItemId = MutableStateFlow<String?>(null)

    val uiState: StateFlow<HistoryUiState> = combine(
        observeMonitoringHistory(),
        selectedRange,
        selectedItemId
    ) { history, range, itemId ->
        val visibleItems = range.apply(history)
        HistoryUiState.Content(
            range = range,
            items = visibleItems,
            selectedItem = visibleItems.firstOrNull { it.id == itemId }
                ?: visibleItems.firstOrNull()
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
        initialValue = HistoryUiState.Loading
    )

    fun onRangeSelected(range: HistoryRange) {
        selectedRange.value = range
    }

    fun onItemSelected(itemId: String) {
        selectedItemId.value = itemId
    }

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
    }
}
