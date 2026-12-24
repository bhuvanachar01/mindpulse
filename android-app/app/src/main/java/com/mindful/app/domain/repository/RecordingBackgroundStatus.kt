package com.mindful.app.domain.repository

import com.mindful.app.domain.model.BackgroundProtection
import kotlinx.coroutines.flow.StateFlow

/** Whether a running recording is protected from Android stopping the app in the background. */
interface RecordingBackgroundStatus {
    val protection: StateFlow<BackgroundProtection>
}
