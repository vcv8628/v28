package com.screenai.assistant.sched

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.screenai.assistant.Prefs
import com.screenai.assistant.R
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Structured log of scheduled runs (last 20), kept in Prefs and shown in the Scheduled Agent card's "Last Run Log" drawer. */
object RunLog {
    private const val KEY = "sched_runlog"
    private const val MAX = 20

    class Entry(
        val time: Long,
        val task: String,
        /** SUCCESS, TIMEOUT or ERROR */
        val status: String,
        val durationMs: Long,
        val appsClosed: List<String>,
        val dataStatus: String,
        val summary: String
    )

    fun add(ctx: Context, e: Entry) {
        val arr = try { JSONArray(Prefs.getText(ctx, KEY, "[]")) } catch (t: Throwable) { JSONArray() }
        val out = JSONArray()
        out.put(
            JSONObject().put("t", e.time).put("task", e.task).put("status", e.status).put("ms", e.durationMs)
                .put("apps", JSONArray(e.appsClosed)).put("data", e.dataStatus).put("summary", e.summary.take(400))
        )
        for (i in 0 until minOf(arr.length(), MAX - 1)) out.put(arr.get(i))
        Prefs.putText(ctx, KEY, out.toString())
    }

    fun all(ctx: Context): List<Entry> {
        val arr = try { JSONArray(Prefs.getText(ctx, KEY, "[]")) } catch (t: Throwable) { return emptyList() }
        val list = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val apps = ArrayList<String>()
            o.optJSONArray("apps")?.let { a -> for (j in 0 until a.length()) apps.add(a.optString(j)) }
            list.add(Entry(o.optLong("t"), o.optString("task"), o.optString("status"), o.optLong("ms"), apps, o.optString("data"), o.optString("summary")))
        }
        return list
    }

    fun clear(ctx: Context) = Prefs.putText(ctx, KEY, "[]")

    fun describe(e: Entry): String {
        val whenText = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(e.time))
        val secs = e.durationMs / 1000
        val apps = if (e.appsClosed.isEmpty()) "none" else e.appsClosed.joinToString(", ")
        return "$whenText  •  ${e.status}  •  ${secs}s\nTask: ${e.task.take(80)}\nApps closed: $apps  •  Data: ${e.dataStatus}\n${e.summary}"
    }
}

/** High-priority local warnings from unattended runs (for example "mobile data is still on"). */
object RunAlerts {
    private const val CHANNEL = "screenai_alerts"

    fun warn(ctx: Context, title: String, text: String) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "ProtoAI alerts", NotificationManager.IMPORTANCE_HIGH))
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                android.os.Build.VERSION.SDK_INT >= 33
            ) return
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .build()
            nm.notify(4108, n)
        } catch (t: Throwable) {
        }
    }
}
