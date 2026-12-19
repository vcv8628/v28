package com.screenai.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Read-aloud using Android's built-in text-to-speech (no permission needed). */
object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var doneCb: (() -> Unit)? = null
    /** True while text-to-speech is talking; the hands-free listener pauses on it so it never hears itself. */
    @Volatile var isSpeaking = false
        private set
    private val main = Handler(Looper.getMainLooper())

    private fun finished() {
        isSpeaking = false
        val cb = doneCb
        doneCb = null
        if (cb != null) main.post { cb() }
    }

    private fun say(text: String) {
        isSpeaking = true
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { isSpeaking = true }
            override fun onDone(utteranceId: String?) = finished()
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finished()
        })
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "screenai")
    }

    /** Speaks [text]; [onDone] runs (on the main thread) when speech ends or fails. */
    fun speak(context: Context, text: String, onDone: (() -> Unit)? = null) {
        if (com.screenai.assistant.control.ControlService.unattended) { onDone?.invoke(); return } // unattended runs stay silent
        val clean = text.take(3500)
        doneCb = onDone
        com.screenai.assistant.overlay.ArcTicker.text = "🔊 " + clean.replace(Regex("\\s+"), " ").take(140)
        val current = tts
        if (current != null && ready) {
            say(clean)
            return
        }
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready = true
                applyVoice()
                say(clean)
            } else {
                finished()
            }
        }
    }

    /**
     * English users get the best British (en-GB) male voice that is installed, lower and a touch quicker (pitch 0.92, rate 1.04)
     * to suit J.A.R.V.I.S. Other languages keep the phone's own voice. Offline voices are preferred.
     */
    private fun applyVoice() {
        val t = tts ?: return
        val device = Locale.getDefault()
        if (device.language != "en") {
            t.language = device
            return
        }
        try {
            val uk = t.voices.orEmpty().filter { it.locale.language == "en" && it.locale.country == "GB" }
            fun score(v: android.speech.tts.Voice): Int {
                val n = v.name.lowercase()
                var s = 0
                if (n.contains("en-gb-x-rjs-local") || n.contains("en-gb-x-gbd-local")) s += 20
                if (Regex("-(gbb|gbd|rjs)-|\\bmale\\b").containsMatchIn(n) && !n.contains("female")) s += 10
                if (!v.isNetworkConnectionRequired) s += 5
                if (v.quality >= android.speech.tts.Voice.QUALITY_HIGH) s += 2
                if (n.contains("female") || Regex("-(gba|gbc|gbf|gbg)-").containsMatchIn(n)) s -= 10
                return s
            }
            val best = uk.maxByOrNull { score(it) }
            // Locale.UK first: prefer an installed en-GB voice that works offline, then the best-scoring en-GB voice
            val offlineUk = uk.filter { it.locale == Locale.UK && !it.isNetworkConnectionRequired }.maxByOrNull { score(it) }
            val pick = offlineUk ?: best
            if (pick != null) t.voice = pick else t.language = Locale.UK
        } catch (e: Throwable) {
            t.language = Locale.UK
        }
        t.setPitch(0.92f)
        t.setSpeechRate(1.04f)
    }

    /** Starts the engine (without speaking) so its voice list can be read. */
    fun warmUp(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) { ready = true; applyVoice() }
        }
    }

    /** True when an en-GB voice is installed (used by Settings to offer the "Download UK Voice" button). */
    fun hasUkVoice(context: Context): Boolean {
        warmUp(context)
        if (!ready) return true // engine still starting: don't show the button yet
        return try {
            tts?.voices.orEmpty().any { it.locale.language == "en" && it.locale.country == "GB" }
        } catch (t: Throwable) {
            false
        }
    }

    fun stop() {
        isSpeaking = false
        doneCb = null
        try {
            tts?.stop()
        } catch (t: Throwable) {
        }
    }
}
