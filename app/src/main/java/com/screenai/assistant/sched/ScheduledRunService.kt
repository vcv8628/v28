package com.screenai.assistant.sched

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.screenai.assistant.CrashLogger
import com.screenai.assistant.MicLock
import com.screenai.assistant.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the process alive while a scheduled run loads the model and drives the other app.
 * Declared specialUse|microphone. Android 14 refuses a microphone-type foreground service started from the background,
 * so it first tries both types and falls back to specialUse alone (nothing here needs the microphone).
 */
class ScheduledRunService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (ScheduledAgentManager.running) return START_NOT_STICKY
        ScheduledAgentManager.running = true
        MicLock.held = true // keeps the hands-free listener out of the way during the run
        goForeground("Starting scheduled task…")
        acquireWakeLock()
        val cfg = ScheduledAgentManager.load(this)
        job = scope.launch {
            val report = try {
                ScheduledRunner.run(this@ScheduledRunService, cfg) { msg -> updateNotification(msg) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                "Run cancelled."
            } catch (t: Throwable) {
                CrashLogger.write(this@ScheduledRunService, t)
                "Run failed: ${t.message ?: t.javaClass.simpleName}"
            }
            ScheduledAgentManager.setLastReport(this@ScheduledRunService, java.text.DateFormat.getDateTimeInstance().format(java.util.Date()) + "\n" + report)
            ScheduledAgentManager.schedule(this@ScheduledRunService)
            finishUp()
        }
        return START_NOT_STICKY
    }

    private fun finishUp() {
        releaseWakeLock()
        MicLock.held = false
        ScheduledAgentManager.running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Scheduled agent", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown only while a scheduled task is running"
                setSound(null, null)
            }
        )
    }

    private fun notification(text: String): Notification {
        channel()
        val wake = PendingIntent.getActivity(
            this, 2, Intent(this, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("ProtoAI scheduled task")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(wake, true) // turns the screen on from Doze even when the direct launch is blocked
            .build()
    }

    private fun goForeground(text: String) {
        val n = notification(text)
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        try {
            val type = if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            ServiceCompat.startForeground(this, NOTIF_ID, n, type)
        } catch (e: Exception) {
            ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        // SCREEN_BRIGHT + ACQUIRE_CAUSES_WAKEUP turns the screen on and keeps it on for the run (capped so it can never leak)
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "ProtoAI:scheduled"
        ).apply { acquire(45 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (t: Throwable) {
        }
        wakeLock = null
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        releaseWakeLock()
        MicLock.held = false
        ScheduledAgentManager.running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "screenai_scheduled"
        private const val NOTIF_ID = 4107
    }
}
