package com.mindful.app.domain.repository

import com.mindful.app.domain.model.CurrentMonitoringSnapshot
import com.mindful.app.domain.model.MonitoringHistoryItem
import kotlinx.coroutines.flow.Flow

interface MonitoringRepository {
    fun observeCurrentMonitoring(): Flow<CurrentMonitoringSnapshot>

    fun observeMonitoringHistory(): Flow<List<MonitoringHistoryItem>>
}
