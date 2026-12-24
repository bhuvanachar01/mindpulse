package com.mindful.app

import android.app.Application
import com.mindful.app.data.recording.RecordingKeepAlive
import dagger.hilt.android.HiltAndroidApp
import com.mindful.app.domain.repository.LiveAnalysisRepository
import com.mindful.app.domain.repository.RecordingAnalysisRepository
import javax.inject.Inject

@HiltAndroidApp
class AimhApplication : Application() {

    @Inject
    lateinit var recordingKeepAlive: RecordingKeepAlive

    /** Injected so the on-phone analysis starts with the app, not with the first screen that shows it. */
    @Inject
    lateinit var liveAnalysis: LiveAnalysisRepository

    @Inject
    lateinit var recordingAnalysis: RecordingAnalysisRepository

    override fun onCreate() {
        super.onCreate()
        recordingKeepAlive.observe()   // keeps the app alive while a recording is open
    }
}
