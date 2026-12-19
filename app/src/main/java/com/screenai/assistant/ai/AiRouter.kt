package com.screenai.assistant.ai

import android.content.Context
import com.screenai.assistant.Prefs
import com.screenai.assistant.local.LocalEngine
import com.screenai.assistant.local.LocalModels
import com.screenai.assistant.local.Slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * The single front door for every AI call.
 *  - CLOUD_GEMINI: always Gemini (falls back to local only if "Auto-fallback on no internet" is on).
 *  - LOCAL_*: that local model, nothing leaves the phone.
 *  - AUTO_HYBRID: Gemini while online, the right local model while offline, and the local model is unloaded again when the internet returns.
 * Local models are text-only, so pictures are never sent to them; a compact accessibility-tree text of the screen is used instead.
 */
object AiRouter {
    /** [slot] is the local model a mode runs (null for the cloud). [emoji] / [short] label the sidebar toggle. */
    enum class Mode(val label: String, val slot: Slot?, val emoji: String, val short: String) {
        CLOUD_GEMINI("Cloud (Gemini)", null, "🌐", "Global"),
        LOCAL_SMART("Local Smart (Qwen 3.5 2B)", Slot.QWEN35, "🔮", "Smart"),
        LOCAL_LFM("Local LFM2.5 2.6B", Slot.LFM26, "💧", "LFM"),
        LOCAL_LFM_LITE("Local LFM2.5 1.2B", Slot.LFM12, "💧", "LFM·S"),
        LOCAL_QWEN_LITE("Local Qwen 3.5 0.8B", Slot.QWEN35_LITE, "🪶", "Lite"),
        LOCAL_GENERAL("Local General", Slot.GENERAL, "🧠", "Gen"),
        LOCAL_CODER("Local Coder", Slot.CODER, "💻", "Coder"),
        LOCAL_FAST("Local Fast", Slot.FAST, "⚡", "Fast"),
        AUTO_HYBRID("Auto (hybrid)", null, "🌐", "Auto");

        val isLocal: Boolean get() = slot != null
    }

    /** Local generation is capped: on a phone CPU every extra token costs time, and the answers are meant to be short. */
    fun localTokenCap(origin: Origin): Int = when (origin) {
        Origin.CONTROL -> 96
        Origin.CODE -> 512
        Origin.GENERAL -> 320
    }

    /** Where a request comes from, so offline routing can pick the right model. */
    enum class Origin { GENERAL, CODE, CONTROL }

    sealed class Route {
        object Cloud : Route()
        class Local(val slot: Slot) : Route()
    }

    /** User-facing status messages (mode changes, load results, network shifts). The app shows them as a toast and speaks them. */
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** True while we are on a local model only because the cloud was unreachable. */
    @Volatile var shifted = false
        private set
    private var shiftedAt = 0L

    /** Whether the most recent answer came from a local model (the floating service reads it aloud when voice started the request). */
    @Volatile var lastWasLocal = false

    fun say(message: String) {
        _events.tryEmit(message)
    }

    // ------------------------------------------------------------------ mode and routing
    fun mode(context: Context): Mode {
        // first launch: nothing stored yet, so start on the local brain (never Gemini automatically)
        if (!Prefs.hasAiMode(context)) {
            if (LocalModels.isConfigured(context, Slot.GENERAL)) return Mode.LOCAL_GENERAL
            if (LocalModels.isConfigured(context, Slot.FAST)) return Mode.LOCAL_FAST
        }
        return storedMode(context)
    }

    private fun storedMode(context: Context): Mode =
        runCatching { Mode.valueOf(Prefs.aiMode(context)) }.getOrDefault(Mode.CLOUD_GEMINI).let {
            // the old automatic mode is retired: the model only changes when you change it
            if (it == Mode.AUTO_HYBRID) Mode.CLOUD_GEMINI else it
        }

    fun setMode(context: Context, mode: Mode) {
        Prefs.setAiMode(context, mode.name)
    }

    fun client(context: Context, origin: Origin = Origin.GENERAL): AiClient = AiClient(context.applicationContext, origin)

    /** The old "key present?" gate: true when Gemini has a key OR any local model file is set, so offline use isn't blocked. */
    fun keyOrLocal(context: Context): String {
        val k = Prefs.apiKey(context)
        return if (k.isNotBlank()) k else if (LocalModels.anyConfigured(context)) "local" else ""
    }

    private fun configuredFallback(context: Context, preferred: Slot): Slot {
        if (LocalModels.isConfigured(context, preferred)) return preferred
        return listOf(Slot.GENERAL, Slot.FAST, Slot.CODER, Slot.QWEN35, Slot.LFM26, Slot.LFM12, Slot.QWEN35_LITE).firstOrNull { LocalModels.isConfigured(context, it) } ?: preferred
    }

    fun localSlotFor(context: Context, mode: Mode, origin: Origin): Slot {
        val preferred = when (mode) {
            Mode.LOCAL_SMART, Mode.LOCAL_LFM, Mode.LOCAL_LFM_LITE, Mode.LOCAL_QWEN_LITE, Mode.LOCAL_FAST, Mode.LOCAL_CODER -> mode.slot!!
            Mode.LOCAL_GENERAL ->
                if (origin == Origin.CODE && LocalModels.isConfigured(context, Slot.CODER)) Slot.CODER
                else if (origin == Origin.CONTROL && LocalModels.isConfigured(context, Slot.FAST)) Slot.FAST
                else Slot.GENERAL
            // screen control runs best on the fastest model (Gemma 1B), with General as the fallback
            else -> when {
                origin == Origin.CODE && LocalModels.isConfigured(context, Slot.CODER) -> Slot.CODER
                origin == Origin.CONTROL && LocalModels.isConfigured(context, Slot.FAST) -> Slot.FAST
                else -> Slot.GENERAL
            }
        }
        return configuredFallback(context, preferred)
    }

    /**
     * Set by the scheduled runner once the internet is really up: the run then talks to Cloud Gemini whatever the sidebar says.
     * The runner clears it in its `finally`, so the normal Local / Global choice is back afterwards.
     */
    @Volatile var forceCloudForScheduledTask: Boolean = false

    fun route(context: Context, origin: Origin): Route {
        if (forceCloudForScheduledTask && Prefs.apiKey(context).isNotBlank()) return Route.Cloud
        val m = mode(context)
        val anyLocal = LocalModels.anyConfigured(context)
        val online = NetState.online.value
        val hasKey = Prefs.apiKey(context).isNotBlank()
        // Strictly manual: the selected model stays selected whatever the network does.
        return when (m) {
            Mode.CLOUD_GEMINI, Mode.AUTO_HYBRID -> Route.Cloud
            else -> Route.Local(localSlotFor(context, m, origin))
        }
    }

    fun willUseLocal(context: Context, origin: Origin): Boolean = route(context, origin) is Route.Local

    fun canFallback(context: Context): Boolean {
        if (!LocalModels.anyConfigured(context)) return false
        return when (mode(context)) {
            Mode.CLOUD_GEMINI -> Prefs.autoFallback(context)
            else -> true
        }
    }

    fun isNetworkError(t: Throwable?): Boolean {
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth < 5) {
            if (e is UnknownHostException || e is SocketTimeoutException || e is ConnectException ||
                e is NoRouteToHostException || e is SSLException
            ) return true
            if (e is GeminiClient.GeminiException) return e.code <= 0 || e.code >= 500
            if (e is IOException) return true
            e = e.cause
            depth++
        }
        return false
    }

    /** Kept for the opt-in per-request fallback. It no longer announces anything or changes the selected model. */
    fun markShifted(on: Boolean) {
        shifted = on
        if (on) shiftedAt = System.currentTimeMillis()
    }

    // ------------------------------------------------------------------ connectivity
    /** Network changes are tracked in [NetState] only. They never switch the model and never unload it. */
    fun onNetwork(context: Context, online: Boolean) {
        shifted = false
    }

    // ------------------------------------------------------------------ voice / text commands
    private fun normalize(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun slotName(slot: Slot) = when (slot) {
        Slot.QWEN35 -> "Local Smart (Qwen 3.5 2B)"
        Slot.LFM26 -> "Local LFM2.5 2.6B"
        Slot.LFM12 -> "Local LFM2.5 1.2B"
        Slot.QWEN35_LITE -> "Local Qwen 3.5 0.8B"
        Slot.GENERAL -> "Local General (Qwen 1.5B)"
        Slot.CODER -> "Local Coder (Qwen Coder 1.5B)"
        Slot.FAST -> "Local Fast (Gemma 1B)"
    }

    private fun modeFor(slot: Slot): Mode = Mode.values().first { it.slot == slot }

    /**
     * Intercepts switching commands BEFORE any LLM is called, so they work instantly even offline.
     * Returns the sentence to show and speak, or null if [raw] is not a command.
     */
    fun handleCommand(context: Context, raw: String): String? {
        val t = normalize(raw).replace(Regex("^(hey )?jarvis "), "")
        // spoken model names: "1.5 billion parameters" / "1.5b" / "1 billion parameter" / "instruct" are all noise
        val m = t.replace(Regex("\\b\\d+( \\d+)? ?(billion|b)( parameters?)?\\b"), " ").replace(Regex("\\b(billion|parameters?|instruct|neural|core|model|brain|ai)\\b"), " ")
            .replace(Regex("\\b(q)?\\d+( \\d+)?\\b"), " ").replace(Regex("\\s+"), " ").trim()
        val verb = Regex("^(please )?(switch|change|go|use|load|activate|engage|run|select|swap)\\b")
        if (m.split(' ').size <= 6 && verb.containsMatchIn(m)) {
            when {
                (m.contains("lfm") || m.contains("liquid")) && Regex("\\b1 2\\b").containsMatchIn(t) -> return switchLocal(context, Mode.LOCAL_LFM_LITE, Slot.LFM12)
                m.contains("lfm") || m.contains("liquid") -> return switchLocal(context, Mode.LOCAL_LFM, Slot.LFM26)
                m.contains("qwen") && Regex("\\b3 5\\b|\\b35\\b").containsMatchIn(t) && Regex("\\b0 8\\b|\\blite\\b|\\bsmall\\b").containsMatchIn(t) -> return switchLocal(context, Mode.LOCAL_QWEN_LITE, Slot.QWEN35_LITE)
                m.contains("qwen") && (m.contains("smart") || m.contains("reasoning") || Regex("\\b(3 5|35)\\b").containsMatchIn(t)) -> return switchLocal(context, Mode.LOCAL_SMART, Slot.QWEN35)
                m.contains("qwen") && m.contains("coder") -> return switchLocal(context, Mode.LOCAL_CODER, Slot.CODER)
                m.contains("qwen") -> return switchLocal(context, Mode.LOCAL_GENERAL, Slot.GENERAL)
                m.contains("gemma") -> return switchLocal(context, Mode.LOCAL_FAST, Slot.FAST)
                m.contains("local") -> { val d = defaultLocal(context); return switchLocal(context, d.first, d.second) }
            }
        }
        if (t.isEmpty() || t.split(' ').size > 12) return null
        fun has(vararg p: String) = p.any { t == it || t.contains(it) }
        return when {
            has("which ai is active", "which ai is on", "model status", "which model", "what ai is active", "ai status") -> statusText(context)
            has("switch to local coder", "use coding ai", "offline coder", "use local coder", "local coder", "switch to coder", "use coder", "coder model") -> switchLocal(context, Mode.LOCAL_CODER, Slot.CODER)
            has("switch to smart ai", "use smart ai", "use reasoning model", "local smart", "use smart model") -> switchLocal(context, Mode.LOCAL_SMART, Slot.QWEN35)
            has("switch to lfm", "use lfm", "use liquid", "local lfm") -> switchLocal(context, Mode.LOCAL_LFM, Slot.LFM26)
            has("use light ai", "use lite ai", "switch to lite", "local lite") -> switchLocal(context, Mode.LOCAL_QWEN_LITE, Slot.QWEN35_LITE)
            has("switch to fast ai", "use gemma", "low ram mode", "use fast ai", "local fast") -> switchLocal(context, Mode.LOCAL_FAST, Slot.FAST)
            has("go offline", "switch to local ai", "use local general", "local general", "use local ai", "use offline ai", "use local model", "switch to local model", "switch to local", "use local") -> { val d = defaultLocal(context); switchLocal(context, d.first, d.second) }
            has("go global", "switch to gemini", "use cloud ai", "go online", "use gemini", "use cloud") -> {
                setMode(context, Mode.CLOUD_GEMINI)
                shifted = false
                scope.launch { LocalEngine.unload() }
                "Connecting to global cloud servers now, sir."
            }
            has("enable auto mode", "dynamic shift", "auto mode", "auto hybrid") ->
                "I'm afraid automatic switching has been retired, sir. Do tell me which one you prefer: Gemini, or local."
            else -> null
        }
    }

    private fun switchLocal(context: Context, mode: Mode, slot: Slot): String {
        Prefs.putText(context, "ai_last_local", mode.name)
        if (!LocalModels.isConfigured(context, slot)) {
            return "No file is chosen for ${slotName(slot)}. Pick it in Settings, Local Offline Models."
        }
        setMode(context, mode)
        scope.launch {
            val r = LocalEngine.ensureLoaded(context, slot)
            // success is silent; only a failure is reported
            r.onFailure { say(it.message ?: "I couldn't load the local model, sir.") }
        }
        return when (slot) {
            Slot.GENERAL -> "Local neural core loaded. ${slot.spoken} is online, sir."
            Slot.CODER -> "Coding core engaged. ${slot.spoken} is ready, sir."
            Slot.FAST -> "Lightweight neural core loaded. ${slot.spoken} is online, sir."
            else -> "Core engaged. ${slot.spoken} is loading, sir."
        }
    }

    /** The default local brain: Qwen 2.5 1.5B, or Gemma 3 1B when Qwen isn't set up yet. */
    private fun defaultLocal(context: Context): Pair<Mode, Slot> =
        if (LocalModels.isConfigured(context, Slot.GENERAL) || !LocalModels.isConfigured(context, Slot.FAST)) Mode.LOCAL_GENERAL to Slot.GENERAL
        else Mode.LOCAL_FAST to Slot.FAST

    fun lastLocalMode(context: Context): Mode =
        runCatching { Mode.valueOf(Prefs.getText(context, "ai_last_local", "")) }.getOrNull()
            ?.takeIf { it.isLocal }
            ?: if (LocalModels.isConfigured(context, Slot.FAST)) Mode.LOCAL_FAST else Mode.LOCAL_GENERAL

    /** Short label for the sidebar toggle: "Global", "Fast", "Gen" or "Coder", with its emoji. */
    fun toggleLabel(context: Context): Pair<String, String> {
        val m = mode(context)
        return if (m == Mode.AUTO_HYBRID) (if (route(context, Origin.GENERAL) is Route.Local) "⚡" to "Auto·Local" else "🌐" to "Auto")
        else m.emoji to m.short
    }

    /** Sidebar tap: Global <-> Local (the last local model used). Returns the sentence to show. */
    fun toggleGlobalLocal(context: Context): String {
        val m = mode(context)
        return if (m.isLocal || (m == Mode.AUTO_HYBRID && route(context, Origin.GENERAL) is Route.Local)) {
            handleCommand(context, "go global").orEmpty()
        } else {
            val target = lastLocalMode(context)
            if (target == Mode.LOCAL_GENERAL) { val d = defaultLocal(context); switchLocal(context, d.first, d.second) }
            else switchLocal(context, target, target.slot ?: Slot.GENERAL)
        }
    }

    /** Sidebar long-press: cycle through the local models that have a file set. */
    fun cycleLocal(context: Context): String {
        val order = listOf(Mode.LOCAL_SMART, Mode.LOCAL_LFM, Mode.LOCAL_LFM_LITE, Mode.LOCAL_QWEN_LITE, Mode.LOCAL_GENERAL, Mode.LOCAL_CODER, Mode.LOCAL_FAST)
            .map { it to it.slot!! }
            .filter { LocalModels.isConfigured(context, it.second) }
        if (order.isEmpty()) return "No local model files are set. Add them in Settings, Local Offline Models."
        val cur = mode(context)
        val idx = order.indexOfFirst { it.first == cur }
        val next = order[(idx + 1) % order.size]
        return switchLocal(context, next.first, next.second)
    }

    fun statusText(context: Context): String {
        val m = mode(context)
        val online = NetState.online.value
        val loaded = LocalEngine.loadedSlot
        val engine = when (val r = route(context, Origin.GENERAL)) {
            is Route.Cloud -> "Gemini in the cloud"
            is Route.Local -> slotName(if (loaded != null) loaded else r.slot) + (if (loaded != null) ", loaded" else ", not loaded yet")
        }
        val free = LocalEngine.gb(LocalEngine.availMemBytes(context))
        return "Active AI: $engine. Mode: ${m.label}. Internet: ${if (online) "online" else "offline"}. Free RAM: $free."
    }

    /** Applies a spoken or typed command if it is one. Shows and speaks the answer. */
    fun intercept(context: Context, text: String): Boolean {
        val reply = handleCommand(context, text) ?: return false
        say(reply)
        return true
    }

    /** Drops a CancellationException wrapper so callers can rethrow it. */
    fun rethrowIfCancelled(t: Throwable) {
        if (t is CancellationException) throw t
    }
}
