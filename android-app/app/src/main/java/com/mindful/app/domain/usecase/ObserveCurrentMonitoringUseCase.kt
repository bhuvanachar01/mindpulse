package com.mindful.app.domain.usecase

import com.mindful.app.domain.model.CurrentMonitoringSnapshot
import com.mindful.app.domain.repository.MonitoringRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ObserveCurrentMonitoringUseCase @Inject constructor(
    private val monitoringRepository: MonitoringRepository
) {
    operator fun invoke(): Flow<CurrentMonitoringSnapshot> =
        monitoringRepository.observeCurrentMonitoring()
}
