package com.mindful.app.presentation.history

import androidx.annotation.StringRes
import com.mindful.app.R
import com.mindful.app.domain.model.MonitoringHistoryItem

/**
 * How much of the stored history the screen shows.
 *
 * This is a presentation-only filter over records that already exist. It does
 * not query, aggregate or derive anything.
 */
enum class HistoryRange(
    @StringRes val labelResId: Int,
    val dayCount: Int?
) {
    LAST_THREE_DAYS(R.string.history_range_three_days, 3),
    LAST_SEVEN_DAYS(R.string.history_range_seven_days, 7),
    ALL(R.string.history_range_all, null);

    /**
     * Applies the range to [history], which is ordered newest first.
     */
    fun apply(history: List<MonitoringHistoryItem>): List<MonitoringHistoryItem> =
        if (dayCount == null) history else history.take(dayCount)
}
