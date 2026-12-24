package com.mindful.app.data.di

import com.mindful.app.data.device.DefaultDeviceLinkRepository
import com.mindful.app.data.device.DeviceTransport
import com.mindful.app.data.device.ble.AndroidBleDeviceTransport
import com.mindful.app.data.device.sim.SimulatedDeviceTransport
import com.mindful.app.data.recording.SensorRecorder
import com.mindful.app.domain.repository.DeviceLinkRepository
import com.mindful.app.domain.repository.SensorRecordingRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton

/** The in-app simulated AIMH device. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SimulatedTransport

/** The real AIMH device over Bluetooth Low Energy. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class BleTransport

@Module
@InstallIn(SingletonComponent::class)
abstract class DeviceLinkModule {
    @Binds
    @Singleton
    abstract fun bindDeviceLinkRepository(impl: DefaultDeviceLinkRepository): DeviceLinkRepository

    @Binds
    @Singleton
    abstract fun bindSensorRecordingRepository(impl: SensorRecorder): SensorRecordingRepository

    @Binds
    @SimulatedTransport
    abstract fun bindSimulatedTransport(impl: SimulatedDeviceTransport): DeviceTransport

    @Binds
    @BleTransport
    abstract fun bindBleTransport(impl: AndroidBleDeviceTransport): DeviceTransport
}
