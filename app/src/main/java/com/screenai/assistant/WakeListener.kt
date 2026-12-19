package com.screenai.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.screenai.assistant.ai.NetState

/**
 * Hands-free "Hey Proto" listening. One lightweight SpeechRecognizer loop on the main thread:
 *  - restarts quietly after NO_MATCH / SPEECH_TIMEOUT (short delay, no toast, no dialog);
 *  - backs off after real errors;
 *  - pauses while the screen is off, while Speaker is talking (so it never hears itself), and while Live / the voice dialog hold the mic;
 *  - prefers the on-device recogniser when there is no internet.
 * Only text that starts with the wake word ("Hey Proto", "Proto") is acted on. Everything else is ignored and discarded.
 */
class WakeListener(
    private val context: Context,
    private val onCommand: (String) -> Unit,
    private val onWake: () -> Unit,
    /** Jarvis mode: every utterance is a command, no wake word needed. */
    private val alwaysListen: Boolean = false
) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var listening = false
    private var failures = 0
    private var armedUntil = 0L
    @Volatile private var lastCallback = 0L
    private var listenStarted = 0L
    @Volatile private var paused = false
    /** True when the last accepted phrase began with "Jarvis" (so the service can start Jarvis mode instead of a one-off command). */
    @Volatile var lastWasJarvis = false
        private set

    val isRunning: Boolean get() = running

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(): Boolean {
        if (running) return true
        if (!hasPermission() || !SpeechRecognizer.isRecognitionAvailable(context)) return false
        running = true
        failures = 0
        main.post(cycle)
        main.postDelayed(watch, 400)
        return true
    }

    /** Closes the microphone completely (recogniser destroyed). Used before any clip or speech. */
    fun pause() {
        paused = true
        main.removeCallbacks(cycle)
        destroy()
    }

    /** Reopens the microphone. The caller waits 350 ms after the audio ends before calling this. */
    fun resume() {
        if (!running) return
        paused = false
        main.removeCallbacks(cycle)
        main.post(cycle)
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        destroy()
    }

    private fun destroy() {
        listening = false
        BeepMuter.restoreNow()
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (t: Throwable) {
        }
        recognizer = null
    }

    private fun later(ms: Long) {
        if (running) main.postDelayed(cycle, ms)
    }

    private fun interactive(): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    /** Cancels an active listen the moment TTS starts or another screen takes the microphone. */
    private val watch = object : Runnable {
        override fun run() {
            if (!running) return
            // watchdog: Android sometimes stalls without any callback. After 6 s of silence from the recogniser, rebuild it.
            if (listening && listenStarted > 0 && System.currentTimeMillis() - maxOf(lastCallback, listenStarted) > 6000L) {
                destroy()
                later(300)
            } else if (listening && (paused || Speaker.isSpeaking || JarvisSoundboard.isPlaying || MicLock.held || !interactive())) {
                destroy()
                later(600)
            }
            main.postDelayed(this, 350)
        }
    }

    private val cycle = Runnable {
        if (!running) return@Runnable
        if (listening) return@Runnable
        if (paused || Speaker.isSpeaking || JarvisSoundboard.isPlaying || MicLock.held || !interactive()) {
            // 300 ms poll: listening resumes about 300 ms after the spoken reply ends
            later(if (interactive()) 300 else 3000)
            return@Runnable
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { it.setRecognitionListener(listener) }
            }
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (!NetState.online.value) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            val lang = Prefs.voiceLang(context)
            if (lang.isNotBlank()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            listening = true
            listenStarted = System.currentTimeMillis()
            lastCallback = 0L
            BeepMuter.mute(context)
            recognizer?.startListening(i)
        } catch (t: Throwable) {
            destroy()
            failures++
            later((failures * 2000L).coerceAtMost(10_000L))
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { lastCallback = System.currentTimeMillis(); BeepMuter.restoreSoon() }
        override fun onBeginningOfSpeech() { lastCallback = System.currentTimeMillis() }
        override fun onRmsChanged(rmsdB: Float) { lastCallback = System.currentTimeMillis() }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onError(error: Int) {
            listening = false
            BeepMuter.restoreNow()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> later(250)   // silence: restart without any noise
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { destroy(); later(1500) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> { running = false; destroy() }
                else -> {
                    destroy()
                    failures++
                    later((failures * 2000L).coerceAtMost(10_000L))
                }
            }
        }

        override fun onResults(results: Bundle?) {
            listening = false
            BeepMuter.restoreNow()
            failures = 0
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            handle(text)
            later(300)
        }
    }

    private fun handle(text: String) {
        if (text.isBlank() || paused) return
        lastWasJarvis = Regex("(?i)^(?:(?:hey|hi|ok|okay|hello)\\s+)?jarvis\\b").containsMatchIn(text.trim()) || VoiceRouting.isCheckIn(text)
        if (alwaysListen) { onCommand(text); return }
        val (woke, rest) = VoiceRouting.stripWake(text)
        val armed = System.currentTimeMillis() < armedUntil
        when {
            woke && rest.isNotBlank() -> { armedUntil = 0; onCommand(rest) }
            woke -> { armedUntil = System.currentTimeMillis() + 12_000; onWake() }
            armed -> { armedUntil = 0; onCommand(text) }
        }
    }
}
