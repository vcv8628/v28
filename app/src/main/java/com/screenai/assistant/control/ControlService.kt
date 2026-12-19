package com.screenai.assistant.control

import com.screenai.assistant.ai.AiRouter
import com.screenai.assistant.local.LocalEngine
import com.screenai.assistant.ai.JsonUtil

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.screenai.assistant.CrashLogger
import com.screenai.assistant.JarvisMode
import com.screenai.assistant.Prefs
import com.screenai.assistant.Speaker
import com.screenai.assistant.WakeListener
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.evolve.Evolution
import com.screenai.assistant.memory.ScreenMemory
import com.screenai.assistant.negotiator.Negotiator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Phone control for the owner, switched on by the owner in Accessibility settings. It only works while you have started a task
 * ("Agent"); a bar on screen shows what it is doing, has a Stop button, and asks before sending, paying or deleting.
 */
class ControlService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wm: WindowManager? = null
    private var bar: LinearLayout? = null
    // compact step viewer (used while "Show live agent steps popup" is OFF)
    private var chipView: LinearLayout? = null
    private var chipText: TextView? = null
    private var chipDot: View? = null
    private var chipPulse: ObjectAnimator? = null
    private var chipAtBottom = false
    private var stepsView: TextView? = null
    private var expanded = false
    private val stepLog = ArrayList<String>()
    private var status: TextView? = null
    private var buttons: LinearLayout? = null
    private var pendingConfirm: CompletableDeferred<Boolean>? = null
    private var timelineJob: Job? = null
    private var guide: GuideSession? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        enabledFlow.value = true
        runCatching { Evolution.load(this) }
        applyTimelineSetting()
    }

    /** Keeps track of the app on screen. Keyboards, system UI and our own overlays are ignored. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try { handleEvent(event) } catch (t: Throwable) { /* never let a callback crash the service (XOS would switch it off) */ }
    }

    private fun handleEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString().orEmpty()
        val cls = e.className?.toString().orEmpty()
        if (pkg.isBlank() || pkg == "com.android.systemui") return
        if (pkg.contains("inputmethod", true) || pkg.contains("keyboard", true) || cls.startsWith("android.inputmethodservice")) return
        if (pkg == packageName && !cls.endsWith("Activity")) return
        foregroundFlow.value = pkg
        if (pkg != packageName) lastExternalFlow.value = pkg
        if (unattended && pkg != packageName && pkg != launcherPackage()) openedPackagesSet.add(pkg)
        Evolution.setForeground(pkg)
    }
    private var cachedLauncher: String? = null
    private fun launcherPackage(): String {
        cachedLauncher?.let { return it }
        val p = try {
            packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        } catch (t: Throwable) { null }.orEmpty()
        cachedLauncher = p
        return p
    }

    // XOS interrupts the service when the screen locks; a scheduled run must survive that.
    override fun onInterrupt() { try { if (!unattended) stopAgent() } catch (t: Throwable) { } }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        return try { handleKey(event) } catch (t: Throwable) { false }
    }

    private fun handleKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            runningFlow.value && Prefs.agentVolumeStop(this)) {
            stopAgent()
            Toast.makeText(this, "Agent stopped", Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        enabledFlow.value = false
        timelineJob?.cancel()
        timelineJob = null
        stopGuide()
        stopAgent()
        return super.onUnbind(intent)
    }

    // ------------------------------------------------------------------- screen reading (shared by the Batch 1 features)
    /** Reads the active window right now (no waiting). Returns null when nothing readable is on screen. */
    fun readScreen(maxNodes: Int = 160): ScreenRead? {
        val root = rootInActiveWindow ?: return null
        val list = ArrayList<ScreenNode>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (list.size >= maxNodes || depth > 40) return
            if (n.isPassword) return
            if (n.isVisibleToUser) {
                val label = labelOf(n)
                if (label.isNotBlank() || n.isClickable || n.isEditable || n.isScrollable || n.isCheckable) {
                    val b = Rect()
                    n.getBoundsInScreen(b)
                    var selected = ""
                    val t = n.text
                    val ss = n.textSelectionStart
                    val se = n.textSelectionEnd
                    if (t != null && ss >= 0 && se > ss && se <= t.length) selected = t.subSequence(ss, se).toString()
                    list.add(
                        ScreenNode(
                            list.size, label, n.className?.toString()?.substringAfterLast('.') ?: "View", b,
                            n.isClickable, n.isEditable, n.isCheckable, n.isChecked, n.isScrollable,
                            n.viewIdResourceName.orEmpty(), selected, n
                        )
                    )
                }
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
            }
        }
        walk(root, 0)
        val dm = resources.displayMetrics
        return ScreenRead(root.packageName?.toString().orEmpty(), list, dm.widthPixels, dm.heightPixels)
    }

    /** Scrolls the first scrollable list forward a few times and returns all the text it saw (for Reader mode). */
    suspend fun readScrolling(maxPages: Int = 6): String {
        val seen = LinkedHashSet<String>()
        var scrolled = 0
        for (page in 0 until maxPages) {
            val r = readScreen(250) ?: break
            var added = 0
            for (n in r.nodes) {
                val t = n.label.trim()
                if (t.length > 2 && !t.startsWith("hint:") && seen.add(t)) added++
            }
            if (page > 0 && added == 0) break
            val scroller = r.nodes.firstOrNull { it.scrollable } ?: break
            if (!scroller.info.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
            scrolled++
            delay(700)
        }
        // put the page back where the owner left it
        repeat(scrolled) {
            val back = readScreen(250)?.nodes?.firstOrNull { it.scrollable }
            back?.info?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            delay(350)
        }
        return seen.joinToString("\n")
    }

    /** Taps a node, or the nearest clickable parent. */
    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        runCatching {
            val r = android.graphics.Rect()
            node.getBoundsInScreen(r)
            if (!r.isEmpty) dodgePill(r.exactCenterX(), r.exactCenterY())
        }
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        var done = false
        while (target != null && hops < 6 && !done) {
            if (target.isClickable) done = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!done) target = target.parent
            hops++
        }
        return done
    }

    // ---------------------------------------------------------- Time-Travel recorder (Feature #1)
    /** Starts or stops the background text-snapshot recorder to match the owner's setting. */
    fun applyTimelineSetting() {
        timelineJob?.cancel()
        timelineJob = null
        if (!Prefs.timelineOn(this)) return
        timelineJob = scope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            while (true) {
                delay(Prefs.timelineSeconds(this@ControlService) * 1000L)
                if (!Prefs.timelineOn(this@ControlService)) break
                if (runningFlow.value || !pm.isInteractive) continue
                val read = readScreen(140) ?: continue
                try {
                    ScreenMemory.record(this@ControlService, read)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    CrashLogger.write(this@ControlService, t)
                }
            }
        }
    }

    // ------------------------------------------------------------ Guide mode (Feature #4)
    fun startGuide(goal: String) {
        stopGuide()
        if (runningFlow.value) stopAgent()
        guide = GuideSession(this, scope).also { it.start(goal) }
    }

    fun stopGuide() {
        guide?.stop()
        guide = null
    }

    // ------------------------------------------------------------------- control
    fun startAgent(goal: String, startAtHome: Boolean = true, mode: String = "", maxSteps: Int = 0) {
        stopGuide()
        job?.cancel()
        pendingConfirm?.complete(false)
        pausedFlow.value = false
        runningFlow.value = true
        showAgentNotification("Starting agent…")
        job = scope.launch {
            try {
                runAgent(goal, startAtHome, mode, maxSteps)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@ControlService, t)
                finish("Stopped: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun stopAgent() {
        job?.cancel()
        job = null
        pendingConfirm?.complete(false)
        pausedFlow.value = false
        if (runningFlow.value) lastMessage.value = "Stopped."
        runningFlow.value = false
        cancelAgentNotification()
        removeBar()
    }

    fun pauseAgent() {
        if (!runningFlow.value) return
        pausedFlow.value = true
        status?.text = "Paused — tap Resume to continue"
        updateControlButtons()
        lastMessage.value = "Paused"
        showAgentNotification("Paused — tap Resume in the app")
    }

    fun resumeAgent() {
        if (!runningFlow.value) return
        pausedFlow.value = false
        status?.text = "Resuming…"
        updateControlButtons()
        lastMessage.value = "Resuming…"
        showAgentNotification("Agent resumed")
    }

    fun togglePause() {
        if (pausedFlow.value) resumeAgent() else pauseAgent()
    }

    private suspend fun awaitIfPaused() {
        while (pausedFlow.value && runningFlow.value) delay(150)
    }

    private fun finish(message: String) {
        lastMessage.value = message
        pausedFlow.value = false
        runningFlow.value = false
        cancelAgentNotification()
        showBar(message, stopLabel = "OK")
        scope.launch {
            delay(5000)
            if (!runningFlow.value) removeBar()
        }
    }

    // ---------------------------------------------------------------------- loop
    private suspend fun runAgent(goal: String, startAtHome: Boolean, mode: String, stepsOverride: Int) {
        // 0-second fast path: common device commands run directly, no LLM and no planning
        if (mode.isEmpty()) {
            val quick = try { FastPath.tryRun(this, goal) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) { null }
            if (quick != null) {
                finish(quick)
                return
            }
        }
        val key = AiRouter.keyOrLocal(this)
        if (key.isBlank()) {
            finish("Add your Gemini key (or a local model file) in ProtoAI first.")
            return
        }
        val client = AiRouter.client(this, AiRouter.Origin.CONTROL)
        val history = ArrayList<String>()
        val negotiator = mode == MODE_NEGOTIATOR
        val system = AgentPrompts.systemFor(mode)
        var autoSends = 0
        var lastTyped = ""
        stepLog.clear()
        stepsFlow.value = emptyList()
        showBar("Starting…")
        if (startAtHome) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            delay(900)
        } else {
            delay(250)
        }
        var lastActionSignature = ""
        var repeatedActions = 0
        var previousScreenSignature: String? = null
        var unchangedScreens = 0
        var forceAlternative = false
        var slowSteps = 0
        var failStreak = 0      // consecutive failed clicks / types (Tier 4 trigger)
        var typedPending = false // text typed but the Send tap has not happened yet (Tier 3)
        var sendTries = 0
        var visionTries = 0
        val maxSteps = if (stepsOverride > 0) stepsOverride.coerceIn(10, 80) else Prefs.agentMaxSteps(this)
        for (step in 1..maxSteps) {
            awaitIfPaused()
            if (!runningFlow.value) return
            setStatus("Step $step/$maxSteps — reading the screen")
            val snap = snapshot()
            if (snap == null) {
                history.add("(screen was not readable, waiting)")
                delay(1200)
                continue
            }
            val screenSignature = (snap.pkg + snap.text.filterNot { it.isWhitespace() }).hashCode().toString()
            unchangedScreens = if (screenSignature == previousScreenSignature) unchangedScreens + 1 else 0
            previousScreenSignature = screenSignature
            // Tier 4: an action failed twice, or the screen is stuck: look at a screenshot and ask for coordinates
            if ((failStreak >= 2 || unchangedScreens >= 2) && visionTries < 3) {
                visionTries++
                setStatus("Step $step/$maxSteps — recovering with vision")
                val v = try { visionRecover(goal, snap.compact.ifBlank { snap.text }, history.lastOrNull().orEmpty()) } catch (e: CancellationException) { throw e } catch (t: Throwable) { null }
                if (v != null) {
                    if (!sensitiveOk(v.label, snap.pkg)) {
                        finish("Stopped: you didn't approve \"${v.label.take(30)}\".")
                        return
                    }
                    val tapped = tapAt(v.x, v.y)
                    history.add("vision tap \"${v.label.take(40)}\" ${if (tapped) "ok" else "failed"}")
                    failStreak = 0
                    unchangedScreens = 0
                    awaitSettled(300L, 1500L)
                    continue
                }
            }
            if (unchangedScreens >= 3) {
                forceAlternative = true
                history.add("RECOVERY: the visible screen has not changed for three consecutive steps; choose a different UI element or navigation strategy.")
                unchangedScreens = 0
            }
            if (BLOCKED_PACKAGES.containsMatchIn(snap.pkg)) {
                finish("Stopped: this looks like a payment or banking app. ProtoAI won't operate those.")
                return
            }
            val onDevice = AiRouter.willUseLocal(this, AiRouter.Origin.CONTROL)
            if (onDevice && !LocalEngine.isLoaded()) setStatus("Step $step/$maxSteps — loading the local AI (first time only, a few seconds)")
            else setStatus("Step $step/$maxSteps — asking " + (if (onDevice) "the local AI" else "Gemini") + " to plan")
            val facts = if (negotiator) withContext(Dispatchers.IO) { Negotiator.facts(this@ControlService, goal, snap.text) } else ""
            val reply = client.generate(
                prompt = AgentPrompts.step(goal, history, snap.text, forceAlternative, facts),
                system = system,
                maxOutputTokens = 600,
                // used only if the request lands on a local text-only model (offline, or local mode)
                localPrompt = AgentPrompts.localStep(goal, history, snap.compact, forceAlternative, facts),
                localSystem = AgentPrompts.localSystem(mode),
                jsonReply = true, localMaxTokens = 64, localTemp = 0.1f, localTimeoutMs = 6000L
            )
            val raw = reply.getOrElse { e ->
                if (onDevice && (e.message ?: "").contains("timed out")) "" else {
                    finish("Stopped: " + e.friendly())
                    return
                }
            }
            if (raw.isEmpty()) {
                slowSteps++
                if (slowSteps >= 3) {
                    finish("Stopped: the local AI took over 6 seconds three times in a row. Say \"switch to fast AI\" or \"go global\".")
                    return
                }
                setStatus("Step $step/$maxSteps — local AI took over 6 s, trying again ($slowSteps/3)")
                history.add("(local AI was slow, retrying)")
                continue
            }
            slowSteps = 0
            awaitIfPaused()
            if (!runningFlow.value) return
            val a = JsonUtil.obj(raw)
            if (a == null) {
                history.add("(invalid reply, retrying)")
                continue
            }
            // the local models use the simpler verbs tap / reply
            var action = a.optString("do").ifBlank { a.optString("action") }.trim().lowercase()
            if (action == "tap") action = "click"
            if (action == "reply") {
                action = "done"
                a.put("message", a.optString("text").ifBlank { a.optString("message") }.ifBlank { "Done." })
            }
            val say = a.optString("say")
            val id = if (a.has("id") && !a.isNull("id")) a.optInt("id", -1) else -1
            val sig = action + "|" + id + "|" + a.optString("text") + "|" + a.optString("name")
            if (sig == lastActionSignature) repeatedActions++ else {
                repeatedActions = 0
                forceAlternative = false
            }
            lastActionSignature = sig
            if (repeatedActions >= 2) {
                forceAlternative = true
                history.add("RECOVERY: Gemini selected the same action three times. Do not repeat it; choose another visible element or ask the owner.")
                continue
            }
            setStatus("Step $step/$maxSteps — " + (say.ifBlank { action }))

            when (action) {
                "done" -> {
                    val doneMessage = a.optString("message").ifBlank { a.optString("text") }.ifBlank { "Done." }
                    // Tier 3: never finish a chat task between typing and the Send tap
                    if (typedPending && lastTyped.isNotBlank() && (isMessagingPackage(snap.pkg) || hasSendControl())) {
                        sendTries++
                        if (sendTries > 3) {
                            finish("Stopped: I typed the message but couldn't confirm it was sent.")
                            return
                        }
                        setStatus("Step $step/$maxSteps — making sure the message is sent")
                        val r = guaranteeSend(lastTyped, say)
                        if (r < 0) {
                            finish("Stopped: you didn't allow \"Send\".")
                            return
                        }
                        if (r == 1) {
                            typedPending = false
                            finish(doneMessage)
                            return
                        }
                        failStreak++
                        history.add("RECOVERY: the message was typed but Send was not confirmed (the text is still in the box). Find and tap the Send button.")
                    } else {
                        finish(doneMessage)
                        return
                    }
                }
                "ask" -> { finish("Need your input: " + a.optString("message")); return }
                "back" -> { performGlobalAction(GLOBAL_ACTION_BACK); history.add("back") }
                "home" -> { performGlobalAction(GLOBAL_ACTION_HOME); history.add("home") }
                "wait" -> { delay(1500); history.add("waited") }
                "open_app" -> {
                    val name = a.optString("name")
                    history.add(if (openApp(name)) "opened app $name" else "app '$name' not found")
                }
                "scroll" -> {
                    val node = snap.nodes.getOrNull(id) ?: snap.nodes.firstOrNull { it.isScrollable }
                    val dir = if (a.optString("direction") == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    val ok = node?.performAction(dir) ?: false
                    history.add("scroll ${a.optString("direction")} ${if (ok) "ok" else "failed"}")
                }
                "type_and_send" -> {
                    // compound action for chat apps: type, wait for Send to appear, tap it, verify the box cleared
                    val node = snap.nodes.getOrNull(id) ?: snap.root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val text = a.optString("text")
                    if (node == null) {
                        history.add("type_and_send failed: no text box (click one first)")
                        failStreak++
                    } else if (node.isPassword) {
                        finish("Stopped: that is a password field. Please type it yourself.")
                        return
                    } else {
                        val typedOk = typeText(node, text)
                        lastTyped = text
                        if (!typedOk) {
                            history.add("typed \"${text.take(40)}\" failed")
                            failStreak++
                        } else {
                            typedPending = true
                            awaitSettled(250L, 900L) // the Send button appears once there is text
                            val r = guaranteeSend(text, say, forceAsk = negotiator && autoSends == 0)
                            if (r < 0) {
                                finish("Stopped: you didn't allow \"Send\".")
                                return
                            }
                            if (r == 1) {
                                typedPending = false
                                failStreak = 0
                                if (negotiator) autoSends++
                                history.add("typed and sent \"${text.take(40)}\" ok")
                            } else {
                                failStreak++
                                history.add("typed \"${text.take(40)}\" but Send was not confirmed (the text is still in the box). Find and tap the Send button.")
                            }
                        }
                    }
                }
                "type" -> {
                    val node = snap.nodes.getOrNull(id) ?: snap.root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (node == null) {
                        history.add("type failed: no text box (click one first)")
                    } else if (node.isPassword) {
                        finish("Stopped: that is a password field. Please type it yourself.")
                        return
                    } else {
                        // emoji / non-ASCII text, or a field that refuses SET_TEXT, is pasted from the clipboard instead
                        val ok = typeText(node, a.optString("text"))
                        lastTyped = a.optString("text")
                        history.add("typed \"${a.optString("text").take(40)}\" ${if (ok) "ok" else "failed"}")
                        if (ok) { typedPending = true; failStreak = 0 } else failStreak++
                    }
                }
                "click" -> {
                    val node = snap.nodes.getOrNull(id)
                    if (node == null) {
                        history.add("click failed: no element $id")
                    } else {
                        val label = labelOf(node)
                        val always = negotiator && FINAL_WORDS.containsMatchIn(label)
                        val sensitive = sensitiveKind(label, snap.pkg) != null
                        val isSendWord = SEND_WORDS.containsMatchIn(label)
                        // normal chat "Send" runs directly unless "Auto-approve Messages & Chats" is switched off
                        val send = !Prefs.autoApproveMessages(this) && isSendWord
                        // Negotiator mode: the first message needs a Yes, later chat replies go out on their own (up to a cap).
                        val autoOk = negotiator && send && !always && autoSends in 1 until MAX_AUTO_SENDS
                        if (sensitive) {
                            // Sensitive Action Permission Guard: payments, transfers, deletions, purchases
                            if (!sensitiveOk(label, snap.pkg)) {
                                finish("Stopped: you didn't approve \"${label.take(30)}\".")
                                return
                            }
                        } else if ((always || send) && !autoOk) {
                            val typed = if (lastTyped.isNotBlank()) "\nText: \"${lastTyped.take(120)}\"" else ""
                            // Scheduled, unattended runs: plain "send" taps are pre-approved by the schedule itself;
                            // anything payment/delete-like is always refused because nobody is there to approve it.
                            val ok = if (unattended) !always else confirm("Allow tapping \"${label.take(40)}\"?\n(${say})$typed")
                            if (!ok) {
                                finish("Stopped: you didn't allow \"${label.take(30)}\".")
                                return
                            }
                        }
                        if (negotiator && isSendWord) autoSends++
                        // Tier 1 click, then Tier 2: parent chain is inside clickNode, last resort taps the centre
                        val done = clickNode(node) || tapNodeCenter(node)
                        history.add("clicked [$id] \"${label.take(40)}\" ${if (done) "ok" else "failed"}")
                        if (done) {
                            failStreak = 0
                            if (isSendWord) typedPending = false
                        } else failStreak++
                    }
                }
                "final" -> {
                    // Negotiator / form-filler: the one step that always needs the owner's Yes (submit, accept, agree).
                    val node = snap.nodes.getOrNull(id)
                    if (node == null) {
                        history.add("final failed: no element $id")
                    } else {
                        val what = a.optString("message").ifBlank { labelOf(node) }
                        val ok = confirm("Final step: ${what.take(160)}\nTap \"${labelOf(node).take(30)}\"?")
                        if (!ok) {
                            finish("Stopped before the final step. Nothing was submitted.")
                            return
                        }
                        val done = clickNode(node)
                        history.add("final click [$id] \"${labelOf(node).take(40)}\" ${if (done) "ok" else "failed"}")
                    }
                }
                else -> history.add("(unknown action '$action')")
            }
            awaitSettled(300L, 1500L)
            awaitIfPaused()
            if (!runningFlow.value) return
        }
        finish("Stopped after $maxSteps steps. Say what's left and I'll continue.")
    }

    /**
     * Smart Turbo: instead of sleeping a fixed 1.3 s after every action, poll the UI tree every 150 ms and go on as soon as it
     * has stopped changing (at least [minMs], at most [maxMs]). With Turbo off the old fixed pause is used.
     */
    private suspend fun awaitSettled(minMs: Long, maxMs: Long) {
        if (!Prefs.turbo(this)) { delay(1300L); return }
        delay(minMs)
        var waited = minMs
        var last = uiSignature()
        while (waited < maxMs) {
            delay(150L)
            waited += 150L
            val now = uiSignature()
            if (now == last) return
            last = now
        }
    }

    private fun uiSignature(): Int = try {
        var h = 17
        var count = 0
        val stack = kotlin.collections.ArrayDeque<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { stack.addLast(it) }
        while (stack.isNotEmpty() && count < 250) {
            val n = stack.removeLast()
            count++
            h = h * 31 + (n.packageName?.hashCode() ?: 0)
            h = h * 31 + (n.text?.hashCode() ?: 0)
            h = h * 31 + (n.contentDescription?.hashCode() ?: 0)
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        h * 31 + count
    } catch (t: Throwable) {
        0
    }

    /** Asks before a payment / transfer / deletion / purchase tap unless the owner opted in to auto-approve. */
    private suspend fun sensitiveOk(label: String, pkg: String = ""): Boolean {
        val kind = sensitiveKind(label, pkg) ?: return true
        val allowed = when (kind) {
            "payment", "purchase" -> Prefs.autoApprovePayments(this)
            "deletion" -> Prefs.autoApproveDeletions(this)
            else -> Prefs.autoApproveSystem(this)
        }
        if (allowed) return true
        if (unattended) return false // nobody is there to approve
        val what = when (kind) { "payment" -> "payment"; "purchase" -> "purchase"; "deletion" -> "deletion"; else -> "system change" }
        return confirm("Should I complete this $what (\"${label.take(40)}\")? Say Yes or No.", sensitive = true)
    }

    /** Tier 3. Returns 1 = Send tapped and the box cleared, 0 = could not confirm, -1 = owner declined. */
    private suspend fun guaranteeSend(typed: String, say: String, forceAsk: Boolean = false): Int {
        val btn = findSendButton() ?: return 0
        val ask = !unattended && (forceAsk || !Prefs.autoApproveMessages(this))
        if (ask && !confirm("Allow tapping \"Send\"?\n(${say})\nText: \"${typed.take(120)}\"")) return -1
        val ok = clickNode(btn) || tapNodeCenter(btn)
        delay(900)
        if (!ok) return 0
        return if (inputStillHas(typed)) 0 else 1
    }

    // ------------------------------------------------------------------- helpers
    private class Snapshot(val pkg: String, val text: String, val nodes: List<AccessibilityNodeInfo>, val root: AccessibilityNodeInfo, val compact: String = "")

    private fun labelOf(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return "(password field)"
        val t = n.text?.toString().orEmpty()
        if (t.isNotBlank()) return t.replace('\n', ' ')
        val d = n.contentDescription?.toString().orEmpty()
        if (d.isNotBlank()) return d.replace('\n', ' ')
        val h = n.hintText?.toString().orEmpty()
        if (h.isNotBlank()) return "hint: " + h
        return n.viewIdResourceName?.substringAfterLast('/').orEmpty()
    }

    private suspend fun snapshot(): Snapshot? {
        var root: AccessibilityNodeInfo? = rootInActiveWindow
        var tries = 0
        while (root == null && tries < 4) {
            delay(500)
            root = rootInActiveWindow
            tries++
        }
        val r = root ?: return null
        val nodes = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (nodes.size >= MAX_NODES || depth > 40) return
            if (n.isVisibleToUser) {
                val label = labelOf(n)
                if (label.isNotBlank() || n.isClickable || n.isEditable || n.isScrollable) nodes.add(n)
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
            }
        }
        walk(r, 0)
        val sb = StringBuilder("App: ${r.packageName}\n")
        nodes.forEachIndexed { i, n ->
            val flags = buildList {
                if (n.isClickable) add("tap")
                if (n.isEditable) add("edit")
                if (n.isScrollable) add("scroll")
                if (n.isChecked) add("checked")
                if (n.isFocused) add("focused")
            }.joinToString(",")
            val bounds = Rect()
            n.getBoundsInScreen(bounds)
            sb.append('[').append(i).append("] ")
                .append(n.className?.toString()?.substringAfterLast('.') ?: "View")
                .append(" \"").append(labelOf(n).take(70)).append('"')
                .append(" @[").append(bounds.left).append(',').append(bounds.top).append('-')
                .append(bounds.right).append(',').append(bounds.bottom).append(']')
            if (flags.isNotEmpty()) sb.append(" {").append(flags).append('}')
            sb.append('\n')
        }
        val pkgName = r.packageName?.toString().orEmpty()
        val compactItems = nodes.mapIndexed { i, n ->
            val b = Rect()
            n.getBoundsInScreen(b)
            CompactScreen.Item(i, labelOf(n), n.isClickable, n.isEditable, n.isScrollable, n.isChecked, b.centerX(), b.centerY())
        }
        return Snapshot(pkgName, sb.toString(), nodes, r, CompactScreen.buildAgent(pkgName, compactItems))
    }

    internal fun openApp(name: String): Boolean {
        if (name.isBlank()) return false
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(intent, 0)
            .map { it to it.loadLabel(pm).toString() }
            .filter { it.second.contains(name, ignoreCase = true) || name.contains(it.second, ignoreCase = true) }
            .minByOrNull { Math.abs(it.second.length - name.length) } ?: return false
        val launch = pm.getLaunchIntentForPackage(match.first.activityInfo.packageName) ?: return false
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    private fun showAgentNotification(message: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(AGENT_CHANNEL, "Agent controls", NotificationManager.IMPORTANCE_LOW))
        }
        val stopIntent = Intent(this, AgentStopReceiver::class.java).setAction(ACTION_STOP_AGENT)
        val stopPending = PendingIntent.getBroadcast(this, 941, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, AGENT_CHANNEL) else Notification.Builder(this)
        val notification = builder
            .setSmallIcon(com.screenai.assistant.R.drawable.ic_stat)
            .setContentTitle(if (pausedFlow.value) "ProtoAI agent paused" else "ProtoAI agent running")
            .setContentText(message.take(120))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "STOP AGENT", stopPending).build())
            .build()
        manager.notify(AGENT_NOTIFICATION_ID, notification)
    }

    private fun cancelAgentNotification() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(AGENT_NOTIFICATION_ID)
    }

    // ------------------------------------------------------------------ status bar
    @SuppressLint("SetTextI18n")
    private fun showBar(message: String, stopLabel: String = "Stop") {
        val live = liveMode()
        if (!runningFlow.value) removeChip()
        if (!live && !runningFlow.value) {
            // task finished or failed: dismiss the chip, collapse the viewer, and just say the result once
            removeBar()
            if (message.isNotBlank() && !unattended) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            return
        }
        val manager = wm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { wm = it }
        val d = resources.displayMetrics.density
        if (bar == null) {
            val st = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f }
            val bt = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { setColor(0xEE1B1830.toInt()); cornerRadius = 16 * d }
                setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                addView(TextView(context).apply { text = "🤖 ProtoAI is controlling the phone"; setTextColor(0xFFBDB4FF.toInt()); textSize = 11f })
                addView(st)
                if (!live) {
                    val sv = TextView(context).apply { setTextColor(0xFFD9D4FF.toInt()); textSize = 11f; maxLines = 10 }
                    stepsView = sv
                    addView(sv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * d).toInt() })
                }
                addView(bt, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (6 * d).toInt() })
            }
            expanded = live
            if (!live) root.visibility = View.GONE // collapsed: only the pill shows until you tap it
            val p = WindowManager.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.9f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (36 * d).toInt() }
            manager.addView(root, p)
            bar = root; status = st; buttons = bt
        }
        status?.text = message
        if (runningFlow.value) {
            ensureChip()
            updateChip(message)
        }
        if (!live) stepsView?.text = stepLog.takeLast(8).joinToString("\n")
        if (runningFlow.value) updateControlButtons() else setButtons(listOf<Pair<String, () -> Unit>>(stopLabel to { removeBar() }))
    }

    private fun updateControlButtons() {
        if (!runningFlow.value) return
        val pauseLabel = if (pausedFlow.value) "Resume" else "Pause"
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (!liveMode()) items.add("Hide" to { setExpanded(false) })
        items.add(pauseLabel to { togglePause() })
        items.add("STOP" to { stopAgent() })
        setButtons(items)
    }

    /** True when the detailed steps card is shown by default; otherwise only the compact pill is visible. */
    private fun liveMode(): Boolean = Prefs.liveSteps(this) && !unattended

    /** The scheduled run's compact pill: "Scheduled Task • Step X/Y • Gemini Connected • Data Guard". */
    private fun scheduledPill(message: String): String {
        val step = Regex("Step (\\d+)\\s*/\\s*(\\d+)").find(message)
        val part = if (step != null) "Step ${step.groupValues[1]}/${step.groupValues[2]}" else message.take(40)
        val brain = if (com.screenai.assistant.ai.AiRouter.forceCloudForScheduledTask) "Gemini Connected" else "Local AI"
        return "Scheduled Task • $part • $brain • Data Guard"
    }

    private fun setStatus(rawMessage: String) {
        val message = if (unattended) scheduledPill(rawMessage) else rawMessage
        lastMessage.value = message
        stepLog.add(message)
        if (stepLog.size > 40) stepLog.removeAt(0)
        stepsFlow.value = stepLog.toList()
        showAgentNotification(message)
        if (bar == null) showBar(message) else {
            status?.text = message
            updateChip(message)
            if (!liveMode()) stepsView?.text = stepLog.takeLast(8).joinToString("\n")
        }
    }

    // ---- compact status pill: 32dp tall, pulsing dot + "Step n/m" + stop. Tap it to open / close the details card.
    @SuppressLint("SetTextI18n", "ClickableViewAccessibility")
    private fun ensureChip() {
        if (chipView != null) return
        val manager = wm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { wm = it }
        val d = resources.displayMetrics.density
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (unattended) 0xFF00E676.toInt() else 0xFF00E5FF.toInt()) }
        }
        val text = TextView(this).apply {
            this.text = "Jarvis • Active"
            setTextColor(0xFFE8ECF5.toInt())
            textSize = 12f
            maxLines = 1
        }
        val stop = TextView(this).apply {
            this.text = "✕"
            setTextColor(0xFFFF3D57.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding((8 * d).toInt(), 0, (2 * d).toInt(), 0)
            setOnClickListener { stopAgent() }
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * d).toInt(), 0, (10 * d).toInt(), 0)
            background = GradientDrawable().apply {
                setColor(0xD9141821.toInt())
                cornerRadius = 18 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), 0x4D00E5FF)
            }
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            addView(dot, LinearLayout.LayoutParams((9 * d).toInt(), (9 * d).toInt()).apply { marginEnd = (8 * d).toInt() })
            addView(text, LinearLayout.LayoutParams(-2, -2))
            addView(stop, LinearLayout.LayoutParams(-2, -1))
            setOnClickListener { setExpanded(!expanded) }
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, (32 * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = (8 * d).toInt(); y = (40 * d).toInt() }
        if (runCatching { manager.addView(pill, p) }.isSuccess) {
            chipView = pill; chipText = text; chipDot = dot; chipAtBottom = false
            chipPulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.3f).apply {
                duration = 800L; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
            }
        }
    }

    private fun updateChip(message: String) {
        val m = Regex("Step (\\d+)\\s*/\\s*(\\d+)").find(message)
        val n = Regex("Step (\\d+)").find(message)?.groupValues?.get(1)
        val brain = if (com.screenai.assistant.ai.AiRouter.willUseLocal(this, com.screenai.assistant.ai.AiRouter.Origin.CONTROL)) "Qwen" else "Gemini"
        chipText?.text = when {
            m != null -> "Step ${m.groupValues[1]}/${m.groupValues[2]} • $brain"
            n != null -> "Step $n • $brain"
            else -> "Jarvis • Active"
        }
    }

    private fun setExpanded(on: Boolean) {
        expanded = on
        bar?.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun removeChip() {
        chipPulse?.cancel()
        chipPulse = null
        chipView?.let { runCatching { wm?.removeView(it) } }
        chipView = null; chipText = null; chipDot = null
    }

    /** The agent is about to tap (x, y): if the pill sits there, hop to the opposite edge of the screen. */
    fun dodgePill(x: Float, y: Float): Boolean {
        try {
            val pill = chipView ?: return false
            val loc = IntArray(2)
            pill.getLocationOnScreen(loc)
            val pad = 24 * resources.displayMetrics.density
            val hit = x >= loc[0] - pad && x <= loc[0] + pill.width + pad && y >= loc[1] - pad && y <= loc[1] + pill.height + pad
            if (!hit) return false
            chipAtBottom = !chipAtBottom
            val lp = pill.layoutParams as WindowManager.LayoutParams
            val d = resources.displayMetrics.density
            val m = wm ?: return false
            // keep gravity TOP|END and animate y over 150 ms between the top and the bottom corner
            val screenH = resources.displayMetrics.heightPixels
            val to = if (chipAtBottom) (screenH - 32 * d - 110 * d).toInt().coerceAtLeast(0) else (40 * d).toInt()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching {
                    ValueAnimator.ofInt(lp.y, to).apply {
                        duration = 150L
                        addUpdateListener { va ->
                            lp.y = va.animatedValue as Int
                            runCatching { m.updateViewLayout(pill, lp) }
                        }
                        start()
                    }
                }
            }
            return true
        } catch (t: Throwable) {
            return false // a pill that can't move simply stays where it is
        }
    }

    /** Removes every overlay this service draws (used before locking the screen so nothing is left on top). */
    fun hideOverlays() {
        removeBar()
    }

    private fun setButtons(items: List<Pair<String, () -> Unit>>) {
        val bt = buttons ?: return
        bt.removeAllViews()
        val d = resources.displayMetrics.density
        for ((label, action) in items) {
            bt.addView(TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding((14 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
                background = GradientDrawable().apply { setColor(0xFF6E56F5.toInt()); cornerRadius = 12 * d }
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (8 * d).toInt() })
        }
    }

    /** Voice answer to an Allow/Skip question ("yes" / "no"). Returns false when nothing is being asked. */
    fun answerConfirm(yes: Boolean): Boolean {
        val d = pendingConfirm ?: return false
        d.complete(yes)
        return true
    }

    private suspend fun confirm(question: String, sensitive: Boolean = false): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirm = deferred
        confirmingSensitive = sensitive
        confirmingFlow.value = true
        status?.text = question
        if (!liveMode()) setExpanded(true) // a question needs the owner, so the card opens by itself
        val yesLabel = if (sensitive) "Approve Once" else "Allow"
        val noLabel = if (sensitive) "Cancel" else "Skip"
        setButtons(listOf<Pair<String, () -> Unit>>(yesLabel to { deferred.complete(true); Unit }, noLabel to { deferred.complete(false); Unit }))
        // Hands-free permission: without a Jarvis session the agent asks aloud itself and listens for yes / no
        var voice: WakeListener? = null
        if (sensitive && !unattended && !JarvisMode.live && Prefs.voicePermission(this)) {
            try {
                Speaker.speak(this, question.substringBefore(" (\"").trimEnd() + " Say yes or no.")
                voice = WakeListener(this, onCommand = { heard ->
                    val t = heard.lowercase()
                    when {
                        NO_RX.containsMatchIn(t) -> deferred.complete(false)
                        YES_RX.containsMatchIn(t) -> deferred.complete(true)
                    }
                }, onWake = {}, alwaysListen = true).also { it.start() }
            } catch (t: Throwable) {
                voice = null
            }
        }
        val ok = withTimeoutOrNull(60_000) { deferred.await() } ?: false
        try { voice?.stop(); if (voice != null) Speaker.stop() } catch (t: Throwable) { }
        pendingConfirm = null
        confirmingFlow.value = false
        confirmingSensitive = false
        if (!liveMode()) setExpanded(false)
        setButtons(listOf<Pair<String, () -> Unit>>("Stop" to { stopAgent() }))
        return ok
    }

    private fun removeBar() {
        bar?.let { runCatching { wm?.removeView(it) } }
        bar = null; status = null; buttons = null; stepsView = null
        removeChip()
        expanded = false
    }

    override fun onDestroy() {
        stopAgent()
        scope.coroutineContext[Job]?.cancel()
        instance = null
        super.onDestroy()
    }

    companion object {
        private const val MAX_NODES = 100
        const val MODE_NEGOTIATOR = "negotiator"
        const val MODE_BRIDGE = "bridge"
        private const val MAX_AUTO_SENDS = 8
        private val FINAL_WORDS = Regex("(?i)\\b(submit|apply|accept|agree|i agree|confirm|finish|complete|place|book)\\b")
        private const val AGENT_CHANNEL = "screenai_agent_controls"
        private const val AGENT_NOTIFICATION_ID = 8124
        const val ACTION_STOP_AGENT = "com.screenai.assistant.action.STOP_AGENT"
        internal val BLOCKED_PACKAGES = Regex("(?i)(bank|wallet|paisa|phonepe|paytm|upi|paypal|razorpay|payments|\\.pay$|finance|trading|broker)")
        private val SEND_WORDS = Regex("(?i)^(send|post|submit|reply|share|publish|tweet|call)$|\\b(send)\\b")

        @Volatile var instance: ControlService? = null

        private val YES_RX = Regex("(?i)\\b(yes|yeah|yep|confirm|do it|go ahead|proceed|approve|sure)\\b")
        private val NO_RX = Regex("(?i)\\b(no|nope|cancel|stop|don'?t|do not|abort)\\b")

        /** True while the agent is asking about a payment / deletion / purchase tap (Jarvis voices a dedicated question). */
        @Volatile var confirmingSensitive: Boolean = false

        /** Payments, transfers, deletions and purchases: these taps need the owner's OK unless auto-approve is on. */
        private val PAY_RX = Regex("(?i)(\\bpay\\b|pay again|send money|\\bupi\\b|proceed to pay|confirm payment|₹|\\$)")
        private val BUY_RX = Regex("(?i)(buy now|place order|order now|checkout|\\bpurchase\\b|\\btransfer\\b)")
        private val DEL_RX = Regex("(?i)(\\bdelete\\b|\\bremove\\b|\\buninstall\\b|clear all|\\bunsubscribe\\b)")
        private val SYS_RX = Regex("(?i)(factory reset|\\breset\\b|\\berase\\b|\\bwipe\\b|\\bformat\\b|\\bdisable\\b|turn off|\\bpermission|device admin|allow all)")

        /** "payment", "purchase", "deletion", "system" or null for an ordinary tap. System changes only count inside Settings apps. */
        internal fun sensitiveKind(label: String, pkg: String): String? = when {
            PAY_RX.containsMatchIn(label) -> "payment"
            BUY_RX.containsMatchIn(label) -> "purchase"
            DEL_RX.containsMatchIn(label) -> "deletion"
            pkg.contains("settings", true) && SYS_RX.containsMatchIn(label) -> "system"
            else -> null
        }

        private val stepsFlow = MutableStateFlow<List<String>>(emptyList())
        /** The agent's steps so far (newest last), for the step-by-step timeline in the Agent screen. */
        val steps: StateFlow<List<String>> = stepsFlow

        private val openedPackagesSet: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        /** Every app package that came to the foreground during an unattended run (ProtoAI and the launcher excluded). */
        val openedPackages: MutableSet<String> get() = openedPackagesSet

        /** True for banking / payment style packages the agent must never operate. */
        fun isBlockedPackage(pkg: String): Boolean = BLOCKED_PACKAGES.containsMatchIn(pkg)
        private val foregroundFlow = MutableStateFlow("")
        private val lastExternalFlow = MutableStateFlow("")

        /** Package of the app currently on screen (updated from window-change events). */
        val foregroundPkg: StateFlow<String> = foregroundFlow

        /** The last app that was not ProtoAI itself. */
        val lastExternalPkg: StateFlow<String> = lastExternalFlow
        private val enabledFlow = MutableStateFlow(false)
        private val runningFlow = MutableStateFlow(false)
        private val pausedFlow = MutableStateFlow(false)
        private val confirmingFlow = MutableStateFlow(false)
        /** True while the agent is waiting for the owner's Allow / Skip. */
        val confirming: StateFlow<Boolean> = confirmingFlow
        /** Set by the scheduled runner: nobody is there to tap Allow, so send-taps are pre-approved and payment/delete taps are refused. */
        @Volatile var unattended = false
        private val lastMessage = MutableStateFlow("")
        val enabled: StateFlow<Boolean> = enabledFlow
        val running: StateFlow<Boolean> = runningFlow
        val paused: StateFlow<Boolean> = pausedFlow
        val message: StateFlow<String> = lastMessage

        /** True when the owner switched the service on in Accessibility settings. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            return try {
                val s = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                s.contains(ComponentName(context, ControlService::class.java).flattenToString(), ignoreCase = true)
            } catch (_: Throwable) {
                false
            }
        }

        fun openSettings(context: Context) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Starts a task, or opens the Agent screen (with the goal filled in) if control isn't switched on yet. */
        fun start(context: Context, goal: String, startAtHome: Boolean = true, mode: String = "", maxSteps: Int = 0) {
            val svc = instance
            if (svc != null) {
                svc.startAgent(goal, startAtHome, mode, maxSteps)
            } else {
                Toast.makeText(context, "Switch on ProtoAI control first.", Toast.LENGTH_LONG).show()
                context.startActivity(
                    Intent(context, com.screenai.assistant.AgentActivity::class.java)
                        .putExtra(com.screenai.assistant.AgentActivity.EXTRA_GOAL, goal)
                        .putExtra(com.screenai.assistant.AgentActivity.EXTRA_AUTO_START, true)
                        .putExtra(com.screenai.assistant.AgentActivity.EXTRA_START_AT_HOME, startAtHome)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}


/** Notification action receiver. It only stops an already-running owner-started agent. */
class AgentStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ControlService.ACTION_STOP_AGENT) ControlService.instance?.stopAgent()
    }
}
