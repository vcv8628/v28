package com.screenai.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Speech to text through Android's built-in recogniser dialog: no microphone permission needed. */
object Voice {
    fun intent(context: Context): Intent {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak now")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        val lang = Prefs.voiceLang(context)
        if (lang.isNotEmpty()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        // offline: ask Android for its on-device recogniser
        if (!com.screenai.assistant.ai.NetState.online.value) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        return i
    }

    fun text(data: Intent?): String? =
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Silences the system "ding" that SpeechRecognizer plays when it opens the microphone. The system and notification
 * streams are muted right before startListening and put back 350 ms after the recogniser is ready (with a 1.5 s failsafe
 * so the phone can never stay muted). Under Do Not Disturb the mute can be refused; that is caught and ignored.
 */
object BeepMuter {
    private val main = Handler(Looper.getMainLooper())
    private var muted = false
    private var savedSystem = -1
    private var savedNotif = -1
    private var appCtx: Context? = null
    private val restoreRunnable = Runnable { restoreNow() }

    fun mute(context: Context) {
        appCtx = context.applicationContext
        main.removeCallbacks(restoreRunnable)
        if (!muted) {
            try {
                val am = appCtx!!.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                savedSystem = am.getStreamVolume(android.media.AudioManager.STREAM_SYSTEM)
                savedNotif = am.getStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION)
                am.adjustStreamVolume(android.media.AudioManager.STREAM_SYSTEM, android.media.AudioManager.ADJUST_MUTE, 0)
                am.adjustStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.ADJUST_MUTE, 0)
                muted = true
            } catch (t: Throwable) {
                muted = false
            }
        }
        main.postDelayed(restoreRunnable, 1500L) // failsafe
    }

    /** Call from onReadyForSpeech. */
    fun restoreSoon() {
        main.removeCallbacks(restoreRunnable)
        main.postDelayed(restoreRunnable, 350L)
    }

    fun restoreNow() {
        main.removeCallbacks(restoreRunnable)
        if (!muted) return
        muted = false
        try {
            val am = (appCtx ?: return).getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            am.adjustStreamVolume(android.media.AudioManager.STREAM_SYSTEM, android.media.AudioManager.ADJUST_UNMUTE, 0)
            am.adjustStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.ADJUST_UNMUTE, 0)
        } catch (t: Throwable) { }
    }
}

/** Carries spoken text from the floating voice screen back to the floating service. */
object VoiceBus {
    class Result(val purpose: String, val text: String)

    private val _events = MutableSharedFlow<Result>(extraBufferCapacity = 4)
    val events: SharedFlow<Result> = _events
    fun emit(r: Result) {
        _events.tryEmit(r)
    }
}

/** Returns a function that opens the speech dialog and passes the recognised text to [onText]. */
@Composable
fun rememberVoiceInput(onText: (String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        MicLock.held = false
        if (r.resultCode == Activity.RESULT_OK) Voice.text(r.data)?.let(onText)
    }
    return {
        try {
            MicLock.held = true
            launcher.launch(Voice.intent(ctx))
        } catch (e: Exception) {
            MicLock.held = false
            Toast.makeText(ctx, "Voice input isn't available on this phone.", Toast.LENGTH_LONG).show()
        }
    }
}

/** Invisible screen used by the floating assistant to listen to the user. */
class VoiceActivity : ComponentActivity() {
    private var purpose = "chat"
    private val autoStartHandler = Handler(Looper.getMainLooper())
    private var taskDialog: AlertDialog? = null
    private var pendingGoal: String? = null

    private val autoStartTask = Runnable {
        val goal = pendingGoal ?: return@Runnable
        val dialog = taskDialog
        if (dialog?.isShowing == true) {
            dialog.dismiss()
            startAgentGoal(goal)
        }
    }

    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val spoken = if (r.resultCode == Activity.RESULT_OK) Voice.text(r.data).orEmpty() else ""
        if (purpose == "agent") {
            if (spoken.isBlank()) {
                finish()
            } else {
                confirmAgentTask(spoken)
            }
        } else {
            VoiceBus.emit(VoiceBus.Result(purpose, spoken))
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MicLock.held = true
        purpose = intent.getStringExtra(EXTRA_PURPOSE) ?: "chat"
        try {
            launcher.launch(Voice.intent(this))
        } catch (e: Exception) {
            Toast.makeText(this, "Voice input isn't available on this phone.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    /** Gives the owner a short cancel/edit window before the spoken agent task is launched. */
    private fun confirmAgentTask(goal: String) {
        pendingGoal = goal
        val dialog = AlertDialog.Builder(this)
            .setTitle("Start this agent task?")
            .setMessage("$goal\n\nStarting automatically in 1.5 seconds.")
            .setPositiveButton("Start now") { _, _ -> startAgentGoal(goal) }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setNeutralButton("Edit") { _, _ ->
                startActivity(Intent(this, AgentActivity::class.java).putExtra(AgentActivity.EXTRA_GOAL, goal))
                finish()
            }
            .create()
        taskDialog = dialog
        dialog.setOnCancelListener { finish() }
        dialog.setOnDismissListener { autoStartHandler.removeCallbacks(autoStartTask) }
        dialog.setOnShowListener { autoStartHandler.postDelayed(autoStartTask, 1_500L) }
        dialog.show()
    }

    private fun startAgentGoal(goal: String) {
        autoStartHandler.removeCallbacks(autoStartTask)
        pendingGoal = null
        com.screenai.assistant.control.ControlService.start(this, goal)
        finish()
    }

    override fun onDestroy() {
        MicLock.held = false
        autoStartHandler.removeCallbacks(autoStartTask)
        taskDialog?.setOnCancelListener(null)
        taskDialog?.dismiss()
        taskDialog = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PURPOSE = "purpose"
    }
}

/** Invisible screen used by the floating chat to pick a file. */
class PickerActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            com.screenai.assistant.docs.AttachBus.emit(com.screenai.assistant.docs.AttachBus.Event.Cancelled)
            finish()
        } else {
            Thread {
                try {
                    val a = com.screenai.assistant.docs.Attachments.read(this, uri)
                    com.screenai.assistant.docs.AttachBus.emit(com.screenai.assistant.docs.AttachBus.Event.Added(a))
                } catch (t: Throwable) {
                    com.screenai.assistant.docs.AttachBus.emit(
                        com.screenai.assistant.docs.AttachBus.Event.Failed(t.message ?: "Couldn't read that file")
                    )
                }
                runOnUiThread { finish() }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            picker.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            finish()
        }
    }
}
