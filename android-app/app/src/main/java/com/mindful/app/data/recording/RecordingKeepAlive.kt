package com.mindful.app.data.recording

import com.mindful.app.core.di.ApplicationScope
import com.mindful.app.domain.model.BackgroundProtection
import com.mindful.app.domain.model.PersistenceStatus
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.RecordingSummary
import com.mindful.app.domain.repository.RecordingBackgroundStatus
import com.mindful.app.domain.repository.SensorRecordingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Whatever keeps the app process running in the background: a foreground service in the app. */
interface KeepAliveController {
    /** True while the keep-alive is actually in effect. */
    val running: StateFlow<Boolean>

    /** Asks for the keep-alive; false if it cannot be had (for example, a permission is missing). */
    fun start(): Boolean

    fun stop()
}

/**
 * Keeps the app alive while a recording needs it: while samples are being
 * recorded, and until the recording's journal has been closed and saved.
 * Without it, Android may stop the app when the screen turns off or the user
 * switches apps. The recording would then be saved only up to that point and
 * marked interrupted.
 */
@Singleton
class RecordingKeepAlive @Inject constructor(
    private val recording: SensorRecordingRepository,
    private val controller: KeepAliveController,
    @ApplicationScope private val scope: CoroutineScope
) : RecordingBackgroundStatus {

    private var job: Job? = null

    override val protection: StateFlow<BackgroundProtection> =
        combine(recording.summary.map(::needed), controller.running) { needed, running ->
            when {
                !needed -> BackgroundProtection.NOT_NEEDED
                running -> BackgroundProtection.PROTECTED
                else -> BackgroundProtection.UNPROTECTED
            }
        }.stateIn(scope, SharingStarted.Eagerly, BackgroundProtection.NOT_NEEDED)

    /** Starts following the recorder; call once, from the application. */
    fun observe() {
        if (job != null) return
        job = scope.launch {
            recording.summary.map(::needed).distinctUntilChanged().collect { needed ->
                if (needed) controller.start() else controller.stop()
            }
        }
    }

    companion object {
        /** Recording now, or the journal is still open (a capacity stop keeps counting until the user stops). */
        fun needed(summary: RecordingSummary): Boolean =
            summary.status == RecordingStatus.RECORDING || summary.persistence == PersistenceStatus.SAVING
    }
}
