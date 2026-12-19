package com.screenai.assistant.overlay

import com.screenai.assistant.ai.AiRouter

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.screenai.assistant.Channels
import com.screenai.assistant.LookActivity
import com.screenai.assistant.ChatSession
import com.screenai.assistant.Speaker
import com.screenai.assistant.VoiceRouting
import com.screenai.assistant.JarvisMode
import com.screenai.assistant.JarvisState
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import com.screenai.assistant.WakeBus
import com.screenai.assistant.WakeListener
import android.view.animation.DecelerateInterpolator
import android.content.pm.PackageManager
import android.Manifest
import com.screenai.assistant.StartWidget
import com.screenai.assistant.VoiceActivity
import com.screenai.assistant.VoiceBus
import com.screenai.assistant.PickerActivity
import com.screenai.assistant.docs.AttachBus
import com.screenai.assistant.docs.Attachment
import com.screenai.assistant.docs.DocExporter
import com.screenai.assistant.docs.Library
import com.screenai.assistant.CrashLogger
import com.screenai.assistant.MainActivity
import com.screenai.assistant.Prefs
import com.screenai.assistant.R
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.ImageOptimizer
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.anchorThumb
import com.screenai.assistant.bridge.Bridge
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.evolve.Evolution
import com.screenai.assistant.evolve.ShakeDetector
import com.screenai.assistant.hud.GameHud
import com.screenai.assistant.memory.ScreenMemory
import com.screenai.assistant.negotiator.Negotiator
import com.screenai.assistant.pin.Pinboard
import com.screenai.assistant.remix.Remix
import com.screenai.assistant.vibe.VibeApp
import com.screenai.assistant.xray.XRay
import android.text.TextUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

/** The floating bubble. Not sticky: if anything goes wrong it stops instead of crash-looping. */
class FloatingService : Service() {

    private enum class Kind { SOLVE, SUMMARIZE, TRANSLATE, ABOUT_SCREEN, DOC_NOTES, DOC_STUDY, DOC_REPORT, DOC_EMAIL, DEBUG, CHAT_ATTACH, XRAY, READER, REMIX, HUD, VIBE, TIMELINE_SHOT }
    private data class Task(val kind: Kind, val question: String = "")

    private lateinit var wm: WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var bubble: FrameLayout? = null
    private var arc: NeuralArc? = null
    private var glyph: TextView? = null
    private var spinner: ProgressBar? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleSize = 0
    private var panel: View? = null
    private var pending: Task? = null
    private var timeoutJob: Job? = null
    private var lastImage: ImageOptimizer.Optimized? = null
    private var lastAnswer: String? = null

    // continuous chat
    private val chat = ChatSession()
    private var chatList: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var chatChips: LinearLayout? = null
    private var chatInput: EditText? = null
    private var chatDraft = ""
    private var chatJob: Job? = null
    private var lastSaved: DocExporter.Saved? = null

    // auto-minimize
    private var idleJob: Job? = null
    private var minimized = false
    private var dragging = false
    private var savedX = 0
    private var savedY = 0
    private var pillOnLeft = false
    private var sidebar: View? = null
    private var sidebarOpened = false

    // Batch 1 overlays and state
    private lateinit var chip: ChipOverlay
    private lateinit var hud: ChipOverlay
    private lateinit var layerHost: LayerHost
    private lateinit var reader: ReaderOverlay
    private lateinit var pinCard: PinCardOverlay
    private val miniApps = ArrayList<MiniAppOverlay>()
    private var xrayReport: XRay.Report? = null
    private var layerJob: Job? = null
    private var pinHiddenFor = ""
    private var shake: ShakeDetector? = null
    private var wake: WakeListener? = null
    private var jarvis: JarvisMode? = null
    private var jarvisPill: LinearLayout? = null
    private var jarvisPillText: TextView? = null
    private var jarvisDot: View? = null
    private var jarvisDotPulse: ObjectAnimator? = null
    private var pulse: ObjectAnimator? = null
    private var dying = false
    private var wakeHintShown = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        chip = ChipOverlay(this)
        hud = ChipOverlay(this)
        layerHost = LayerHost(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        reader = ReaderOverlay(this)
        pinCard = PinCardOverlay(this)
        runCatching { Evolution.load(this) }
        runCatching { ArcStyle.load(this) }
        scope.launch { ArcStyle.version.collect { reloadUi() } }
        scope.launch { Evolution.version.collect { reloadUi() } }
        scope.launch { ControlService.foregroundPkg.collect { pinHiddenFor = ""; refreshPins(it) } }
        scope.launch {
            while (true) {
                delay(4000)
                refreshPins()
            }
        }
        if (Prefs.evolveShake(this)) startShake()
        scope.launch { CaptureBus.events.collect { onCapture(it) } }
        scope.launch { VoiceBus.events.collect { onVoice(it) } }
        scope.launch { AttachBus.events.collect { onAttach(it) } }
        scope.launch { WakeBus.changed.collect { applyWake(userAction = true) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            Channels.ensure(this)
            goForeground()
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow \"Display over other apps\" for ProtoAI first.")
                stopSelf()
                return START_NOT_STICKY
            }
            if (bubble == null) {
                addBubble()
                _running.value = true
                StartWidget.refresh(this)
            }
            applyWake(userAction = false)
            if (intent?.action == ACTION_PIN_MINIAPP) {
                val html = intent.getStringExtra(EXTRA_HTML).orEmpty()
                if (html.isNotBlank()) showMini(intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Mini-app" }, html)
            }
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't start the floating assistant: ${t.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun micGranted(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Android 11+ only lets a service use the microphone in the background when it is a foreground service of type "microphone",
     * and that type may only be declared once RECORD_AUDIO is granted. So the type is added only when the permission is there.
     */
    private fun goForeground() {
        val n = buildNotification()
        try {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (micGranted()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            ServiceCompat.startForeground(this, NOTIF_ID, n, type)
        } catch (e: Exception) {
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } catch (e2: Exception) {
                startForeground(NOTIF_ID, n)
            }
        }
    }

    /** Starts or stops the hands-free "Hey Proto" listener to match the setting (OFF by default, so the microphone is not held open for nothing). */
    private fun applyWake(userAction: Boolean) {
        if (dying || jarvis?.active == true) return // Jarvis owns the microphone
        val want = Prefs.wakeListening(this)
        if (!want) {
            wake?.stop()
            wake = null
            return
        }
        if (!micGranted()) {
            if (userAction || !wakeHintShown) {
                wakeHintShown = true
                toast("Hands-free \"Hey Jarvis\" needs the microphone. Open ProtoAI Settings > Hands-free voice and tap Allow.")
            }
            return
        }
        goForeground() // re-declare the service with the microphone type now that the permission exists
        if (wake == null) {
            wake = WakeListener(
                this,
                onCommand = { cmd ->
                    if (wake?.lastWasJarvis == true) {
                        // "Jarvis ..." / "Hey Jarvis ..." launches Jarvis mode (start-up clip), then runs what followed, if anything
                        toggleJarvis(true)
                        val rest = cmd.trim()
                        if (rest.isNotEmpty() && !Regex("(?i)^(turn on|on|activate|start|wake up|wake|online|mode|hello|hi|are you there|turn on yourself|are you listening|wake yourself up)$").containsMatchIn(rest)) jarvis?.submit(rest)
                    } else {
                        handleVoiceCommand(cmd)
                    }
                },
                onWake = { toggleJarvis(true) }
            )
        }
        if (wake?.isRunning != true) {
            if (wake?.start() != true && userAction) toast("Speech recognition isn't available on this phone.")
        }
    }

    // ------------------------------------------------------------------ Jarvis mode (continuous hands-free)
    private fun toggleJarvis(forceOn: Boolean? = null) {
        val on = forceOn ?: (jarvis?.active != true)
        if (!on) {
            jarvis?.stop()
            return
        }
        if (jarvis?.active == true) return
        if (!micGranted()) {
            toast("Jarvis mode needs the microphone. Open ProtoAI Settings > Hands-free voice and tap Allow.")
            return
        }
        wake?.stop() // only one recogniser at a time
        wake = null
        goForeground()
        val j = jarvis ?: JarvisMode(this, scope) { st -> onJarvisState(st) }.also { jarvis = it }
        if (!j.start()) {
            toast("Speech recognition isn't available on this phone.")
            applyWake(userAction = false)
        }
    }

    /** Orb: glyph + pulse per state (hardware layer, so it stays smooth) and a small label pill at the top of the screen. */
    private fun onJarvisState(st: JarvisState) {
        pulse?.cancel()
        pulse = null
        arc?.setJarvisState(st)
        if (st == JarvisState.OFF) {
            ArcTicker.text = ""
            jarvisDotPulse?.cancel(); jarvisDotPulse = null
            jarvisPill?.let { runCatching { wm.removeView(it) } }
            jarvisPill = null; jarvisPillText = null; jarvisDot = null
            applyWake(userAction = false)
            return
        }
        val color = when (st) {
            JarvisState.LISTENING -> 0xCC2EC4B6.toInt()
            JarvisState.THINKING -> 0xCCFFB347.toInt()
            JarvisState.ACTING -> 0xCC5B8DEF.toInt()
            else -> 0xCC9B6DFF.toInt()
        }
        if (jarvisPill == null) buildJarvisPill()
        jarvisPillText?.text = "Jarvis • " + st.label
        (jarvisDot?.background as? GradientDrawable)?.setColor(color or 0xFF000000.toInt())
    }

    /** Compact 34dp frosted pill: pulsing dot, short status text and a small stop button. Tap the text to interrupt Jarvis. */
    @SuppressLint("SetTextI18n", "ClickableViewAccessibility")
    private fun buildJarvisPill() {
        val d = resources.displayMetrics.density
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF00E5FF.toInt()) }
        }
        val text = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFE8ECF5.toInt())
            maxLines = 1
            setOnClickListener { jarvis?.interrupt() } // barge-in: stop speaking / acting
        }
        val stop = TextView(this).apply {
            this.text = "✕"
            textSize = 14f
            setTextColor(0xFFFF3D57.toInt())
            gravity = Gravity.CENTER
            setPadding((8 * d).toInt(), 0, (2 * d).toInt(), 0)
            setOnClickListener { toggleJarvis(false) }
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * d).toInt(), 0, (10 * d).toInt(), 0)
            background = GradientDrawable().apply {
                setColor(0xD9141821.toInt()); cornerRadius = 18 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), 0x4D00E5FF)
            }
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            addView(dot, LinearLayout.LayoutParams((9 * d).toInt(), (9 * d).toInt()).apply { marginEnd = (8 * d).toInt() })
            addView(text, LinearLayout.LayoutParams(-2, -2))
            addView(stop, LinearLayout.LayoutParams(-2, -1))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, (34 * d).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (36 * d).toInt() }
        if (runCatching { wm.addView(pill, lp) }.isSuccess) {
            jarvisPill = pill; jarvisPillText = text; jarvisDot = dot
            jarvisDotPulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.3f).apply {
                duration = 800L; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
            }
        }
    }

    // ------------------------------------------------------------------ bubble
    /** Every Command Deck / mini-workspace button lands here. */
    private fun runTool(id: String) {
        try {
            when {
                id.startsWith("ask:") -> startScreenTask(Task(Kind.ABOUT_SCREEN, id.removePrefix("ask:")))
                id == "solve" -> startScreenTask(Task(Kind.SOLVE))
                id == "summary" -> startScreenTask(Task(Kind.SUMMARIZE))
                id == "translate" -> startScreenTask(Task(Kind.TRANSLATE))
                id == "debug" -> startScreenTask(Task(Kind.DEBUG))
                id == "look" -> openLook()
                id == "xray" -> startXRay()
                id == "pin" -> showPins()
                id == "doc" -> showDocMenu()
                id == "capture" -> startScreenTask(Task(Kind.ABOUT_SCREEN, "Read out all the text visible on this screen exactly as written, as plain text (OCR)."))
                id == "chat" -> arc?.showMiniChat()
                id == "more" || id == "grid" -> showMenu()
                id == "voice" -> startVoice("command")
                id == "agentvoice" -> startVoice("agent")
                id == "agent" || id == "agenttask" -> showAgentLauncher()
                id == "live" -> openLive()
                id == "assist" -> openAssist()
                id == "codelab" -> openCodeLab()
                id == "brain" -> launchScreen(com.screenai.assistant.KnowledgeActivity::class.java, "Personal Brain")
                id == "close" -> {}
                id == "jarvis" -> toggleJarvis()
                id == "screen" -> showAgentLauncher()
                id == "settings" -> launchScreen(com.screenai.assistant.SettingsActivity::class.java, "Settings")
                id == "wake" -> {
                    val on = Prefs.wakeListening(this)
                    Prefs.setWakeListening(this, !on)
                    applyWake(userAction = true)
                    toast(if (!on) "Wake listening on: say \"Jarvis\" or \"Hey Jarvis\"." else "Hands-free wake listening is off.")
                }
            }
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("That tool couldn't start: ${t.message}")
        }
    }

    /** The old round bubble is replaced by the Neural Arc: a 6dp edge spine that expands into a thumb-arc command fan. */
    private fun addBubble() {
        OverlayUi.refresh(this)
        val a = NeuralArc(this, wm, scope, object : NeuralArc.Callbacks {
            override fun run(id: String) = runTool(id)
            override fun isOn(id: String): Boolean = when (id) {
                "jarvis" -> jarvis?.active == true
                "wake" -> Prefs.wakeListening(this@FloatingService)
                else -> false
            }
            override fun foregroundPkg(): String = ControlService.foregroundPkg.value
            override fun closePanel() { if (panel != null) removePanel() }
        })
        a.show()
        arc = a
        bubbleSize = a.spineParams.width
        // Kept so the older code paths (screenshot hiding, panel placement, loading state) work against the spine.
        bubble = a.host
        bubbleParams = a.spineParams
        glyph = TextView(this)
        spinner = ProgressBar(this).apply { visibility = View.GONE }
    }

    private fun setLoading(loading: Boolean) {
        spinner?.visibility = if (loading) View.VISIBLE else View.GONE
        arc?.setBusy(loading)
        glyph?.visibility = if (loading) View.INVISIBLE else if (minimized) View.GONE else View.VISIBLE
    }

    private fun onBubbleTap() {
        // tapping the orb while Jarvis is speaking or acting = instant barge-in
        if (jarvis?.active == true && (Speaker.isSpeaking || ControlService.running.value)) {
            jarvis?.interrupt()
            return
        }
        if (spinner?.visibility == View.VISIBLE) return
        if (panel != null) removePanel() else arc?.toggleFan()
    }

    // ---------------------------------------------------- auto-minimize smart bar
    private fun scheduleIdle() {
        idleJob?.cancel() // the Neural Arc spine is always docked, so there is nothing to auto-minimise
    }

    /** Smooth ValueAnimator dock: after a drag the bubble glides to the nearest screen edge. */
    private fun snapToEdge(p: WindowManager.LayoutParams, v: View) {
        val m = resources.displayMetrics
        val target = if (p.x + p.width / 2 < m.widthPixels / 2) 0 else (m.widthPixels - p.width).coerceAtLeast(0)
        ValueAnimator.ofInt(p.x, target).apply {
            duration = 220L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a ->
                p.x = a.animatedValue as Int
                runCatching { wm.updateViewLayout(v, p) }
            }
            start()
        }
    }

    private fun minimizeBubble() { /* the spine is always minimal */ }

    private fun restoreBubble() { /* nothing to restore */ }

    // ------------------------------------------------------------------ panels
    private fun showPanel(content: View, focusable: Boolean) {
        if (minimized) restoreBubble()
        removePanel(keepIdle = true)
        val screen = resources.displayMetrics
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val p = WindowManager.LayoutParams(
            (screen.widthPixels * OverlayUi.panelWidthPct).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = OverlayUi.dp(this@FloatingService, 40)
            if (focusable) softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
            // a dim backdrop behind the popup: the screen underneath never competes with the text
            this.flags = this.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            dimAmount = 0.5f
        }
        arc?.enterGrid()   // one overlay at a time: park the deck, the dial and the mini workspace
        wm.addView(content, p)
        panel = content
    }

    private fun removePanel(keepIdle: Boolean = false) {
        chatInput?.let { chatDraft = it.text.toString() }
        panel?.let { runCatching { wm.removeView(it) } }
        if (panel != null) arc?.panelClosed()
        panel = null
        chatList = null
        chatScroll = null
        chatChips = null
        chatInput = null
        if (!keepIdle) scheduleIdle()
    }

    private fun showMenu() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "ProtoAI"))
        fun tile(emoji: String, label: String, primary: Boolean = false, onClick: () -> Unit): TextView =
            OverlayUi.button(this, "$emoji\n$label", primary, onClick).also {
                it.textSize = 11.5f
                it.setPadding(OverlayUi.dp(this, 4), OverlayUi.dp(this, 7), OverlayUi.dp(this, 4), OverlayUi.dp(this, 7))
            }
        // The tiles come from the Studio's "Classic Grid" tool list, three per row.
        val gridShown = ArcStyle.gridTools.filter { it.id !in ArcStyle.gridHidden }.ifEmpty { ArcStyle.gridTools }
        val gridTiles = gridShown.map { t ->
            tile(t.emoji, t.label, t.id == "solve") { if (t.id == "chat") showChat() else runTool(t.id) }
        }
        gridTiles.chunked(3).forEach { rowTiles ->
            val r = OverlayUi.row(this)
            rowTiles.forEachIndexed { i, tv -> r.addView(tv, if (i == 0) OverlayUi.weighted(this) else OverlayUi.weighted(this, 6)) }
            repeat(3 - rowTiles.size) { r.addView(View(this), OverlayUi.weighted(this, 6)) }
            c.addView(r, OverlayUi.lp(this, 6))
        }
        c.addView(OverlayUi.button(this, "✨  More tools: Rewind, X-Ray, Bridge, Guide…", true) { showMore() }, OverlayUi.lp(this, 8))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "Turn off", false) { stopSelf() }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        showPanel(c, focusable = false)
    }

    /** Batch 1 tools: the second page of the bubble menu. */
    private fun showMore() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "More tools"))
        fun tile(emoji: String, label: String, onClick: () -> Unit): TextView =
            OverlayUi.button(this, "$emoji\n$label", false, onClick).also {
                it.textSize = 11.5f * OverlayUi.textScale
                it.setPadding(OverlayUi.dp(this, 4), OverlayUi.dp(this, 7), OverlayUi.dp(this, 4), OverlayUi.dp(this, 7))
            }
        fun trio(x: TextView, y: TextView, z: TextView) {
            val r = OverlayUi.row(this)
            r.addView(x, OverlayUi.weighted(this))
            r.addView(y, OverlayUi.weighted(this, 6))
            r.addView(z, OverlayUi.weighted(this, 6))
            c.addView(r, OverlayUi.lp(this, 6))
        }
        trio(tile("⏪", "Rewind") { openTimeline() }, tile("📸", "Snap") { startScreenTask(Task(Kind.TIMELINE_SHOT)) }, tile("🛡", "X-Ray") { startXRay() })
        trio(tile("🌉", "Bridge") { showBridge() }, tile("🧭", "Guide") { showGuide() }, tile("📖", "Reader") { startReader() })
        trio(tile("🈯", "Remix") { startRemix() }, tile("🎮", "Game HUD") { toggleHud() }, tile("✨", "Vibe app") { startVibe() })
        trio(tile("📌", "Pins") { showPins() }, tile("🤝", "Negotiate") { openNegotiator() }, tile("🧬", "Evolve") { showEvolve() })
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Back", false) { showMenu() }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        showPanel(c, focusable = false)
    }

    private fun showAgentLauncher() {
        val card = OverlayUi.card(this)
        card.addView(OverlayUi.title(this, "🤖 Agent launcher"))
        card.addView(OverlayUi.subtitle(this, "Describe a task. You can speak or type, then start the agent."), OverlayUi.lp(this, 4))
        val input = OverlayUi.input(this, "e.g. Open YouTube and search for Kotlin coroutines")
        card.addView(input, OverlayUi.lp(this, 10))
        val quickScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val quickRow = OverlayUi.row(this)
        fun quickChip(label: String, goal: String, currentScreen: Boolean) {
            quickRow.addView(OverlayUi.button(this, label, false) {
                removePanel()
                com.screenai.assistant.control.ControlService.start(this, goal, startAtHome = !currentScreen)
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = OverlayUi.dp(this@FloatingService, 6) })
        }
        quickChip("Summarize this page", "Read the accessible text on the current screen and summarize the page. Do not navigate away.", true)
        quickChip("Scroll & extract notes", "Read the current screen, scroll through the page as needed, and extract the important information as organized notes. Do not leave this app.", true)
        com.screenai.assistant.Prefs.agentMacros(this).take(5).forEach { (name, macroGoal) -> quickChip("▶ $name", macroGoal, false) }
        quickScroll.addView(quickRow)
        card.addView(quickScroll, OverlayUi.lp(this, 8))
        val actions = OverlayUi.row(this)
        actions.addView(OverlayUi.button(this, "🎙 Speak", false) { startVoice("agent") }, OverlayUi.weighted(this))
        actions.addView(OverlayUi.button(this, "▶ Start", true) {
            val goal = input.text.toString().trim()
            if (goal.isBlank()) toast("Enter a task or use voice input.") else {
                removePanel()
                com.screenai.assistant.control.ControlService.start(this, goal)
            }
        }, OverlayUi.weighted(this, 6))
        card.addView(actions, OverlayUi.lp(this, 10))
        card.addView(OverlayUi.button(this, "Open full Agent screen", false) { openAgent() }, OverlayUi.lp(this, 8))
        card.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.lp(this, 8))
        showPanel(card, focusable = true)
    }

    private fun openLive() = launchScreen(com.screenai.assistant.LiveActivity::class.java, "Live")
    private fun openAgent() = launchScreen(com.screenai.assistant.AgentActivity::class.java, "Agent")

    private fun launchScreen(cls: Class<*>, name: String) {
        closeSidebar(animate = false)
        removePanel()
        try {
            startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't open $name: ${t.message}")
        }
    }

    // ------------------------------------------------------ smart sidebar (edge panel)
    /**
     * One vertical column with an EXPLICIT window width (84dp x the Evolve scale). The old sidebar let the window wrap its content,
     * which measured about 57dp wide and clipped the labels; now the width is fixed, icons are centred, and every label is
     * 10sp, one line, ellipsized.
     */
    private fun openSidebar() {
        if (sidebar != null) return
        OverlayUi.refresh(this)
        val m = resources.displayMetrics
        val d = { v: Int -> OverlayUi.dp(this, v) }
        val widthPx = maxOf(d(84), (d(84) * OverlayUi.sidebarScale).toInt()).coerceAtMost((m.widthPixels * 0.45f).toInt())
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = d(84)
            background = OverlayUi.rounded(OverlayUi.CARD, d(OverlayUi.cornerDp + 2))
            setPadding(d(10), d(8), d(10), d(10))
            elevation = d(10).toFloat()
        }
        root.addView(View(this).apply { background = OverlayUi.rounded(OverlayUi.SUBTLE, d(3)) }, LinearLayout.LayoutParams(d(36), d(4)).apply { bottomMargin = d(8) })

        class Item(val emoji: String, val label: String, val primary: Boolean = false, val onLong: (() -> Unit)? = null, val action: () -> Unit)
        val (aiEmoji, aiLabel) = AiRouter.toggleLabel(this)
        val wakeOn = Prefs.wakeListening(this)
        val items = listOf(
            Item("✦", "Bubble", true) { if (minimized) restoreBubble() else minimizeBubble() },
            Item(aiEmoji, aiLabel, true, onLong = { AiRouter.say(AiRouter.cycleLocal(this)) }) { AiRouter.say(AiRouter.toggleGlobalLocal(this)) },
            Item("🗣", if (jarvis?.active == true) "Jarvis on" else "Jarvis", jarvis?.active == true) { toggleJarvis() },
            Item(if (wakeOn) "🎙" else "🔇", if (wakeOn) "Wake on" else "Wake off") {
                Prefs.setWakeListening(this, !wakeOn)
                applyWake(userAction = true)
                toast(if (!wakeOn) "Wake listening on: say \"Jarvis\" or \"Hey Jarvis\"." else "Hands-free wake listening is off.")
            },
            Item("🖥", "Screen", true) { startScreenTask(Task(Kind.ABOUT_SCREEN, "Explain what is on this screen and what I can do here.")) },
            Item("🧮", "Solve", true) { startScreenTask(Task(Kind.SOLVE)) },
            Item("📝", "Summary") { startScreenTask(Task(Kind.SUMMARIZE)) },
            Item("🌐", "Translate") { startScreenTask(Task(Kind.TRANSLATE)) },
            Item("🐞", "Debug") { startScreenTask(Task(Kind.DEBUG)) },
            Item("📄", "Document") { showDocMenu() },
            Item("💬", "Chat") { showChat() },
            Item("🎧", "Live") { openLive() },
            Item("🎤", "Voice") { startVoice("command") },
            Item("📷", "Look") { openLook() },
            Item("💻", "Code Lab") { openCodeLab() },
            Item("🤖", "Agent") { openAgent() },
            Item("⚡", "Assist") { openAssist() },
            Item("⏪", "Rewind") { openTimeline() },
            Item("📸", "Snap") { startScreenTask(Task(Kind.TIMELINE_SHOT)) },
            Item("🛡", "X-Ray") { startXRay() },
            Item("🌉", "Bridge") { showBridge() },
            Item("🧭", "Guide") { showGuide() },
            Item("📖", "Reader") { startReader() },
            Item("🈯", "Remix") { startRemix() },
            Item("🎮", "Game HUD") { toggleHud() },
            Item("✨", "Vibe app") { startVibe() },
            Item("📌", "Pins") { showPins() },
            Item("🤝", "Negotiate") { openNegotiator() },
            Item("🧬", "Evolve") { showEvolve() },
            Item("⏻", "Turn off") { stopSelf() }
        )
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        for (item in items) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, d(5), 0, d(3))
                setOnClickListener { closeSidebar(animate = false); item.action() }
                item.onLong?.let { long -> setOnLongClickListener { closeSidebar(animate = false); long(); true } }
            }
            cell.addView(TextView(this).apply {
                text = item.emoji
                textSize = 26f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(if (item.primary) OverlayUi.onAccent() else Color.WHITE)
                background = if (item.primary) OverlayUi.gradient(d(16)) else OverlayUi.rounded(OverlayUi.SECONDARY, d(16))
            }, LinearLayout.LayoutParams(d(44), d(44)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            cell.addView(TextView(this).apply {
                text = item.label
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(OverlayUi.TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = d(3) })
            list.addView(cell, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val scroll = MaxHeightScrollView(this, (m.heightPixels * 0.62f).toInt())
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val params = WindowManager.LayoutParams(
            widthPx, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or (if (pillOnLeft) Gravity.START else Gravity.END)
            x = d(6)
            y = ((bubbleParams?.y ?: (m.heightPixels / 3)) - d(80)).coerceIn(d(24), (m.heightPixels * 0.2f).toInt())
        }
        root.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) { closeSidebar(); true } else false
        }
        // Start fully off-screen BEFORE the first frame (no flash at the edge), slide in on a hardware layer.
        root.translationX = if (pillOnLeft) -widthPx.toFloat() else widthPx.toFloat()
        root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        wm.addView(root, params)
        sidebar = root
        root.animate().translationX(0f).setDuration(180).setInterpolator(DecelerateInterpolator())
            .withEndAction { root.setLayerType(View.LAYER_TYPE_NONE, null) }.start()
        // the thin handle stays visible while the sidebar is open
    }

    private fun closeSidebar(animate: Boolean = true) {
        val v = sidebar ?: return
        sidebar = null
        fun remove() { runCatching { wm.removeView(v) } }
        if (animate) {
            v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            v.animate().translationX(if (pillOnLeft) -v.width.toFloat() else v.width.toFloat()).setDuration(180)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { v.setLayerType(View.LAYER_TYPE_NONE, null); remove(); scheduleIdle() }.start()
        } else {
            remove()
            scheduleIdle()
        }
    }

    private fun openCodeLab() {
        removePanel()
        try {
            startActivity(Intent(this, com.screenai.assistant.CodeLabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't open Code Lab: ${t.message}")
        }
    }

    private fun openAssist() {
        removePanel()
        // Offline Assist reads the screen as text, so grab it now, before AssistActivity covers it.
        ControlService.instance?.let { svc ->
            runCatching { com.screenai.assistant.control.ScreenContextCache.put(svc.readScreen(120)) }
        }
        try {
            startActivity(Intent(this, com.screenai.assistant.AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't open Assist: ${t.message}")
        }
    }

    private fun openLook() {
        removePanel()
        try {
            startActivity(Intent(this, LookActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't open the camera screen: ${t.message}")
        }
    }

    private fun showDocMenu() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "Make a document"))
        c.addView(OverlayUi.subtitle(this, "Turns this screen into PDF, Word, PowerPoint, HTML…"), OverlayUi.lp(this, 2))
        c.addView(OverlayUi.button(this, "📝  Clean notes", true) { startScreenTask(Task(Kind.DOC_NOTES)) }, OverlayUi.lp(this, 16))
        c.addView(OverlayUi.button(this, "🎓  Study sheet + quiz", false) { startScreenTask(Task(Kind.DOC_STUDY)) }, OverlayUi.lp(this, 8))
        c.addView(OverlayUi.button(this, "📊  Short report", false) { startScreenTask(Task(Kind.DOC_REPORT)) }, OverlayUi.lp(this, 8))
        c.addView(OverlayUi.button(this, "✉️  Reply email", false) { startScreenTask(Task(Kind.DOC_EMAIL)) }, OverlayUi.lp(this, 8))
        c.addView(OverlayUi.button(this, "Back", false) { showMenu() }, OverlayUi.lp(this, 14))
        showPanel(c, focusable = false)
    }

    // ------------------------------------------------------- continuous chat panel
    private fun showChat() {
        val c = OverlayUi.card(this)
        val head = OverlayUi.row(this)
        head.gravity = Gravity.CENTER_VERTICAL
        val t = OverlayUi.title(this, "Chat")
        head.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(OverlayUi.button(this, "📦", false) {
            val last = chat.lastModelText()
            if (last == null) toast("Nothing to turn into a file yet.") else showCreate(last) { showChat() }
        }.also { it.setPadding(OverlayUi.dp(this, 12), OverlayUi.dp(this, 8), OverlayUi.dp(this, 12), OverlayUi.dp(this, 8)) })
        head.addView(OverlayUi.button(this, "New", false) {
            chat.clear(); chatDraft = ""; chatInput?.setText(""); renderChat()
        }.also { it.setPadding(OverlayUi.dp(this, 12), OverlayUi.dp(this, 8), OverlayUi.dp(this, 12), OverlayUi.dp(this, 8)) },
            OverlayUi.lp(this, 0).also { it.width = WRAP; it.marginStart = OverlayUi.dp(this, 6) })
        head.addView(OverlayUi.button(this, "✕", false) { removePanel() }.also { it.setPadding(OverlayUi.dp(this, 12), OverlayUi.dp(this, 8), OverlayUi.dp(this, 12), OverlayUi.dp(this, 8)) },
            OverlayUi.lp(this, 0).also { it.width = WRAP; it.marginStart = OverlayUi.dp(this, 6) })
        c.addView(head, OverlayUi.lp(this, 0))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.24f).toInt())
        scroll.addView(list)
        c.addView(scroll, OverlayUi.lp(this, 10))

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
        c.addView(chipScroll, OverlayUi.lp(this, 8))

        val input = OverlayUi.input(this, "Message…")
        input.setText(chatDraft)
        c.addView(input, OverlayUi.lp(this, 8))

        val tools = OverlayUi.row(this)
        fun small(label: String, primary: Boolean, onClick: () -> Unit): TextView =
            OverlayUi.button(this, label, primary, onClick).also {
                it.setPadding(OverlayUi.dp(this, 6), OverlayUi.dp(this, 11), OverlayUi.dp(this, 6), OverlayUi.dp(this, 11))
            }
        tools.addView(small("📎", false) { startPicker() }, OverlayUi.weighted(this))
        tools.addView(small("📸", false) { attachScreen() }, OverlayUi.weighted(this, 6))
        tools.addView(small("🎤", false) { startVoice("chat") }, OverlayUi.weighted(this, 6))
        val sendLp = OverlayUi.weighted(this, 6).also { it.weight = 2f }
        tools.addView(small("Send ➤", true) { sendChat() }, sendLp)
        c.addView(tools, OverlayUi.lp(this, 8))

        chatList = list
        chatScroll = scroll
        chatChips = chips
        chatInput = input
        showPanel(c, focusable = true)
        // showPanel() clears the references through removePanel(); set them again.
        chatList = list
        chatScroll = scroll
        chatChips = chips
        chatInput = input
        renderChat()
        input.post { input.requestFocus() }
    }

    private fun renderChat() {
        val list = chatList ?: return
        list.removeAllViews()
        for (m in chat.messages) {
            val mine = m.role == "user"
            val tv = OverlayUi.body(
                this,
                (if (m.files.isNotEmpty()) m.files.joinToString("\n") { "📎 $it" } + (if (m.text.isNotEmpty()) "\n" else "") else "") + m.text,
                if (m.isError) OverlayUi.ERROR else OverlayUi.TEXT,
                selectable = true
            )
            tv.textSize = 15f
            tv.setPadding(OverlayUi.dp(this, 12), OverlayUi.dp(this, 9), OverlayUi.dp(this, 12), OverlayUi.dp(this, 9))
            if (mine) tv.setTextColor(OverlayUi.onAccent())
            tv.background = if (mine) OverlayUi.gradient(OverlayUi.dp(this, 16)) else OverlayUi.rounded(OverlayUi.SECONDARY, OverlayUi.dp(this, 16))
            val lp = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                topMargin = OverlayUi.dp(this@FloatingService, 6)
                gravity = if (mine) Gravity.END else Gravity.START
                if (mine) marginStart = OverlayUi.dp(this@FloatingService, 36) else marginEnd = OverlayUi.dp(this@FloatingService, 36)
            }
            list.addView(tv, lp)
            if (!mine && !m.isError && m.text.isNotBlank()) {
                list.addView(ResponseTools.actionRow(this, m.text, "Chat answer"), LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    topMargin = OverlayUi.dp(this@FloatingService, 4)
                    gravity = Gravity.START
                })
            }
        }
        if (chat.busy) {
            val tv = OverlayUi.subtitle(this, "Thinking…")
            list.addView(tv, OverlayUi.lp(this, 8))
        } else if (chat.messages.isEmpty()) {
            list.addView(OverlayUi.subtitle(this, "Ask anything. Tap 🎤 to speak, 📎 to attach a file, 📸 to attach this screen."), OverlayUi.lp(this, 4))
        }
        renderChips()
        chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun renderChips() {
        val chips = chatChips ?: return
        chips.removeAllViews()
        chat.pending.forEachIndexed { i, a ->
            val tv = TextView(this).apply {
                text = "📎 ${a.name.take(16)}  ✕"
                setTextColor(OverlayUi.TEXT)
                textSize = 12.5f
                background = OverlayUi.rounded(OverlayUi.SECONDARY, OverlayUi.dp(this@FloatingService, 14))
                setPadding(OverlayUi.dp(this@FloatingService, 10), OverlayUi.dp(this@FloatingService, 6), OverlayUi.dp(this@FloatingService, 10), OverlayUi.dp(this@FloatingService, 6))
                setOnClickListener { chat.removeAttachment(i); renderChips() }
            }
            chips.addView(tv, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = OverlayUi.dp(this@FloatingService, 6) })
        }
    }

    private var speakNext = false

    private fun sendChat() {
        if (chat.busy) return
        val typed = chatInput?.text?.toString().orEmpty()
        if (AiRouter.intercept(this, typed)) {
            chatInput?.setText("")
            chatDraft = ""
            return
        }
        val key = AiRouter.keyOrLocal(this)
        if (key.isBlank()) {
            toast("Open ProtoAI and paste your Gemini key first.")
            return
        }
        val text = chatInput?.text?.toString().orEmpty()
        if (!chat.beginUser(text)) return
        chatInput?.setText("")
        chatDraft = ""
        chat.busy = true
        renderChat()
        chatJob?.cancel()
        chatJob = scope.launch {
            val r = try {
                chat.reply(AiRouter.client(this@FloatingService, AiRouter.Origin.GENERAL), Prompts.CHAT_SYSTEM + Evolution.chatSuffix())
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
            r.onSuccess {
                val tidy = Prompts.tidy(it)
                chat.addModel(tidy)
                if (Prefs.history(this@FloatingService)) Library.add(this@FloatingService, "Chat", tidy)
            }.onFailure { chat.addError(it.friendly()) }
            chat.busy = false
            renderChat()
        }
    }

    private fun attachScreen() {
        chatInput?.let { chatDraft = it.text.toString() }
        startScreenTask(Task(Kind.CHAT_ATTACH))
    }

    private fun startPicker() {
        chatInput?.let { chatDraft = it.text.toString() }
        removePanel(keepIdle = true)
        try {
            startActivity(Intent(this, PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't open the file picker: ${t.message}")
            showChat()
        }
    }

    private fun startVoice(purpose: String) {
        chatInput?.let { chatDraft = it.text.toString() }
        removePanel(keepIdle = true)
        try {
            startActivity(
                Intent(this, VoiceActivity::class.java)
                    .putExtra(VoiceActivity.EXTRA_PURPOSE, purpose)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Voice input isn't available: ${t.message}")
            if (purpose == "chat") showChat() else scheduleIdle()
        }
    }

    private fun onVoice(r: VoiceBus.Result) {
        if (bubble == null) return
        when (r.purpose) {
            "evolve" -> { if (r.text.isNotEmpty()) applyEvolve(r.text) else scheduleIdle(); return }
            "vibe" -> { if (r.text.isNotEmpty()) buildVibe(r.text) else scheduleIdle(); return }
            "guide" -> { if (r.text.isNotEmpty()) startGuide(r.text) else scheduleIdle(); return }
        }
        if (r.purpose == "command") {
            if (r.text.isNotEmpty()) handleVoiceCommand(r.text) else scheduleIdle()
            return
        }
        if (r.text.isNotEmpty()) chatDraft = if (chatDraft.isBlank()) r.text else chatDraft.trimEnd() + " " + r.text
        showChat()
    }

    private fun onAttach(e: AttachBus.Event) {
        if (bubble == null) return
        when (e) {
            is AttachBus.Event.Added -> if (!chat.addAttachment(e.attachment)) toast("You can attach up to 6 files.")
            is AttachBus.Event.Failed -> toast(e.message)
            AttachBus.Event.Cancelled -> {}
        }
        showChat()
    }

    private fun handleVoiceCommand(spoken: String) {
        // model-switching commands are answered here, before any LLM is called (works offline)
        if (AiRouter.intercept(this, spoken)) {
            scheduleIdle()
            return
        }
        // "switch to agent mode" / "switch to chat mode" / "switch to auto mode"
        VoiceRouting.handleModeCommand(this, spoken)?.let {
            AiRouter.say(it)
            scheduleIdle()
            return
        }
        if (Regex("(?i)\\bjarvis\\b").containsMatchIn(spoken) &&
            Regex("(?i)(jarvis mode|start jarvis|jarvis on|activate jarvis|enable jarvis|stop jarvis|exit jarvis|jarvis off)").containsMatchIn(spoken)
        ) {
            toggleJarvis(!Regex("(?i)(stop|exit|off|disable)").containsMatchIn(spoken))
            return
        }
        speakNext = true
        val t = spoken.lowercase()
        fun has(vararg w: String) = w.any { t.contains(it) }
        when {
            EVOLVE_REQUEST.containsMatchIn(spoken) -> applyEvolve(spoken)
            has("mini app", "mini-app", "make me an app", "make an app", "build an app", "calculator for", "tip calculator") -> buildVibe(spoken)
            has("x-ray", "xray", "dark pattern", "subscription trap", "hidden charge") -> startXRay()
            has("guide me", "show me how", "help me find", "how do i") -> startGuide(spoken)
            has("reader mode", "reading mode", "focus mode", "distraction free") -> startReader()
            has("translate on screen", "overlay translat") -> startRemix()
            has("rewind", "time travel", "what did i see", "what was that") -> openTimeline()
            has("game hud", "game assistant") -> toggleHud()
            has("pinboard", "pin a note", "my pins") -> showPins()
            has("remind", "alarm", "timer", "calendar", "send email", "send an email") -> openAssist()
            has("live assist", "go live") -> openLive()
            VoiceRouting.classify(this, spoken) == VoiceRouting.Kind.AGENT -> {
                // action phrases drive the phone through the Agent (Kotlin fast-path first, then the AI loop)
                speakNext = false
                ControlService.start(this, spoken, VoiceRouting.needsHome(spoken))
            }
            has("translate") -> startScreenTask(Task(Kind.TRANSLATE))
            has("summar") -> startScreenTask(Task(Kind.SUMMARIZE))
            has("debug", "bug", "fix", "error") -> startScreenTask(Task(Kind.DEBUG))
            has("notes") -> startScreenTask(Task(Kind.DOC_NOTES))
            has("study", "quiz") -> startScreenTask(Task(Kind.DOC_STUDY))
            has("report") -> startScreenTask(Task(Kind.DOC_REPORT))
            has("email", "reply") -> startScreenTask(Task(Kind.DOC_EMAIL))
            has("camera", "photo") -> openLook()
            has("code lab", "compiler") -> openCodeLab()
            has("chat", "talk") -> showChat()
            has("solve", "answer", "explain") -> startScreenTask(Task(Kind.SOLVE))
            VoiceRouting.mode(this) != "chat" && has("whatsapp", "telegram") -> ControlService.start(this, spoken)
            else -> startScreenTask(Task(Kind.ABOUT_SCREEN, spoken))
        }
    }

    private fun continueInChat() {
        val ans = lastAnswer ?: return
        chat.clear()
        val media = lastImage?.let { listOf(GeminiClient.Media(it.mimeType, it.bytes)) } ?: emptyList()
        chat.seed("This is my screen. Help me with it.", media, Prompts.tidy(ans))
        showChat()
    }

    // ---------------------------------------------------------------- answer card
    private fun showAnswer(title: String, text: String, isError: Boolean, showOpenApp: Boolean = false, raw: String? = null) {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, title, if (isError) OverlayUi.ERROR else OverlayUi.TEXT))
        val scroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.26f).toInt())
        scroll.addView(OverlayUi.body(this, text, selectable = true))
        c.addView(scroll, OverlayUi.lp(this, 10))
        if (!isError && !showOpenApp && raw != null) {
            c.addView(OverlayUi.subtitle(this, "Tip: press and hold a word to select it, then drag the handles."), OverlayUi.lp(this, 6))

            c.addView(ResponseTools.actionRow(this, text, title), OverlayUi.lp(this, 8))
            val row1 = OverlayUi.row(this)
            row1.addView(OverlayUi.button(this, "Copy", false) { copy(text) }, OverlayUi.weighted(this))
            var speaking = false
            val listen = OverlayUi.button(this, "🔊 Listen", false) {}
            listen.setOnClickListener {
                if (speaking) {
                    Speaker.stop(); speaking = false; listen.text = "🔊 Listen"
                } else {
                    Speaker.speak(this, text); speaking = true; listen.text = "⏹ Stop"
                }
            }
            row1.addView(listen, OverlayUi.weighted(this, 8))
            row1.addView(OverlayUi.button(this, "💬 More", false) { continueInChat() }, OverlayUi.weighted(this, 8))
            c.addView(row1, OverlayUi.lp(this, 12))
            c.addView(OverlayUi.button(this, "📦  Create file…", true) { showCreate(raw) { showAnswer(title, text, false, raw = raw) } }, OverlayUi.lp(this, 8))
            c.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.lp(this, 8))
        } else {
            val row = OverlayUi.row(this)
            if (showOpenApp) {
                row.addView(OverlayUi.button(this, "Open app", true) { removePanel(); launchApp() }, OverlayUi.weighted(this))
            }
            row.addView(OverlayUi.button(this, "Close", !showOpenApp && isError) { removePanel() }, OverlayUi.weighted(this, if (row.childCount > 0) 8 else 0))
            c.addView(row, OverlayUi.lp(this, 14))
        }
        showPanel(c, focusable = true)
    }

    // ------------------------------------------------------------- create a file
    private fun showCreate(raw: String, onBack: () -> Unit) {
        lastSaved = null
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "Create a file"))
        c.addView(OverlayUi.subtitle(this, "Pick a format. It's saved in your Downloads/ProtoAI folder."), OverlayUi.lp(this, 2))
        val status = OverlayUi.subtitle(this, "")
        status.visibility = View.GONE

        fun fmt(label: String, f: DocExporter.Format, primary: Boolean = false) =
            OverlayUi.button(this, label, primary) { saveDoc(raw, f, status) }
        fun pair(a: View, b: View) {
            val r = OverlayUi.row(this)
            r.addView(a, OverlayUi.weighted(this))
            r.addView(b, OverlayUi.weighted(this, 8))
            c.addView(r, OverlayUi.lp(this, 8))
        }
        pair(fmt("📄 PDF", DocExporter.Format.PDF, true), fmt("📝 Word", DocExporter.Format.DOCX, true))
        pair(fmt("📊 PowerPoint", DocExporter.Format.PPTX, true), fmt("🌐 HTML", DocExporter.Format.HTML))
        pair(fmt("🗒️ Markdown", DocExporter.Format.MD), fmt("📃 Text", DocExporter.Format.TXT))
        c.addView(fmt("🗜️ ZIP of everything", DocExporter.Format.ZIP), OverlayUi.lp(this, 8))
        c.addView(status, OverlayUi.lp(this, 10))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Share", false) {
            lastSaved?.let { DocExporter.share(this, it) } ?: toast("Create a file first.")
        }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "Back", false) { onBack() }, OverlayUi.weighted(this, 8))
        c.addView(row, OverlayUi.lp(this, 10))
        val scroll = MaxHeightScrollView(this, (resources.displayMetrics.heightPixels * 0.6f).toInt())
        scroll.addView(c)
        showPanel(scroll, focusable = false)
    }

    private fun saveDoc(raw: String, format: DocExporter.Format, status: TextView) {
        status.visibility = View.VISIBLE
        status.setTextColor(OverlayUi.SUBTLE)
        status.text = "Creating ${format.ext.uppercase()}…"
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { DocExporter.export(this@FloatingService, raw, format) }
                lastSaved = saved
                status.text = "Saved ✓ ${saved.where}\nTap here to open"
                status.setTextColor(OverlayUi.TEXT)
                status.setOnClickListener { DocExporter.open(this@FloatingService, saved) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                status.text = "Couldn't save: ${t.message ?: t.javaClass.simpleName}"
                status.setTextColor(OverlayUi.ERROR)
            }
        }
    }

    // ------------------------------------------------------------ screen tasks
    private fun startScreenTask(task: Task) {
        // Local models can't see pictures: skip the screenshot and feed them the compact accessibility text instead.
        val textKinds = setOf(Kind.SOLVE, Kind.SUMMARIZE, Kind.TRANSLATE, Kind.ABOUT_SCREEN, Kind.DEBUG, Kind.DOC_NOTES, Kind.DOC_STUDY, Kind.DOC_REPORT, Kind.DOC_EMAIL)
        if (task.kind in textKinds && AiRouter.willUseLocal(this, AiRouter.Origin.GENERAL)) {
            if (ControlService.instance == null) {
                showAnswer(
                    "Local AI needs screen access",
                    "Offline models read the screen as text, not as a picture. Switch on \"ProtoAI control\" in the Agent screen, or say \"go global\" to use Gemini.",
                    true, showOpenApp = true
                )
                return
            }
            removePanel(keepIdle = true)
            scope.launch { runTask(task, null) }
            return
        }
        pending = task
        removePanel(keepIdle = true)
        try {
            startActivity(Intent(this, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            pending = null
            showAnswer("Couldn't start capture", t.message ?: "Android blocked opening the capture screen.", true)
            return
        }
        bubble?.visibility = View.INVISIBLE // keep the bubble out of the screenshot
        layerHost.hide()
        chip.hide()
        hud.setVisible(false)
        setLoading(true)
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(60_000)
            if (pending != null) {
                pending = null
                bubble?.visibility = View.VISIBLE
                hud.setVisible(true)
                setLoading(false)
                showAnswer("Capture timed out", "Android never confirmed screen capture. Tap the bubble and try again.", true)
            }
        }
    }

    private fun onCapture(result: CaptureBus.Result) {
        timeoutJob?.cancel()
        bubble?.visibility = View.VISIBLE
        hud.setVisible(true)
        val task = pending
        pending = null
        if (task == null) {
            (result as? CaptureBus.Result.Success)?.bitmap?.recycle()
            setLoading(false)
            return
        }
        when (result) {
            is CaptureBus.Result.Failure -> {
                setLoading(false)
                if (task.kind == Kind.CHAT_ATTACH) {
                    toast(result.message)
                    showChat()
                } else {
                    showAnswer("Capture failed", result.message, true)
                }
            }
            is CaptureBus.Result.Success ->
                if (task.kind == Kind.CHAT_ATTACH) scope.launch { attachScreenshot(result.bitmap) }
                else scope.launch { runTask(task, result.bitmap) }
        }
    }

    private suspend fun attachScreenshot(bitmap: Bitmap) {
        try {
            val img = withContext(Dispatchers.Default) { ImageOptimizer.optimize(bitmap) }
            if (!chat.addAttachment(Attachment("Screenshot.jpg", img.mimeType, img.bytes, null))) toast("You can attach up to 6 files.")
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            toast("Couldn't attach the screen: ${t.message}")
        }
        setLoading(false)
        showChat()
    }

    private suspend fun runTask(task: Task, bitmap: Bitmap?) {
        setLoading(true)
        try {
            val key = AiRouter.keyOrLocal(this)
            if (key.isBlank()) {
                bitmap?.recycle()
                setLoading(false)
                showAnswer("Add your Gemini key", "Open ProtoAI and paste your Gemini API key in the setup card.", true, showOpenApp = true)
                return
            }
            val image = bitmap?.let { withContext(Dispatchers.Default) { ImageOptimizer.optimize(it) } }
            if (task.kind == Kind.XRAY || task.kind == Kind.READER || task.kind == Kind.REMIX || task.kind == Kind.HUD ||
                task.kind == Kind.VIBE || task.kind == Kind.TIMELINE_SHOT
            ) {
                runVisualTask(task, image)
                return
            }
            val prompt = when (task.kind) {
                Kind.SOLVE -> Prompts.SOLVE
                Kind.SUMMARIZE -> Prompts.SUMMARIZE
                Kind.TRANSLATE -> Prompts.TRANSLATE
                Kind.ABOUT_SCREEN -> Prompts.custom(task.question)
                Kind.DOC_NOTES -> Prompts.DOC_NOTES
                Kind.DOC_STUDY -> Prompts.DOC_STUDY
                Kind.DOC_REPORT -> Prompts.DOC_REPORT
                Kind.DOC_EMAIL -> Prompts.DOC_EMAIL
                Kind.DEBUG -> Prompts.DEBUG
                Kind.CHAT_ATTACH, Kind.XRAY, Kind.READER, Kind.REMIX, Kind.HUD, Kind.VIBE, Kind.TIMELINE_SHOT -> Prompts.SOLVE
            }
            val isDoc = task.kind.name.startsWith("DOC_")
            val result = AiRouter.client(this, AiRouter.Origin.GENERAL).generate(
                prompt = prompt,
                system = if (isDoc) Prompts.DOC_SYSTEM else Prompts.SYSTEM,
                image = image?.bytes,
                mimeType = image?.mimeType,
                thinkingLevel = if (task.kind == Kind.SOLVE || task.kind == Kind.DEBUG) "medium" else null,
                maxOutputTokens = if (isDoc) 8192 else 4096,
                needsScreen = image == null,
                localSystem = Prompts.LOCAL_SYSTEM
            )
            setLoading(false)
            val title = when (task.kind) {
                Kind.SOLVE -> "Solution"
                Kind.SUMMARIZE -> "Summary"
                Kind.TRANSLATE -> "Translation"
                Kind.DEBUG -> "Code check"
                Kind.DOC_NOTES, Kind.DOC_STUDY, Kind.DOC_REPORT, Kind.DOC_EMAIL -> "Document ready"
                else -> "Answer"
            }
            result.fold(
                onSuccess = { raw ->
                    lastImage = image
                    lastAnswer = raw
                    if (Prefs.history(this)) Library.add(this, title, raw)
                    showAnswer(title, Prompts.tidy(raw), false, raw = raw)
                    if (speakNext && AiRouter.lastWasLocal) Speaker.speak(this, Prompts.tidy(raw).take(600))
                    speakNext = false
                },
                onFailure = { showAnswer("Couldn't get an answer", it.friendly(), true) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            setLoading(false)
            showAnswer("Something went wrong", t.message ?: t.javaClass.simpleName, true)
        }
    }

    // ======================================================================== Batch 1: Evolve, X-Ray, Reader, Remix, HUD, Vibe, Pins, Guide, Bridge
    private fun screenW() = resources.displayMetrics.widthPixels
    private fun screenH() = resources.displayMetrics.heightPixels

    /** Rebuilds the bubble with the current Evolution / theme values, without restarting the service. */
    private fun reloadUi() {
        if (bubble == null || pending != null) return
        closeSidebar(animate = false)
        removePanel(keepIdle = true)
        arc?.destroy()
        arc = null
        bubble = null
        minimized = false
        addBubble()
    }

    private fun clearLayers() {
        layerHost.hide()
        chip.hide()
        xrayReport = null
    }

    private fun requireAccessibility(): ControlService? {
        val svc = ControlService.instance
        if (svc == null) {
            showAnswer(
                "Switch on screen access",
                "This tool reads the text on your screen through Accessibility. Open ProtoAI, go to Agent, and switch on \"ProtoAI control\" (on Android 13+ first allow restricted settings for ProtoAI in App info).",
                true, showOpenApp = true
            )
        }
        return svc
    }

    // ---- Feature #42: Self-Mutating App
    private fun startShake() {
        shake?.stop()
        shake = ShakeDetector { scope.launch { if (panel == null) showEvolve() } }.also { it.start(this) }
    }

    private fun showEvolve() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "🧬 Evolve ProtoAI"))
        c.addView(OverlayUi.subtitle(this, "Say or type a change. It is applied live, no restart."), OverlayUi.lp(this, 2))
        val input = OverlayUi.input(this, "e.g. make buttons larger and purple when I'm coding")
        c.addView(input, OverlayUi.lp(this, 8))
        fun chipBtn(label: String, request: String) =
            OverlayUi.button(this, label, false) { applyEvolve(request) }
        val ex1 = OverlayUi.row(this)
        ex1.addView(chipBtn("Bigger bubble", "Make the floating bubble and buttons larger"), OverlayUi.weighted(this))
        ex1.addView(chipBtn("Purple in code", "Switch to a purple theme when I'm coding"), OverlayUi.weighted(this, 6))
        c.addView(ex1, OverlayUi.lp(this, 8))
        val ex2 = OverlayUi.row(this)
        ex2.addView(chipBtn("Bigger text", "Make the text in the floating panels larger"), OverlayUi.weighted(this))
        ex2.addView(chipBtn("Calm & compact", "Make the sidebar and panels smaller with a calm dark blue palette"), OverlayUi.weighted(this, 6))
        c.addView(ex2, OverlayUi.lp(this, 6))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Apply", true) {
            val t = input.text.toString().trim()
            if (t.isNotEmpty()) applyEvolve(t) else toast("Type a change first")
        }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "🎤", false) { startVoice("evolve") }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        val row2 = OverlayUi.row(this)
        row2.addView(OverlayUi.button(this, "Undo", false) {
            if (Evolution.undo(this)) toast("Undone") else toast("Nothing to undo")
        }, OverlayUi.weighted(this))
        row2.addView(OverlayUi.button(this, "Reset all", false) { Evolution.reset(this); toast("Back to default") }, OverlayUi.weighted(this, 6))
        c.addView(row2, OverlayUi.lp(this, 6))
        val shakeOn = Prefs.evolveShake(this)
        c.addView(OverlayUi.button(this, if (shakeOn) "Shake to open: ON (tap to turn off)" else "Shake to open: OFF (tap to turn on)", false) {
            val now = !Prefs.evolveShake(this)
            Prefs.setEvolveShake(this, now)
            if (now) startShake() else { shake?.stop(); shake = null }
            showEvolve()
        }, OverlayUi.lp(this, 6))
        val hist = Evolution.history().takeLast(3).reversed()
        if (hist.isNotEmpty()) {
            c.addView(OverlayUi.subtitle(this, "Recent: " + hist.joinToString(" · ") { it.label }), OverlayUi.lp(this, 8))
        }
        c.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.lp(this, 8))
        showPanel(c, focusable = true)
    }

    private fun applyEvolve(request: String) {
        removePanel(keepIdle = true)
        setLoading(true)
        scope.launch {
            try {
                val r = Evolution.mutate(this@FloatingService, request)
                setLoading(false)
                r.fold(
                    onSuccess = { m ->
                        chip.show(
                            "🧬 " + Evolution.describe(m),
                            listOf(
                                "Undo" to { Evolution.undo(this@FloatingService); chip.hide() },
                                "Keep" to { chip.hide() }
                            )
                        )
                    },
                    onFailure = { showAnswer("Couldn't change the app", it.friendly(), true) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                setLoading(false)
                showAnswer("Couldn't change the app", t.message ?: t.javaClass.simpleName, true)
            }
        }
    }

    // ---- Feature #3: X-Ray
    private fun startXRay() {
        val svc = ControlService.instance
        val read = svc?.readScreen(220)
        if (read == null || read.nodes.size < 3) {
            startScreenTask(Task(Kind.XRAY))
            return
        }
        removePanel(keepIdle = true)
        setLoading(true)
        scope.launch {
            try {
                val r = XRay.scan(this@FloatingService, read)
                setLoading(false)
                r.fold(
                    onSuccess = { showXRay(it) },
                    onFailure = { showAnswer("X-Ray failed", it.friendly(), true) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                setLoading(false)
                showAnswer("X-Ray failed", t.message ?: t.javaClass.simpleName, true)
            }
        }
    }

    private fun showXRay(report: XRay.Report) {
        xrayReport = report
        if (report.findings.isEmpty()) {
            layerHost.hide()
            chip.show("🛡 X-Ray: ${report.summary.ifBlank { "No dark patterns found on this screen." }}", listOf("OK" to { clearLayers() }))
            return
        }
        layerHost.show(XRay.marks(report), pulse = true)
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (report.read != null && report.fixableCount > 0) {
            actions.add("Untick ${report.fixableCount}" to {
                val n = XRay.uncheckTraps(report)
                toast(if (n > 0) "Unticked $n pre-ticked option(s)" else "Couldn't untick them. Do it by hand.")
                clearLayers()
            })
        }
        if (report.read != null && report.declineIndex >= 0) {
            actions.add("Decline" to {
                if (!XRay.clickDecline(report)) toast("Couldn't tap it. Do it by hand.")
                clearLayers()
            })
        }
        actions.add("Clear" to { clearLayers() })
        chip.show("🛡 ${report.findings.size} trap(s): ${report.summary}".take(220), actions)
    }

    // ---- Feature #5: Reality Remix (Reader + translate in place)
    private fun startReader() {
        val svc = ControlService.instance
        if (svc == null) {
            startScreenTask(Task(Kind.READER))
            return
        }
        removePanel(keepIdle = true)
        setLoading(true)
        scope.launch {
            try {
                val text = svc.readScrolling(6)
                if (text.trim().length < 80) {
                    setLoading(false)
                    startScreenTask(Task(Kind.READER))
                    return@launch
                }
                val r = Remix.reader(this@FloatingService, text, null, null)
                setLoading(false)
                r.fold(
                    onSuccess = { showReader(it) },
                    onFailure = { showAnswer("Reader failed", it.friendly(), true) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                setLoading(false)
                showAnswer("Reader failed", t.message ?: t.javaClass.simpleName, true)
            }
        }
    }

    private fun showReader(doc: Remix.ReaderDoc) {
        reader.show(doc.title, doc.body) { scheduleIdle() }
    }

    private fun startRemix() {
        val svc = ControlService.instance
        val read = svc?.readScreen(220)
        if (read == null || read.nodes.count { it.label.length > 1 } < 3) {
            startScreenTask(Task(Kind.REMIX))
            return
        }
        removePanel(keepIdle = true)
        setLoading(true)
        scope.launch {
            try {
                val r = Remix.translateNodes(this@FloatingService, read.nodes)
                setLoading(false)
                r.fold(
                    onSuccess = { showRemix(it) },
                    onFailure = { showAnswer("Translate failed", it.friendly(), true) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                setLoading(false)
                showAnswer("Translate failed", t.message ?: t.javaClass.simpleName, true)
            }
        }
    }

    private fun showRemix(blocks: List<Remix.Block>) {
        if (blocks.isEmpty()) {
            chip.show("Nothing to translate here (already in ${Remix.targetLanguage()}?).", listOf("OK" to { clearLayers() }))
            return
        }
        layerHost.show(Remix.marks(blocks), pulse = false)
        chip.show("🈯 Translated into ${Remix.targetLanguage()}. Scrolling or switching apps clears it.", listOf("Clear" to { clearLayers() }))
    }

    // ---- Feature #6: Game HUD
    private fun toggleHud() {
        if (hud.isShowing) {
            hud.hide()
            layerHost.hide()
            return
        }
        showHudChip("🎮 Game HUD is on. Open your game, then tap Analyze.")
    }

    private fun showHudChip(text: String) {
        hud.show(
            text.take(240),
            listOf(
                "Analyze" to { startScreenTask(Task(Kind.HUD, "")) },
                "Off" to { hud.hide(); layerHost.hide() }
            ),
            bottomDp = 150
        )
    }

    // ---- Feature #7: Vibe-to-App
    private fun startVibe() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "✨ Vibe-to-App"))
        c.addView(OverlayUi.subtitle(this, "Describe a tiny tool. It appears as a floating window."), OverlayUi.lp(this, 2))
        val input = OverlayUi.input(this, "e.g. tip splitter for 4 people, or a unit converter")
        c.addView(input, OverlayUi.lp(this, 8))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Build", true) {
            val t = input.text.toString().trim()
            if (t.isNotEmpty()) buildVibe(t) else toast("Describe the app first")
        }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "🎤", false) { startVoice("vibe") }, OverlayUi.weighted(this, 6))
        row.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        showPanel(c, focusable = true)
    }

    private fun buildVibe(request: String, image: ImageOptimizer.Optimized? = null) {
        removePanel(keepIdle = true)
        setLoading(true)
        scope.launch {
            try {
                val screenText = ControlService.instance?.readScreen(80)?.plainText(3000).orEmpty()
                val r = VibeApp.build(this@FloatingService, request, screenText, image?.bytes, image?.mimeType)
                setLoading(false)
                r.fold(
                    onSuccess = { b ->
                        showMini(request.take(28), b.html)
                        if (b.notes.isNotBlank()) toast(b.notes.take(160))
                    },
                    onFailure = { showAnswer("Couldn't build the app", it.friendly(), true) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                setLoading(false)
                showAnswer("Couldn't build the app", t.message ?: t.javaClass.simpleName, true)
            }
        }
    }

    private fun showMini(title: String, html: String) {
        if (miniApps.size >= 3) miniApps.removeAt(0).hide()
        val m = MiniAppOverlay(this)
        miniApps.add(m)
        m.show(title, html) {
            m.hide()
            miniApps.remove(m)
        }
    }

    // ---- Feature #9: Pinboard (screen pins appear when you open the matching app/page)
    private var pinSig = ""

    private fun refreshPins(pkgIn: String? = null) {
        if (bubble == null) return
        val pkg = pkgIn ?: ControlService.foregroundPkg.value
        if (pkg.isBlank() || pkg == packageName || pinHiddenFor == pkg || !Pinboard.hasScreenPinsFor(this, pkg)) {
            if (pinSig.isNotEmpty()) { pinCard.hide(); pinSig = "" }
            return
        }
        val screenText = ControlService.instance?.readScreen(60)?.plainText(3000).orEmpty()
        val pins = Pinboard.forScreen(this, pkg, screenText)
        if (pins.isEmpty()) {
            if (pinSig.isNotEmpty()) { pinCard.hide(); pinSig = "" }
            return
        }
        val sig = pins.joinToString(";") { p -> "${p.id}:" + p.items.joinToString("") { if (it.done) "1" else "0" } }
        if (sig == pinSig) return
        pinSig = sig
        pinCard.show(
            pins,
            onToggle = { id, index, done -> Pinboard.setDone(this, id, index, done) },
            onHide = { pinHiddenFor = pkg; pinSig = ""; pinCard.hide() }
        )
    }

    private fun showPins() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "📌 Pinboard"))
        val count = Pinboard.all(this).size
        c.addView(OverlayUi.subtitle(this, "$count pin(s). Notes pinned to an app appear when you open it."), OverlayUi.lp(this, 2))
        c.addView(OverlayUi.button(this, "Pin a note to the current app", true) { showPinCreate() }, OverlayUi.lp(this, 8))
        c.addView(OverlayUi.button(this, "Show pins for this app again", false) {
            pinHiddenFor = ""
            pinSig = ""
            removePanel(keepIdle = true)
            refreshPins()
            scheduleIdle()
        }, OverlayUi.lp(this, 6))
        c.addView(OverlayUi.button(this, "Open full Pinboard", false) { openPinboard() }, OverlayUi.lp(this, 6))
        c.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.lp(this, 6))
        showPanel(c, focusable = false)
    }

    private fun showPinCreate() {
        val pkg = ControlService.lastExternalPkg.value.ifBlank { ControlService.foregroundPkg.value }
        val label = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "Pin to $label".take(40)))
        val title = OverlayUi.input(this, "Title (e.g. Groceries)")
        val items = OverlayUi.input(this, "One item per line")
        items.minLines = 3
        val keyword = OverlayUi.input(this, "Only on pages containing… (optional)")
        c.addView(title, OverlayUi.lp(this, 8))
        c.addView(items, OverlayUi.lp(this, 6))
        c.addView(keyword, OverlayUi.lp(this, 6))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Save pin", true) {
            val t = title.text.toString().trim().ifBlank { "Note" }
            val list = Pinboard.parseItems(items.text.toString())
            if (pkg.isBlank() || list.isEmpty()) {
                toast("Open an app first and add at least one line")
            } else {
                Pinboard.add(
                    this, Pinboard.Pin(
                        System.currentTimeMillis(), Pinboard.SCREEN, t, pkg,
                        keyword.text.toString().trim(), list, "", label, null
                    )
                )
                pinHiddenFor = ""
                pinSig = ""
                removePanel(keepIdle = true)
                toast("Pinned")
                refreshPins(pkg)
                scheduleIdle()
            }
        }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "Back", false) { showPins() }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        showPanel(c, focusable = true)
    }

    // ---- Feature #4: Screen Co-Op guide
    private fun showGuide() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "🧭 Guide me"))
        c.addView(OverlayUi.subtitle(this, "Tell me what you want to do. I'll circle where to tap, step by step. You do the tapping."), OverlayUi.lp(this, 2))
        val input = OverlayUi.input(this, "e.g. turn on dark mode")
        c.addView(input, OverlayUi.lp(this, 8))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Start", true) {
            val t = input.text.toString().trim()
            if (t.isNotEmpty()) startGuide(t) else toast("Say what you want to do")
        }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "🎤", false) { startVoice("guide") }, OverlayUi.weighted(this, 6))
        row.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        showPanel(c, focusable = true)
    }

    private fun startGuide(goal: String) {
        removePanel(keepIdle = true)
        val svc = requireAccessibility() ?: return
        svc.startGuide(goal)
    }

    // ---- Feature #2: Instant API Bridge
    private fun showBridge() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "🌉 Instant API Bridge"))
        c.addView(OverlayUi.subtitle(this, "Turns the list or table on this screen into rows. Highlight text first to limit it, or leave it to read the whole screen."), OverlayUi.lp(this, 2))
        c.addView(OverlayUi.button(this, "Read this screen into a table", true) { runBridge() }, OverlayUi.lp(this, 8))
        c.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.lp(this, 6))
        showPanel(c, focusable = false)
    }

    private fun runBridge() {
        val svc = requireAccessibility() ?: return
        val read = svc.readScreen(220)
        if (read == null) {
            toast("Couldn't read the screen. Try again.")
            return
        }
        removePanel(keepIdle = true)
        setLoading(true)
        scope.launch {
            try {
                val r = Bridge.extract(this@FloatingService, read, "")
                setLoading(false)
                r.fold(
                    onSuccess = { t ->
                        if (t.isEmpty) showAnswer("No table found", "I couldn't find rows on this screen.", true)
                        else showBridgePreview(t)
                    },
                    onFailure = { showAnswer("Bridge failed", it.friendly(), true) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                CrashLogger.write(this@FloatingService, t)
                setLoading(false)
                showAnswer("Bridge failed", t.message ?: t.javaClass.simpleName, true)
            }
        }
    }

    private fun showBridgePreview(table: Bridge.Table) {
        copy(Bridge.toTsv(table))
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "🌉 ${table.rows.size} row(s) copied"))
        val preview = buildString {
            if (table.headers.isNotEmpty()) append(table.headers.joinToString(" | ")).append('\n')
            table.rows.take(8).forEach { append(it.joinToString(" | ")).append('\n') }
            if (table.rows.size > 8) append("… and ${table.rows.size - 8} more")
        }
        val scroll = MaxHeightScrollView(this, (screenH() * 0.3f).toInt())
        scroll.addView(OverlayUi.body(this, preview.trim(), selectable = true))
        c.addView(scroll, OverlayUi.lp(this, 6))
        c.addView(OverlayUi.subtitle(this, "It is on your clipboard as tab-separated text (pastes straight into Sheets)."), OverlayUi.lp(this, 6))
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Fill Sheets", true) {
            removePanel(keepIdle = true)
            ControlService.start(this, Bridge.goalFor(table, "Google Sheets"), true, ControlService.MODE_BRIDGE)
        }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "Fill Notes", false) {
            removePanel(keepIdle = true)
            ControlService.start(this, Bridge.goalFor(table, "Notes"), true, ControlService.MODE_BRIDGE)
        }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        c.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.lp(this, 6))
        showPanel(c, focusable = false)
    }

    // ---- shortcuts into full screens
    private fun openTimeline() = launchScreen(com.screenai.assistant.TimelineActivity::class.java, "Rewind")
    private fun openPinboard() = launchScreen(com.screenai.assistant.PinboardActivity::class.java, "Pinboard")
    private fun openNegotiator() = showNegotiator()

    /** Feature #8: starts the Negotiator / Form-Filler on whatever chat or form is on screen right now. */
    private fun showNegotiator() {
        val c = OverlayUi.card(this)
        c.addView(OverlayUi.title(this, "🤝 Negotiator"))
        c.addView(OverlayUi.subtitle(this, "Open the support chat or form first. I'll use your profile and notes, and ask before the first message and any final submit."), OverlayUi.lp(this, 2))
        for (preset in Negotiator.PRESETS) {
            c.addView(OverlayUi.button(this, preset.title, false) {
                removePanel(keepIdle = true)
                if (ControlService.instance == null) {
                    requireAccessibility()
                } else {
                    ControlService.start(this, preset.goal, false, ControlService.MODE_NEGOTIATOR, 50)
                }
            }, OverlayUi.lp(this, 6))
        }
        val row = OverlayUi.row(this)
        row.addView(OverlayUi.button(this, "Files and notes", false) { launchScreen(com.screenai.assistant.AgentActivity::class.java, "Agent") }, OverlayUi.weighted(this))
        row.addView(OverlayUi.button(this, "Close", false) { removePanel() }, OverlayUi.weighted(this, 6))
        c.addView(row, OverlayUi.lp(this, 8))
        showPanel(c, focusable = false)
    }

    // ---- screenshot-based variants of the tools above
    private suspend fun runVisualTask(task: Task, image: ImageOptimizer.Optimized?) {
        try {
            if (image == null) {
                setLoading(false)
                showAnswer("No screenshot", "Android didn't give me a picture of the screen.", true)
                return
            }
            val w = screenW()
            val h = screenH()
            when (task.kind) {
                Kind.XRAY -> {
                    val r = XRay.scanImage(this, image.bytes, image.mimeType, w, h)
                    setLoading(false)
                    r.fold({ showXRay(it) }, { showAnswer("X-Ray failed", it.friendly(), true) })
                }
                Kind.READER -> {
                    val r = Remix.reader(this, "", image.bytes, image.mimeType)
                    setLoading(false)
                    r.fold({ showReader(it) }, { showAnswer("Reader failed", it.friendly(), true) })
                }
                Kind.REMIX -> {
                    val r = Remix.translateImage(this, image.bytes, image.mimeType, w, h)
                    setLoading(false)
                    r.fold({ showRemix(it) }, { showAnswer("Translate failed", it.friendly(), true) })
                }
                Kind.HUD -> {
                    val r = GameHud.analyze(this, image.bytes, image.mimeType, task.question)
                    setLoading(false)
                    r.fold(
                        onSuccess = { rep ->
                            layerHost.show(GameHud.marks(rep, w, h), pulse = true)
                            showHudChip("🎮 ${rep.game.ifBlank { "Game" }}: ${rep.summary}")
                        },
                        onFailure = { showAnswer("Game HUD failed", it.friendly(), true) }
                    )
                }
                Kind.VIBE -> {
                    setLoading(false)
                    buildVibe(task.question, image)
                }
                else -> {
                    val key = AiRouter.keyOrLocal(this)
                    val caption = AiRouter.client(this, AiRouter.Origin.GENERAL).generate(
                        prompt = "In under 14 words, say what is on this phone screen (app, page, key content). Plain text only.",
                        system = Prompts.SYSTEM,
                        image = image.bytes,
                        mimeType = image.mimeType,
                        maxOutputTokens = 120
                    ).getOrDefault("Screenshot").trim().ifBlank { "Screenshot" }
                    withContext(Dispatchers.Default) {
                        ScreenMemory.addManual(this@FloatingService, ControlService.instance?.readScreen(), caption, anchorThumb(image.bytes))
                    }
                    setLoading(false)
                    toast("Saved to Rewind: $caption")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            setLoading(false)
            showAnswer("Something went wrong", t.message ?: t.javaClass.simpleName, true)
        }
    }

    // ------------------------------------------------------------------ helpers
    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ProtoAI", text))
        toast("Copied")
    }

    private fun launchApp() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, FloatingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, Channels.OVERLAY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("ProtoAI is on")
            .setContentText("Tap the ✦ bubble in any app. Nothing is captured until you choose an action.")
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Turn off", stop)
            .build()
    }

    override fun onDestroy() {
        _running.value = false
        instance = null
        dying = true
        jarvis?.stop()
        jarvis = null
        pulse?.cancel()
        jarvisPill?.let { runCatching { wm.removeView(it) } }
        jarvisPill = null
        wake?.stop()
        wake = null
        Speaker.stop()
        timeoutJob?.cancel()
        idleJob?.cancel()
        chatJob?.cancel()
        closeSidebar(animate = false)
        shake?.stop()
        shake = null
        layerHost.hide()
        chip.hide()
        hud.hide()
        reader.hide()
        pinCard.hide()
        miniApps.forEach { it.hide() }
        miniApps.clear()
        scope.cancel()
        removePanel(keepIdle = true)
        arc?.destroy()
        arc = null
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        StartWidget.refresh(this)
        super.onDestroy()
    }

    /** Hides the bubble, sidebar, panels and the Jarvis pill (e.g. right before the screen is locked), and brings the bubble back a few seconds later. */
    private fun hideOverlaysNow() {
        removePanel()
        closeSidebar(animate = false)
        jarvisPill?.let { runCatching { wm.removeView(it) } }
        jarvisPill = null
        arc?.collapse(false)
        arc?.closeDial(false)
        arc?.hideMiniChat()
        bubble?.visibility = View.INVISIBLE
        Handler(Looper.getMainLooper()).postDelayed({ bubble?.visibility = View.VISIBLE }, 6000L)
    }

    companion object {
        @Volatile private var instance: FloatingService? = null

        /** Called by the scheduler before it locks the phone. */
        fun hideForLock() {
            instance?.hideOverlaysNow()
        }

        const val ACTION_STOP = "com.screenai.assistant.STOP"
        const val ACTION_PIN_MINIAPP = "com.screenai.assistant.PIN_MINIAPP"
        const val EXTRA_HTML = "html"
        const val EXTRA_TITLE = "title"
        private val EVOLVE_REQUEST = Regex(
            "(?i)\\b(make|change|switch|turn|set|increase|decrease|enlarge|shrink|bigger|larger|smaller)\\b.*\\b(bubble|buttons?|sidebar|panels?|theme|colou?rs?|font|corners?|floating|overlay|icons?)\\b"
        )
        private const val NOTIF_ID = 2001
        private const val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, FloatingService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingService::class.java))
        }

        /** Feature #7: pins a generated mini-app as a floating window (starts the bubble if needed). */
        fun pinMiniApp(context: Context, title: String, html: String) {
            val i = Intent(context, FloatingService::class.java).setAction(ACTION_PIN_MINIAPP)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_HTML, html.take(250_000))
            ContextCompat.startForegroundService(context, i)
        }
    }
}
