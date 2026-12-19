package com.screenai.assistant

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.RemoteViews
import android.widget.Toast
import com.screenai.assistant.overlay.FloatingService

/** Home-screen widget: one tap turns the floating assistant on or off. */
class StartWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context))
    }

    companion object {
        private fun views(context: Context): RemoteViews {
            val on = FloatingService.running.value
            val v = RemoteViews(context.packageName, R.layout.widget_start)
            v.setTextViewText(R.id.widget_title, "ProtoAI · Agent")
            v.setTextViewText(R.id.widget_sub, if (on) "Floating assistant is on" else "Start an agent task from your home screen")
            val voice = PendingIntent.getActivity(
                context, 78, Intent(context, QuickStartActivity::class.java).setAction(QuickStartActivity.ACTION_AGENT_VOICE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val macro = PendingIntent.getActivity(
                context, 79, Intent(context, QuickStartActivity::class.java).setAction(QuickStartActivity.ACTION_LAST_MACRO),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            v.setOnClickPendingIntent(R.id.widget_voice, voice)
            v.setOnClickPendingIntent(R.id.widget_macro, macro)
            return v
        }

        fun refresh(context: Context) {
            AssistantTile.refresh(context)
            try {
                val m = AppWidgetManager.getInstance(context)
                val ids = m.getAppWidgetIds(ComponentName(context, StartWidget::class.java))
                for (id in ids) m.updateAppWidget(id, views(context))
            } catch (_: Throwable) {
            }
        }
    }
}

/** Invisible hop used by the widget: toggles the floating assistant, or asks for the overlay permission first. */
class QuickStartActivity : Activity() {
    companion object {
        const val ACTION_AGENT_VOICE = "com.screenai.assistant.action.AGENT_VOICE"
        const val ACTION_LAST_MACRO = "com.screenai.assistant.action.LAST_AGENT_MACRO"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            when (intent?.action) {
                ACTION_AGENT_VOICE -> startActivity(Intent(this, VoiceActivity::class.java).putExtra(VoiceActivity.EXTRA_PURPOSE, "agent"))
                ACTION_LAST_MACRO -> {
                    val goal = Prefs.lastAgentMacro(this)
                    if (goal.isBlank()) {
                        Toast.makeText(this, "Save an Agent macro first.", Toast.LENGTH_LONG).show()
                        startActivity(Intent(this, AgentActivity::class.java))
                    } else com.screenai.assistant.control.ControlService.start(this, goal)
                }
                else -> if (FloatingService.running.value) {
                    FloatingService.stop(this)
                } else if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "Allow \"Display over other apps\" first.", Toast.LENGTH_LONG).show()
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else {
                    FloatingService.start(this)
                }
            }
        } catch (t: Throwable) {
            Toast.makeText(this, "Couldn't start: ${t.message}", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
