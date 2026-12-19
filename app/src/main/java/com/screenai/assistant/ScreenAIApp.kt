package com.screenai.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.launch
import java.util.Date

class ScreenAIApp : Application() {
    companion object {
        /**
         * The one local-model engine for the whole process. It is an `object`, so the loaded model stays in RAM while you move
         * between Settings, Chat, the overlay and the scheduler (nothing unloads it except an explicit Unload / mode change).
         */
        val engine: com.screenai.assistant.local.LocalEngine get() = com.screenai.assistant.local.LocalEngine
    }

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        runCatching { Themes.load(this) }
        runCatching { com.screenai.assistant.evolve.Evolution.load(this) }
        runCatching { Channels.ensure(this) }
        // the Qwen 3.5 4B slot no longer exists: forget its old file binding
        runCatching { Prefs.setLocalUri(this, "smart", "") }
        // models are opened in place now: drop any multi-GB copies that older versions left in private storage
        Thread { runCatching { com.screenai.assistant.local.StorageCleaner.purge(this) } }.start()
        runCatching { JarvisSoundboard.init(this) }
        runCatching { com.screenai.assistant.ai.NetState.start(this) }
        // status messages from the AI router (mode switches, model loads, network shifts): toast + speak
        val app = this
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main).launch {
            com.screenai.assistant.ai.AiRouter.events.collect { msg ->
                android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show()
                if (Prefs.speakLocal(app)) Speaker.speak(app, msg)
            }
        }
    }
}

object Channels {
    const val OVERLAY = "screenai_overlay"

    fun ensure(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(OVERLAY, "Floating assistant", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown only while the floating assistant is switched on"
            }
        )
    }
}

/** Saves the last crash to a file so the app can show it on the next launch (no computer needed). */
object CrashLogger {
    private const val FILE = "last_crash.txt"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun write(context: Context, error: Throwable) {
        runCatching {
            File(context.filesDir, FILE).writeText("${Date()}\n${Log.getStackTraceString(error)}")
        }
    }

    fun read(context: Context): String? =
        runCatching {
            File(context.filesDir, FILE).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
        }.getOrNull()

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}
