package com.mindful.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.repository.SensorRecordingRepository
import com.mindful.app.presentation.app.AimhApp
import com.mindful.app.presentation.theme.AimhTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var recording: SensorRecordingRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keepScreenOnWhileRecording()
        setContent {
            AimhTheme {
                AimhApp()
            }
        }
    }

    /**
     * Some phones (vivo among them) throttle Bluetooth once the screen has been off for a few
     * minutes, and the board's packets are then lost. While a recording runs and the app is on
     * screen, the screen stays on; it may dim, and switches off normally when recording stops.
     */
    private fun keepScreenOnWhileRecording() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                recording.summary.map { it.status == RecordingStatus.RECORDING }.distinctUntilChanged().collect { on ->
                    if (on) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }
    }
}
