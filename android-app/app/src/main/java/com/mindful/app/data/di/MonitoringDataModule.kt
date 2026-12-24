package com.mindful.app.data.di

import com.mindful.app.data.monitoring.DeviceMonitoringRepository
import com.mindful.app.domain.repository.MonitoringRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MonitoringDataModule {
    @Binds
    @Singleton
    abstract fun bindMonitoringRepository(
        repository: DeviceMonitoringRepository
    ): MonitoringRepository
}
