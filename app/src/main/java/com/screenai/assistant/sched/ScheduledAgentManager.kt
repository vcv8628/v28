package com.screenai.assistant.sched

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.screenai.assistant.Prefs
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Exact-alarm scheduler for the unattended agent. Nothing runs between alarms: no service, no model in RAM, no mobile data.
 * Uses AlarmManager.setExactAndAllowWhileIdle(), which needs the "Alarms & reminders" permission on Android 14.
 */
object ScheduledAgentManager {
    const val ACTION_FIRE = "com.screenai.assistant.action.SCHEDULED_FIRE"
    const val DEFAULT_PACKAGE = "com.anthropic.claude"
    private const val REQUEST_CODE = 4107

    @Volatile var running = false

    /** Bumped whenever the schedule is changed from outside the card (for example by voice), so the card reloads. */
    val changed = MutableStateFlow(0)
    fun notifyChanged() { changed.value = changed.value + 1 }

    class Config(
        val enabled: Boolean,
        /** What to do. In "agent" mode any instruction ("Open YouTube and tap ..."); in "type" mode the text typed into the target app. */
        val prompt: String,
        /** Optional target app package. Blank = none (the agent finds the app itself). */
        val pkg: String,
        /** "agent" = run [prompt] as an instruction through the Agent (universal); "type" = open [pkg], type [prompt], press Send. */
        val kind: String,
        /** "daily" = every day at hour:minute, "interval" = every [intervalHours] hours. */
        val mode: String,
        val hour: Int,
        val minute: Int,
        val intervalHours: Int,
        val maxWaitMin: Int,
        val unlock: Boolean,
        val toggleData: Boolean,
        val lockAtEnd: Boolean,
        val loadAi: Boolean,
        /** Step 5: close the app(s) the task opened (swipe them out of Recents). */
        val closeApp: Boolean = true,
        /** App the task is about (set by voice scheduling): launched straight away with getLaunchIntentForPackage so no steps are wasted in the launcher. */
        val target: String = ""
    )

    fun load(ctx: Context): Config = Config(
        enabled = Prefs.getText(ctx, "sched_enabled", "0") == "1",
        prompt = Prefs.getText(ctx, "sched_prompt", ""),
        pkg = Prefs.getText(ctx, "sched_pkg", DEFAULT_PACKAGE).trim(),
        kind = Prefs.getText(ctx, "sched_kind", "agent"),
        mode = Prefs.getText(ctx, "sched_mode", "daily"),
        hour = Prefs.getText(ctx, "sched_hour", "7").toIntOrNull()?.coerceIn(0, 23) ?: 7,
        minute = Prefs.getText(ctx, "sched_minute", "0").toIntOrNull()?.coerceIn(0, 59) ?: 0,
        intervalHours = Prefs.getText(ctx, "sched_interval", "4").toIntOrNull()?.coerceIn(1, 48) ?: 4,
        maxWaitMin = Prefs.getText(ctx, "sched_maxwait", "5").toIntOrNull()?.coerceIn(1, 30) ?: 5,
        unlock = Prefs.getText(ctx, "sched_unlock", "1") == "1",
        toggleData = Prefs.getText(ctx, "sched_data", "1") == "1",
        lockAtEnd = Prefs.getText(ctx, "sched_lock", "1") == "1",
        loadAi = Prefs.getText(ctx, "sched_loadai", "1") == "1",
        closeApp = Prefs.getText(ctx, "sched_closeapp", "1") == "1",
        target = Prefs.getText(ctx, "sched_target", "").trim()
    )

    fun save(ctx: Context, c: Config) {
        Prefs.putText(ctx, "sched_enabled", if (c.enabled) "1" else "0")
        Prefs.putText(ctx, "sched_prompt", c.prompt)
        Prefs.putText(ctx, "sched_pkg", c.pkg)
        Prefs.putText(ctx, "sched_kind", c.kind)
        Prefs.putText(ctx, "sched_mode", c.mode)
        Prefs.putText(ctx, "sched_hour", c.hour.toString())
        Prefs.putText(ctx, "sched_minute", c.minute.toString())
        Prefs.putText(ctx, "sched_interval", c.intervalHours.toString())
        Prefs.putText(ctx, "sched_maxwait", c.maxWaitMin.toString())
        Prefs.putText(ctx, "sched_unlock", if (c.unlock) "1" else "0")
        Prefs.putText(ctx, "sched_data", if (c.toggleData) "1" else "0")
        Prefs.putText(ctx, "sched_lock", if (c.lockAtEnd) "1" else "0")
        Prefs.putText(ctx, "sched_loadai", if (c.loadAi) "1" else "0")
        Prefs.putText(ctx, "sched_closeapp", if (c.closeApp) "1" else "0")
        Prefs.putText(ctx, "sched_target", c.target)
    }

    fun lastReport(ctx: Context): String = Prefs.getText(ctx, "sched_last", "No run yet.")
    fun setLastReport(ctx: Context, text: String) = Prefs.putText(ctx, "sched_last", text)

    fun canScheduleExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
    }

    /** Opens Settings > Alarms & reminders for this app (Android 12+). */
    fun exactAlarmSettingsIntent(ctx: Context): Intent =
        if (Build.VERSION.SDK_INT >= 31)
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        else Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun nextTrigger(c: Config, from: Long = System.currentTimeMillis()): Long {
        if (c.mode == "interval") return from + c.intervalHours * 3_600_000L
        val cal = Calendar.getInstance().apply {
            timeInMillis = from
            set(Calendar.HOUR_OF_DAY, c.hour)
            set(Calendar.MINUTE, c.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= from + 1000L) cal.add(Calendar.DAY_OF_YEAR, 1)
        if (c.mode == "weekdays") {
            while (cal.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun pending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, REQUEST_CODE,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    /** Sets the next exact alarm. Returns false when disabled, or when the "Alarms & reminders" permission is missing. */
    fun schedule(ctx: Context, from: Long = System.currentTimeMillis()): Boolean {
        val c = load(ctx)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (!c.enabled) {
            am.cancel(pending(ctx))
            Prefs.putText(ctx, "sched_next", "0")
            return false
        }
        if (!canScheduleExact(ctx)) return false
        val at = nextTrigger(c, from)
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx))
        Prefs.putText(ctx, "sched_next", at.toString())
        return true
    }

    /** Called when an alarm fires: a "once" task disables itself, everything else re-arms the next alarm. */
    fun onFired(ctx: Context) {
        if (load(ctx).mode == "once") {
            Prefs.putText(ctx, "sched_enabled", "0")
            cancel(ctx)
            notifyChanged()
        } else {
            schedule(ctx)
        }
    }

    /**
     * Creates and arms a schedule from a spoken request. [repeatMode] is ONCE, DAILY or WEEKDAYS.
     * Returns false when Android's "Alarms & reminders" permission is missing (the task is still saved).
     */
    fun armFromVoice(
        ctx: Context, taskPrompt: String, hour: Int, minute: Int, repeatMode: String,
        requireData: Boolean, closeApp: Boolean, lockAfter: Boolean, targetPackage: String = ""
    ): Boolean {
        val old = load(ctx)
        save(
            ctx,
            Config(
                enabled = true, prompt = taskPrompt, pkg = "", kind = "agent",
                mode = when (repeatMode.uppercase()) { "ONCE" -> "once"; "WEEKDAYS" -> "weekdays"; else -> "daily" },
                hour = hour.coerceIn(0, 23), minute = minute.coerceIn(0, 59), intervalHours = old.intervalHours,
                maxWaitMin = old.maxWaitMin, unlock = old.unlock, toggleData = requireData, lockAtEnd = lockAfter,
                loadAi = old.loadAi, closeApp = closeApp, target = targetPackage
            )
        )
        val ok = schedule(ctx)
        notifyChanged()
        return ok
    }

    fun cancel(ctx: Context) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(ctx))
        Prefs.putText(ctx, "sched_next", "0")
    }

    fun nextText(ctx: Context): String {
        val at = Prefs.getText(ctx, "sched_next", "0").toLongOrNull() ?: 0L
        if (at <= 0L || !load(ctx).enabled) return "Not scheduled."
        return "Next run: " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))
    }
}
