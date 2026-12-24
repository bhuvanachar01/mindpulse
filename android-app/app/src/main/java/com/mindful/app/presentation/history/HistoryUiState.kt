package com.mindful.app.presentation.history

import com.mindful.app.domain.model.MonitoringHistoryItem

/**
 * What the history screen can show at any moment.
 */
sealed interface HistoryUiState {

    /** The stored history has not arrived yet. */
    data object Loading : HistoryUiState

    /**
     * The history is available.
     *
     * [items] is the stored history narrowed to [range], newest first.
     * [selectedItem] is the record whose details are shown, and is null only
     * when [items] is empty.
     */
    data class Content(
        val range: HistoryRange,
        val items: List<MonitoringHistoryItem>,
        val selectedItem: MonitoringHistoryItem?
    ) : HistoryUiState
}
