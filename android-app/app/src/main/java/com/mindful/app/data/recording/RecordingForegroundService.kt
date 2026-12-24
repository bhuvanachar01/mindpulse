package com.mindful.app.data.recording

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mindful.app.MainActivity
import com.mindful.app.R
import com.mindful.app.core.config.AimhBuildConfiguration
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Foreground service of type `connectedDevice` (the AIMH sensor is an external
 * Bluetooth device) that keeps the app process, and a partial wake lock, alive
 * while a recording is open. It does no recording work itself: the recorder and
 * the device link keep running in the app process as usual.
 */
class RecordingForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), serviceType())
        } catch (e: RuntimeException) {   // SecurityException, or a start Android does not allow now
            Log.w(AimhBuildConfiguration.LOG_TAG, "recording keep-alive could not start: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Mindpulse:recording")
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_LIMIT_MILLIS)
                }
        }
        _running.value = true
        // Not restarted after the process dies: the journal is recovered as interrupted instead.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        _running.value = false
        super.onDestroy()
    }

    private fun notification() = NotificationCompat.Builder(this, ensureChannel(this))
        .setSmallIcon(R.drawable.ic_metric_ecg)
        .setContentTitle(getString(R.string.recording_notification_title))
        .setContentText(getString(R.string.recording_notification_text))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .build()

    private fun serviceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1001

        /** Longer than any recording RecorderCapacity allows; a safety net if stop is never called. */
        private const val WAKE_LOCK_LIMIT_MILLIS = 4L * 60 * 60 * 1000

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private fun ensureChannel(context: Context): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.recording_notification_channel),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
            return CHANNEL_ID
        }
    }
}

/** Starts and stops [RecordingForegroundService]. */
@Singleton
class ServiceKeepAliveController @Inject constructor(
    @ApplicationContext private val context: Context
) : KeepAliveController {

    override val running: StateFlow<Boolean> = RecordingForegroundService.running

    override fun start(): Boolean {
        // Android 14+ allows a connectedDevice service only with a Bluetooth permission
        // granted; without one, starting it would crash the app, so record unprotected.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            ContextCompat.startForegroundService(context, Intent(context, RecordingForegroundService::class.java))
            true
        } catch (e: RuntimeException) {   // a background start Android does not allow
            Log.w(AimhBuildConfiguration.LOG_TAG, "recording keep-alive refused: ${e.message}")
            false
        }
    }

    override fun stop() {
        context.stopService(Intent(context, RecordingForegroundService::class.java))
    }
}
