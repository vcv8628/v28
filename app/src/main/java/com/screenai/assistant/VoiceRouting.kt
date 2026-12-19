package com.screenai.assistant

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlinx.coroutines.flow.SharedFlow

/** Set while another part of the app is using the microphone (Live, the voice dialog), so the wake listener stays out of the way. */
object MicLock {
    @Volatile var held = false
}

/** Tells the floating service when the hands-free toggle changed in Settings or the sidebar. */
object WakeBus {
    private val _changed = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val changed: SharedFlow<Unit> = _changed
    fun notifyChanged() {
        _changed.tryEmit(Unit)
    }
}

/**
 * One voice front door: action phrases go to the Agent (screen control), questions and chat go to the AI answer flow.
 * "switch to agent mode" / "switch to chat mode" force one side; "switch to auto mode" returns to automatic.
 */
object VoiceRouting {
    enum class Kind { AGENT, CHAT }

    private val ACTION = Regex(
        "^(?:(?:please|can you|could you|would you|will you|just)\\s+)*(open|launch|tap|click|press|scroll|swipe|turn on|turn off|switch on|switch off|go back|go home|go to home|type|send|search for|search|enable|disable|toggle|call|text|message|play|close|set|mute|unmute|increase|decrease|raise|lower|select|install|uninstall|download)\\b"
    )
    private val CHAT = Regex("^(what|who|why|how|when|where|which|explain|summari[sz]e|tell me|write|define|translate|solve|is|are|do|does|can you tell|describe|read|give me|help me understand)\\b")
    private val DEVICE_NOUNS = Regex("\\b(wi-?fi|bluetooth|mobile data|flashlight|torch|volume|brightness|airplane|hotspot|location)\\b")

    fun mode(context: Context): String = Prefs.getText(context, "voice_mode", "auto")

    fun handleModeCommand(context: Context, raw: String): String? {
        val t = raw.lowercase().replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ").trim()
        return when {
            t.contains("switch to agent mode") || t.contains("agent mode on") || t == "agent mode" -> {
                Prefs.putText(context, "voice_mode", "agent"); "Agent mode. Everything you say now controls the phone."
            }
            t.contains("switch to chat mode") || t.contains("chat mode on") || t == "chat mode" -> {
                Prefs.putText(context, "voice_mode", "chat"); "Chat mode. Everything you say now gets an answer."
            }
            t.contains("switch to auto mode") || t.contains("voice auto mode") || t.contains("automatic voice mode") -> {
                Prefs.putText(context, "voice_mode", "auto"); "Voice is automatic again. I'll tell actions and questions apart."
            }
            else -> null
        }
    }

    fun classify(context: Context, raw: String): Kind {
        when (mode(context)) {
            "agent" -> return Kind.AGENT
            "chat" -> return Kind.CHAT
        }
        val t = raw.lowercase().trim().trimEnd('.', '!', '?')
        if (CHAT.containsMatchIn(t) && !ACTION.containsMatchIn(t)) return Kind.CHAT
        if (ACTION.containsMatchIn(t)) return Kind.AGENT
        if (DEVICE_NOUNS.containsMatchIn(t) && !CHAT.containsMatchIn(t)) return Kind.AGENT
        return Kind.CHAT
    }

    /** Whether the agent should press Home first. Commands that act on the current screen shouldn't. */
    fun needsHome(raw: String): Boolean {
        val t = raw.lowercase().trim()
        return Regex("^(?:(?:please|can you|could you)\\s+)*(open|launch|search|send|message|text|call|play|install|download|set)\\b").containsMatchIn(t)
    }

    private val WAKE = Regex("^(?:(?:hey|hi|ok|okay|hello)\\s+)?(?:jarvis|proto\\s?ai|proto|pro to|prototype)\\b[\\s,.!:-]*(.*)$", RegexOption.DOT_MATCHES_ALL)

    /** "Jarvis", "Hey Jarvis", "Jarvis wake up", "wake yourself up", "Jarvis turn on yourself", "Jarvis are you listening", "are you there Jarvis". */
    private val CHECK_IN = Regex(
        "^(?:(?:hey|hi|ok|okay|hello)\\s+)?(?:jarvis[\\s,.!:-]*(?:wake\\s*up|wake\\s+yourself\\s+up|turn\\s+(?:on\\s+)?yourself\\s*(?:on)?|turn\\s+yourself\\s+on|are\\s+you\\s+(?:listening|there|awake|up)|you\\s+there|come\\s+online|online)?" +
            "|wake\\s+(?:yourself\\s+)?up(?:\\s+jarvis)?|are\\s+you\\s+there[\\s,]+jarvis|are\\s+you\\s+listening[\\s,]+jarvis)[\\s,.!?:-]*$")

    fun isCheckIn(raw: String): Boolean = CHECK_IN.containsMatchIn(raw.trim().lowercase())

    // ------------------------------------------------------------------ live intent routing
    /** The three live modes: A schedule it, B do it now on the screen, C answer or read the screen. */
    enum class Intent { SCHEDULE_TASK, EXECUTE_NOW, CONVERSE_OR_INSPECT }

    class ScheduleSpec(
        val taskPrompt: String, val hour: Int, val minute: Int, val repeatMode: String,
        val requireData: Boolean, val closeApp: Boolean, val lockAfter: Boolean,
        val targetPackage: String = ""
    )

    private val TIME_RE = Regex("\\b(?:at\\s+)?(\\d{1,2})(?:[:.](\\d{2}))?\\s*(a\\.?\\s?m\\.?|p\\.?\\s?m\\.?)", RegexOption.IGNORE_CASE)
    private val TIME24_RE = Regex("\\bat\\s+([01]?\\d|2[0-3]):([0-5]\\d)\\b", RegexOption.IGNORE_CASE)
    private val REPEAT_CUE = Regex("(?i)\\b(every|each|daily|weekdays?|monday to friday)\\b")
    private val SCHEDULE_CUE = Regex("(?i)\\b(schedule|automate|set a task|set up a task|remind me to|later today|tomorrow)\\b")

    /** Quick, offline check: does this sound like "do it later / on a schedule" and does it carry a time? */
    fun looksLikeSchedule(raw: String): Boolean {
        val t = raw.lowercase()
        val hasTime = TIME_RE.containsMatchIn(t) || TIME24_RE.containsMatchIn(t) || Regex("\\b(at )?(noon|midnight)\\b").containsMatchIn(t)
        return hasTime && (SCHEDULE_CUE.containsMatchIn(t) || REPEAT_CUE.containsMatchIn(t) || t.startsWith("at "))
    }

    /** Mode routing: schedule words win, then action phrases run now, everything else is conversation. */
    fun intent(context: Context, raw: String): Intent {
        if (looksLikeSchedule(raw)) return Intent.SCHEDULE_TASK
        return if (classify(context, raw) == Kind.AGENT) Intent.EXECUTE_NOW else Intent.CONVERSE_OR_INSPECT
    }

    /** Offline parser: "at 9 AM", "9:30 pm", "every day", "weekdays". Returns null when no time was said. */
    fun parseSchedule(raw: String): ScheduleSpec? {
        val t = raw.trim()
        var hour: Int
        var minute = 0
        val m = TIME_RE.find(t)
        if (m != null) {
            hour = m.groupValues[1].toInt()
            minute = m.groupValues[2].toIntOrNull() ?: 0
            val pm = m.groupValues[3].lowercase().startsWith("p")
            if (hour == 12) hour = if (pm) 12 else 0 else if (pm) hour += 12
        } else {
            val m24 = TIME24_RE.find(t)
            if (m24 != null) { hour = m24.groupValues[1].toInt(); minute = m24.groupValues[2].toInt() }
            else if (Regex("(?i)\\bnoon\\b").containsMatchIn(t)) hour = 12
            else if (Regex("(?i)\\bmidnight\\b").containsMatchIn(t)) hour = 0
            else return null
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        val low = t.lowercase()
        val repeat = when {
            Regex("weekdays?|monday to friday").containsMatchIn(low) -> "WEEKDAYS"
            Regex("\\bevery\\b|\\beach\\b|\\bdaily\\b").containsMatchIn(low) -> "DAILY"
            else -> "ONCE"
        }
        var task = t
        task = task.replace(Regex("(?i)^(?:hey\\s+)?(?:jarvis[, ]*)?(?:please\\s+)?(?:schedule|set up|set|create|automate)(?:\\s+a)?(?:\\s+task)?\\s*"), "")
        task = task.replace(TIME_RE, " ").replace(TIME24_RE, " ")
        task = task.replace(Regex("(?i)\\b(every day|every weekday|every morning|every evening|every night|each day|daily|weekdays|tomorrow|later today|noon|midnight)\\b"), " ")
        task = task.replace(Regex("\\s+"), " ").trim(' ', ',', '.')
        task = task.replace(Regex("(?i)^(at|on|for|and|then)\\s+"), "").replace(Regex("(?i)^to\\s+"), "").trim(' ', ',', '.')
        if (task.isBlank()) return null
        val stayUnlocked = Regex("(?i)(don'?t|do not|without) lock").containsMatchIn(low)
        val wifi = Regex("(?i)\\bwi-?fi\\b").containsMatchIn(low)
        return ScheduleSpec(task.replaceFirstChar { it.uppercase() }, hour, minute, repeat, !wifi, true, !stayUnlocked)
    }

    /** The installed launcher app whose name is spoken in [text] ("message Vaibhav on WhatsApp" -> com.whatsapp), or "". */
    fun guessPackage(context: Context, text: String): String {
        return try {
            val pm = context.packageManager
            val low = text.lowercase()
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString().lowercase() }
                .filter { it.second.length >= 3 && it.first != context.packageName && Regex("\\b" + Regex.escape(it.second) + "\\b").containsMatchIn(low) }
                .maxByOrNull { it.second.length }?.first.orEmpty()
        } catch (t: Throwable) {
            ""
        }
    }

    private const val EXTRACT_SYSTEM =
        "Extract ONE scheduled phone task from the user's sentence. Reply with ONE JSON object and nothing else: " +
            "{\"intent\":\"SCHEDULE\",\"task\":\"imperative instruction without the time words\",\"hour\":0-23,\"minute\":0-59," +
            "\"repeat\":\"ONCE|DAILY\",\"targetPackage\":\"Android package of the app named, or empty\"} /no_think"

    /**
     * Structured extraction for "Schedule a task at 9 AM to message Vaibhav...". Asks the selected AI brain (Gemini when that is
     * your brain, local Qwen when you chose local) for the JSON, and falls back to the offline parser when it fails or times out.
     */
    suspend fun extractSchedule(context: Context, raw: String): ScheduleSpec? {
        val offline = parseSchedule(raw)
        val ai = try {
            withTimeoutOrNull(12_000L) {
                com.screenai.assistant.ai.AiRouter.client(context, com.screenai.assistant.ai.AiRouter.Origin.GENERAL).generate(
                    prompt = raw, system = EXTRACT_SYSTEM, maxOutputTokens = 160,
                    localSystem = EXTRACT_SYSTEM, localMaxTokens = 120, localTemp = 0.1f
                ).getOrNull()
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            null
        }
        if (ai != null) {
            try {
                val a = ai.indexOf('{'); val b = ai.lastIndexOf('}')
                if (a >= 0 && b > a) {
                    val o = JSONObject(ai.substring(a, b + 1))
                    val hour = o.optInt("hour", -1); val minute = o.optInt("minute", 0)
                    val task = o.optString("task").ifBlank { o.optString("taskPrompt") }.trim()
                    if (hour in 0..23 && minute in 0..59 && task.isNotBlank()) {
                        val rm = o.optString("repeat", o.optString("repeatMode", "ONCE")).uppercase().let { if (it in listOf("ONCE", "DAILY", "WEEKDAYS")) it else "ONCE" }
                        // the sentence itself decides the time and repeat when the parser found them (models slip on those)
                        // a package the model made up is useless: keep it only when it is really installed
                        val modelPkg = o.optString("targetPackage").trim().takeIf { p ->
                            p.isNotBlank() && try { context.packageManager.getLaunchIntentForPackage(p) != null } catch (t: Throwable) { false }
                        }
                        return ScheduleSpec(
                            task, offline?.hour ?: hour, offline?.minute ?: minute, offline?.repeatMode ?: rm,
                            offline?.requireData ?: true, true, offline?.lockAfter ?: true,
                            modelPkg ?: guessPackage(context, raw)
                        )
                    }
                }
            } catch (t: Throwable) {
            }
        }
        return offline?.let {
            ScheduleSpec(it.taskPrompt, it.hour, it.minute, it.repeatMode, it.requireData, it.closeApp, it.lockAfter, guessPackage(context, raw))
        }
    }

    /** Returns (heardWakeWord, commandAfterIt). */
    fun stripWake(raw: String): Pair<Boolean, String> {
        val t = raw.trim().lowercase()
        if (isCheckIn(t)) return true to ""
        val m = WAKE.find(t) ?: return false to raw.trim()
        return true to m.groupValues[1].trim()
    }
}
