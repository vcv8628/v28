package com.screenai.assistant.sched

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Fires when the exact alarm goes off (and re-arms the alarm after a reboot, an app update, a clock change, or when the
 * "Alarms & reminders" permission is granted). On fire it immediately re-arms the next alarm and starts the foreground
 * service, so a failed run can never stop a recurring schedule.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ScheduledAgentManager.ACTION_FIRE -> {
                val c = ScheduledAgentManager.load(context)
                if (!c.enabled) return
                ScheduledAgentManager.onFired(context)
                if (ScheduledAgentManager.running) return
                try {
                    ContextCompat.startForegroundService(context, Intent(context, ScheduledRunService::class.java))
                } catch (t: Throwable) {
                    ScheduledAgentManager.setLastReport(context, "Couldn't start the run: ${t.message}")
                }
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> ScheduledAgentManager.schedule(context)
        }
    }
}
