package com.mindful.app.data.device

import com.mindful.app.domain.model.DeviceCommand
import com.mindful.app.domain.model.LinkUnavailableReason
import com.mindful.app.domain.model.SensorDevice
import com.mindful.app.domain.model.SensorSourceKind
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** A scripted transport: tests choose connect outcomes and push raw events. */
class FakeTransport(override val kind: SensorSourceKind) : DeviceTransport {
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    var unavailable: LinkUnavailableReason? = null
    override var droppedEventCount: Long = 0
    val connectOutcomes = ArrayDeque<ConnectOutcome>()
    var connectCalls = 0
        private set
    var disconnectCalls = 0
        private set
    var scanCalls = 0
        private set
    val written = mutableListOf<DeviceCommand>()

    suspend fun push(event: TransportEvent) = _events.emit(event)

    override fun unavailableReason(): LinkUnavailableReason? = unavailable
    override fun startScan() { scanCalls++ }
    override fun stopScan() = Unit

    override suspend fun connect(device: SensorDevice): ConnectOutcome {
        connectCalls++
        return connectOutcomes.removeFirstOrNull() ?: ConnectOutcome.Connected(185)
    }

    override fun disconnect() { disconnectCalls++ }

    override suspend fun write(command: DeviceCommand): Boolean {
        written += command
        return true
    }
}
