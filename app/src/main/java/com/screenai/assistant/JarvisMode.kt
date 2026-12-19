package com.screenai.assistant

import android.content.Context
import com.screenai.assistant.ai.AiRouter
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.control.ScreenContextCache
import com.screenai.assistant.ai.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** What Jarvis mode is doing right now (drives the floating orb). */
enum class JarvisState(val glyph: String, val label: String) {
    /** Idle: Jarvis mode is off and the microphone is closed. */
    OFF("✦", ""),
    LISTENING("🎙", "Listening"),
    THINKING("💭", "Thinking"),
    ACTING("⚙", "Acting"),
    SPEAKING("🔊", "Speaking")
}

/** Turns a model answer into something TTS reads naturally: no markdown, code blocks, links or bullets, at most two sentences. */
object SpeechText {
    fun clean(raw: String, maxChars: Int = 320): String {
        var t = raw
        t = t.replace(Regex("```[\\s\\S]*?```"), " ")
        t = t.replace(Regex("`([^`]*)`"), "$1")
        t = t.replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        t = t.replace(Regex("https?://\\S+"), " ")
        t = t.replace(Regex("(?m)^\\s*(#{1,6}|>|[-*•]|\\d+[.)])\\s+"), "")
        t = t.replace(Regex("[*_#~|>]+"), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        if (t.length <= maxChars) return t
        val cut = t.take(maxChars)
        val end = cut.lastIndexOfAny(charArrayOf('.', '!', '?'))
        return if (end > 40) cut.substring(0, end + 1) else cut.trimEnd() + "."
    }
}

/**
 * "Jarvis mode": continuous hands-free conversation that also drives the phone.
 *
 * Strict half-duplex state machine: IDLE(off) -> LISTENING -> THINKING -> ACTING -> SPEAKING -> LISTENING.
 * Every sound (a voice clip or a spoken reply) goes through [output], which, under a mutex and in order:
 *   1. closes the microphone completely BEFORE any sound,
 *   2. plays the clip / speaks and waits until it has really finished,
 *   3. waits 450 ms, and only then reopens the microphone (once nothing else is queued).
 * So Jarvis can never hear himself. Jarvis speaks only: the start-up clip, an acknowledge clip when a task begins, the complete or
 * error clip when it ends, an input-needed clip when you must decide, and direct answers to your questions. No status chatter.
 * Runs inside the floating service, which is the foreground service that is allowed to use the microphone.
 */
class JarvisMode(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val onState: (JarvisState) -> Unit
) {
    private var listener: WakeListener? = null
    private var audioScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioMutex = Mutex()
    private val pending = AtomicInteger(0)
    private var tickJob: Job? = null
    private var work: Job? = null
    private var watch: Job? = null
    @Volatile private var thinking = false
    private var shown = JarvisState.OFF
    private val history = ArrayList<String>()
    private val interrupts = ArrayDeque<Long>()

    val active: Boolean get() = listener?.isRunning == true

    companion object {
        /** True while a Jarvis session owns the microphone (the agent then lets Jarvis voice its questions). */
        @Volatile var live: Boolean = false
    }

    fun start(): Boolean {
        if (active) return true
        JarvisSoundboard.init(ctx)
        audioScope.cancel()
        audioScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val l = WakeListener(ctx, onCommand = { handle(it) }, onWake = {}, alwaysListen = true)
        listener = l
        if (!l.start()) {
            listener = null
            return false
        }
        tickJob?.cancel()
        tickJob = scope.launch {
            while (true) {
                refresh()
                delay(250L)
            }
        }
        live = true
        cue(JarvisSoundboard.Category.SESSION_START)
        if (JarvisSoundboard.resourcesCritical(ctx)) cue(JarvisSoundboard.Category.RESOURCE)
        return true
    }

    /** Turns Jarvis off quietly and releases the microphone. */
    fun stop() {
        live = false
        work?.cancel(); watch?.cancel(); tickJob?.cancel()
        work = null; watch = null; tickJob = null
        audioScope.cancel()
        JarvisSoundboard.stop()
        Speaker.stop()
        listener?.stop()
        listener = null
        thinking = false
        pending.set(0)
        shown = JarvisState.OFF
        onState(JarvisState.OFF)
    }

    /** Feeds a command that was heard before Jarvis started (for example "Jarvis, what time is it"). */
    fun submit(text: String) = handle(text)

    /** Barge-in: silence everything, abort the phone task, and listen again. Repeated rapid taps earn a polite warning. */
    fun interrupt() {
        val now = System.currentTimeMillis()
        interrupts.addLast(now)
        while (interrupts.isNotEmpty() && now - interrupts.first() > 5000L) interrupts.removeFirst()
        val spam = interrupts.size >= 3
        if (spam) interrupts.clear()
        audioScope.coroutineContext[Job]?.children?.forEach { it.cancel() }
        JarvisSoundboard.stop()
        Speaker.stop()
        work?.cancel()
        watch?.cancel()
        thinking = false
        ControlService.instance?.stopAgent()
        if (spam) cue(JarvisSoundboard.Category.SPAM)
    }

    // ------------------------------------------------------------------ half-duplex output
    private fun output(block: suspend () -> Unit): Job {
        pending.incrementAndGet()
        return audioScope.launch {
            try {
                audioMutex.withLock {
                    listener?.pause() // the recogniser is closed before any sound
                    refresh()
                    block()
                }
            } finally {
                withContext(NonCancellable) {
                    delay(450L) // tail of the audio, then the microphone may open again
                    if (pending.decrementAndGet() <= 0) {
                        pending.set(0)
                        listener?.resume()
                    }
                    refresh()
                }
            }
        }
    }

    private suspend fun speakAwait(text: String) {
        if (text.isBlank()) return
        withTimeoutOrNull(45_000L) {
            suspendCancellableCoroutine<Unit> { cont ->
                Speaker.speak(ctx, text) { if (cont.isActive) cont.resume(Unit) }
                cont.invokeOnCancellation { Speaker.stop() }
            }
        }
        Speaker.stop()
    }

    private val CUE_LINES = mapOf(
        JarvisSoundboard.Category.SESSION_START to listOf("At your service.", "Online and listening."),
        JarvisSoundboard.Category.ACKNOWLEDGE to listOf("Right away, sir.", "On it.", "Consider it done, sir.", "Certainly, sir."),
        JarvisSoundboard.Category.COMPLETE to listOf("Done, sir.", "All finished, sir.", "That's taken care of."),
        JarvisSoundboard.Category.ERROR to listOf("That one didn't come off.", "Something went awry with that."),
        JarvisSoundboard.Category.INPUT to listOf("I need your decision on this, sir.", "Your call, sir. Shall I continue?"),
        JarvisSoundboard.Category.RESOURCE to listOf("System resources are running low, sir."),
        JarvisSoundboard.Category.SPAM to listOf("Patience, sir. I heard you the first time.")
    )

    /**
     * System events. By default Jarvis says them live with the British TTS voice (no repeated MP3s). The bundled clips only play
     * when "Use the bundled Jarvis clips" is switched on in Settings.
     */
    private fun cue(cat: JarvisSoundboard.Category) {
        if (Prefs.getText(ctx, "jarvis_clips", "0") == "1") output { JarvisSoundboard.playAndAwait(cat) }
        else say((CUE_LINES[cat] ?: listOf("Sir.")).random())
    }

    private fun say(text: String) {
        val t = SpeechText.clean(text)
        output { speakAwait(t) }
    }

    private fun refresh() {
        val s = when {
            pending.get() > 0 || JarvisSoundboard.isPlaying || Speaker.isSpeaking -> JarvisState.SPEAKING
            thinking -> JarvisState.THINKING
            ControlService.running.value -> JarvisState.ACTING
            else -> JarvisState.LISTENING
        }
        if (s != shown && listener != null) {
            shown = s
            onState(s)
        }
    }

    // ------------------------------------------------------------------ commands
    private val STOP = Regex("^(?:jarvis[, ]+)?(stop|cancel|abort|never ?mind|be quiet|quiet|shut up|enough)\\b.*$")
    private val OFF = Regex("^(?:jarvis[, ]+)?(exit|end|turn off|stop|disable|quit)\\s+jarvis(\\s+mode)?$|^jarvis\\s+(off|exit|shut down|sleep)$")
    private val PREFIX = Regex("(?i)^(?:hey\\s+|ok\\s+|okay\\s+)?jarvis[, ]*")
    private val YES = Regex("^(yes|yeah|yep|sure|allow|go ahead|do it|proceed|confirm|okay|ok)\\b.*")
    private val NO = Regex("^(no|nope|skip|don't|do not|deny|negative)\\b.*")

    private fun handle(raw: String) {
        if (pending.get() > 0) return // never act on anything heard while audio is queued or playing
        com.screenai.assistant.overlay.ArcTicker.text = "🎙 " + raw.trim().take(140)
        val low0 = raw.lowercase().trim().trimEnd('.', '!', '?')
        val low = low0.replace(PREFIX, "").trim()
        if (VoiceRouting.isCheckIn(low0)) {
            // already awake: a clip from the voice pack, or a dry line from the butler
            val lines = listOf("At your service, sir. Though I was enjoying the quiet.", "Online and listening, sir.", "Always, sir. It's rather the whole job.", "Present and attentive, sir.")
            say(lines.random())
            return
        }
        if (low.isEmpty()) return
        if (OFF.containsMatchIn(low0)) { stop(); return }
        // silence, background noise or a stray syllable: say nothing and keep listening (stop / yes / no still count)
        if (low.split(Regex("\\s+")).size < 2 && !STOP.containsMatchIn(low) && !YES.containsMatchIn(low) && !NO.containsMatchIn(low)) return
        if (ControlService.confirming.value) {
            if (YES.containsMatchIn(low)) { ControlService.instance?.answerConfirm(true); return }
            if (NO.containsMatchIn(low)) { ControlService.instance?.answerConfirm(false); return }
        }
        if (STOP.containsMatchIn(low0.removePrefix("hey "))) { interrupt(); return }
        val spoken = raw.replace(PREFIX, "").trim()
        AiRouter.handleCommand(ctx, spoken)?.let { say(it); return }
        VoiceRouting.handleModeCommand(ctx, spoken)?.let { say(it); return }

        work?.cancel(); watch?.cancel()
        when (VoiceRouting.intent(ctx, spoken)) {
            VoiceRouting.Intent.SCHEDULE_TASK -> scheduleByVoice(spoken)
            VoiceRouting.Intent.EXECUTE_NOW -> act(spoken)
            VoiceRouting.Intent.CONVERSE_OR_INSPECT -> chat(spoken)
        }
    }

    /** Mode A: "Schedule a task at 9 AM to ..." becomes a real exact alarm, and Jarvis confirms it aloud. */
    private fun scheduleByVoice(text: String) {
        thinking = true
        refresh()
        work = scope.launch {
            try {
                val spec = VoiceRouting.extractSchedule(ctx, text)
                thinking = false
                if (spec == null) {
                    say("I didn't catch a time. Try: schedule a task at 9 AM to open the weather app.")
                    return@launch
                }
                val armed = com.screenai.assistant.sched.ScheduledAgentManager.armFromVoice(
                    ctx, spec.taskPrompt, spec.hour, spec.minute, spec.repeatMode, spec.requireData, spec.closeApp, spec.lockAfter, spec.targetPackage
                )
                val h12 = if (spec.hour % 12 == 0) 12 else spec.hour % 12
                val whenText = "%d:%02d %s".format(h12, spec.minute, if (spec.hour < 12) "AM" else "PM")
                val rep = when (spec.repeatMode) { "DAILY" -> ", every day"; "WEEKDAYS" -> ", on weekdays"; else -> "" }
                val extras = ArrayList<String>()
                if (spec.requireData) extras.add("mobile data management")
                if (spec.lockAfter) extras.add("locking your phone afterward")
                val inc = if (extras.isEmpty()) "" else ", including " + extras.joinToString(" and ")
                if (armed) say("Consider it done. I've scheduled that task for $whenText$rep$inc.")
                else say("Saved for $whenText, but Android needs Alarms and reminders allowed for ProtoAI before the alarm can fire.")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                thinking = false
                cue(JarvisSoundboard.Category.ERROR)
            } finally {
                thinking = false
            }
        }
    }

    private fun act(goal: String) {
        val svc = ControlService.instance
        if (svc == null) {
            cue(JarvisSoundboard.Category.ERROR)
            return
        }
        if (JarvisSoundboard.resourcesCritical(ctx)) cue(JarvisSoundboard.Category.RESOURCE)
        cue(JarvisSoundboard.Category.ACKNOWLEDGE)
        ControlService.start(ctx, goal, VoiceRouting.needsHome(goal))
        watch = scope.launch {
            var started = false
            repeat(40) { if (!started) { delay(100L); started = ControlService.running.value } }
            if (!started) {
                cue(JarvisSoundboard.Category.ERROR)
                return@launch
            }
            var asked = false
            while (ControlService.running.value) {
                delay(500L)
                // no mid-task narration: the only thing Jarvis says is a request for your decision
                if (ControlService.confirming.value) {
                    if (!asked) {
                        asked = true
                        if (ControlService.confirmingSensitive) {
                            if (Prefs.voicePermission(ctx)) say("Should I complete this payment, deletion or change? Say yes or no.")
                        } else cue(JarvisSoundboard.Category.INPUT)
                    }
                } else {
                    asked = false
                }
            }
            val result = ControlService.message.value
            val failed = Regex("(?i)^(stopped|couldn't|can't|cannot|failed|blocked|refus|error)|didn't allow|not allowed|couldn't|unable").containsMatchIn(result.trim())
            cue(if (failed) JarvisSoundboard.Category.ERROR else JarvisSoundboard.Category.COMPLETE)
        }
    }

    private fun chat(text: String) {
        thinking = true
        refresh()
        work = scope.launch {
            try {
                var screen = ""
                if (text.contains("screen", true) || text.contains("on my display", true)) {
                    ControlService.instance?.let { s -> runCatching { ScreenContextCache.put(s.readScreen(120)) } }
                    screen = ScreenContextCache.get()
                }
                val context = history.takeLast(6).joinToString("\n")
                val prompt = (if (context.isBlank()) "" else "Conversation so far:\n$context\n\n") +
                    (if (screen.isBlank()) "" else "What is on the phone screen right now:\n$screen\n\n") + "User: $text"
                val system = Prompts.JARVIS_SYSTEM
                val r = AiRouter.client(ctx, AiRouter.Origin.GENERAL).generate(
                    prompt = prompt, system = system, maxOutputTokens = 160,
                    localSystem = system, localMaxTokens = 110, localTemp = 0.5f
                )
                thinking = false
                r.onSuccess {
                    val reply = SpeechText.clean(it)
                    history.add("User: $text"); history.add("Jarvis: $reply")
                    while (history.size > 12) history.removeAt(0)
                    say(reply)
                }.onFailure {
                    cue(JarvisSoundboard.Category.ERROR)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                cue(JarvisSoundboard.Category.ERROR)
            } finally {
                thinking = false
            }
        }
    }
}
