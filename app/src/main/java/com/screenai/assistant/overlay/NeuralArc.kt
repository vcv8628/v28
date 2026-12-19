package com.screenai.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.screenai.assistant.ChatSession
import com.screenai.assistant.CrashLogger
import com.screenai.assistant.JarvisState
import com.screenai.assistant.Prefs
import com.screenai.assistant.ai.AiRouter
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.local.LocalEngine
import com.screenai.assistant.local.Slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** The latest line Jarvis heard or said. The command deck shows it in its transcript ticker. */
object ArcTicker {
    @Volatile var text: String = ""
}

/**
 * Neural Command OS — four floating surfaces in one class:
 *  A. Magnetic Edge Spine (idle)         B. Command Matrix Deck (tap the spine)
 *  C. Classic Bubble + Mini-Workspace     D. the agent's auto-dodging task pill (lives in ControlService)
 *
 * Crash rules (these fix the "Handler.post on a null object" NPE): never use a View's own `handler` / `post` — the single
 * [mainHandler] below is used instead; every WindowManager call and touch handler is wrapped in try/catch; animators only run
 * once the view is attached and are cancelled on detach and in [destroy].
 */
class NeuralArc(
    private val ctx: Context,
    private val wm: WindowManager,
    private val scope: CoroutineScope,
    private val cb: Callbacks
) {
    interface Callbacks {
        /** Runs a tool by id (solve, summary, translate, debug, look, xray, pin, doc, capture, chat, more, jarvis, wake, screen, settings, ask:<prompt>). */
        fun run(id: String)
        fun isOn(id: String): Boolean
        fun foregroundPkg(): String
        /** Closes the classic popup grid window, so only one overlay is on screen at a time. */
        fun closePanel() {}
    }

    private val d = ctx.resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val animators = ArrayList<Animator>()
    private fun screenW() = ctx.resources.displayMetrics.widthPixels
    private fun screenH() = ctx.resources.displayMetrics.heightPixels
    private val sc get() = ArcStyle.sc()

    var jarvisState: JarvisState = JarvisState.OFF
        private set
    private var busy = false
    private var onRight = when (ArcStyle.dock) { 0 -> true; 1 -> false; else -> Prefs.getText(ctx, "arc_side", "R") != "L" }
    private var phase = 0f
    private var phaseAnim: ValueAnimator? = null
    private var bubbleMode = false
    var expanded = false
        private set
    private var dead = false
    private var panelOpen = false
    private var hiddenAway = false

    /** The one active floating surface (see [OverlayMode]). Derived from what is actually on screen, so it can never get out of sync. */
    val mode: OverlayMode
        get() = when {
            hiddenAway || dead -> OverlayMode.HIDDEN
            dialUi?.isOpen == true -> OverlayMode.DIAL
            chatCard != null -> OverlayMode.MINI_WORKSPACE
            deck != null || panelOpen -> OverlayMode.GRID
            else -> OverlayMode.BUBBLE
        }

    private val dialUi: WatchDial? by lazy {
        try {
            WatchDial(ctx, wm, object : WatchDial.Host {
                override fun runTool(id: String) { if (!dead) cb.run(id) }
                override fun openGrid() { if (!dead) cb.run("more") }
                override fun openMini() { if (!dead) showMiniChat() }
                override fun brainLabel(): String = this@NeuralArc.brainLabel()
                override fun closed() { if (!dead) { updatePhase(); scheduleDim() } }
            })
        } catch (t: Throwable) { null }
    }

    /** The window root for the spine and for the bubble. FloatingService keeps it as `bubble`, so hiding it for a screenshot hides both. */
    val host = FrameLayout(ctx)
    val spineParams: WindowManager.LayoutParams
    private val spine = SpineView(ctx)
    private val orb = OrbView(ctx)
    private var deck: FrameLayout? = null
    private var deckCard: View? = null
    private var chatCard: View? = null
    private var dismissZone: TextView? = null
    private val miniSession = ChatSession()
    private var flashView: TextView? = null
    private var flashRun: Runnable? = null
    private var eventsJob: Job? = null
    private val dimRun = Runnable { dimNow() }

    init {
        val h = (ArcStyle.spineH(d) + 36 * d).toInt()
        val savedY = Prefs.getText(ctx, "arc_y", "").toIntOrNull() ?: (screenH() / 3)
        spineParams = WindowManager.LayoutParams(
            (ArcStyle.spineW(d) + 18 * d).toInt(), h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or (if (onRight) Gravity.END else Gravity.START)
            x = 0
            y = savedY.coerceIn(0, (screenH() - h).coerceAtLeast(0))
        }
        host.addView(spine, FrameLayout.LayoutParams(-1, -1))
        host.addView(orb, FrameLayout.LayoutParams(-1, -1))
        orb.visibility = View.GONE
        eventsJob = scope.launch { AiRouter.events.collect { refresh() } }
    }

    // ------------------------------------------------------------------ safe window helpers
    private inline fun safe(block: () -> Unit) {
        try { block() } catch (t: Throwable) { try { CrashLogger.write(ctx, t) } catch (_: Throwable) {} }
    }

    private fun addWin(v: View, lp: WindowManager.LayoutParams): Boolean =
        try { wm.addView(v, lp); true } catch (t: Throwable) { false }

    private fun updWin(v: View, lp: WindowManager.LayoutParams) {
        try { if (v.isAttachedToWindow) wm.updateViewLayout(v, lp) } catch (t: Throwable) { }
    }

    private fun remWin(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (t: Throwable) { }
    }

    /** Runs [block] once the view is attached (immediately when it already is). */
    private fun whenAttached(v: View, block: () -> Unit) {
        if (v.isAttachedToWindow) { safe(block); return }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { view.removeOnAttachStateChangeListener(this); if (!dead) safe(block) }
            override fun onViewDetachedFromWindow(view: View) { view.removeOnAttachStateChangeListener(this) }
        })
    }

    /** Value animation that only runs while [v] is attached; with "Instant" feel (or a detached view) it jumps straight to the end. */
    private fun runAnim(from: Float, to: Float, ms: Long, ip: Interpolator, v: View, update: (Float) -> Unit, end: (() -> Unit)? = null) {
        if (dead) return
        if (ms <= 0L || !v.isAttachedToWindow) {
            safe { update(to) }
            if (end != null) safe(end)
            return
        }
        val a = ValueAnimator.ofFloat(from, to)
        a.duration = ms
        a.interpolator = ip
        a.addUpdateListener { va -> if (!dead && v.isAttachedToWindow) safe { update(va.animatedValue as Float) } }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                animators.remove(animation)
                if (!cancelled && !dead && end != null) safe(end)
            }
        })
        animators.add(a)
        a.start()
    }

    private fun buzz(v: View, type: Int = HapticFeedbackConstants.VIRTUAL_KEY) {
        val lv = ArcStyle.hapticLevel
        if (lv > 0) try {
            v.performHapticFeedback(when (lv) { 1 -> HapticFeedbackConstants.CLOCK_TICK; 3 -> HapticFeedbackConstants.LONG_PRESS; else -> type })
        } catch (t: Throwable) { }
    }

    // ------------------------------------------------------------------ public API
    fun show() {
        if (dead) return
        addWin(host, spineParams)
        updatePhase()
        scheduleDim()
    }

    fun destroy() {
        dead = true
        eventsJob?.cancel()
        try { phaseAnim?.cancel() } catch (t: Throwable) { }
        phaseAnim = null
        for (a in ArrayList(animators)) try { a.cancel() } catch (t: Throwable) { }
        animators.clear()
        mainHandler.removeCallbacksAndMessages(null)
        try { dialUi?.destroy() } catch (t: Throwable) { }
        remWin(deck); deck = null; deckCard = null
        remWin(chatCard); chatCard = null
        remWin(dismissZone); dismissZone = null
        remWin(flashView); flashView = null
        remWin(host)
    }

    fun setJarvisState(st: JarvisState) {
        jarvisState = st
        updatePhase()
        refresh()
    }

    /** True while an assistant request is running (the spine pulses). */
    fun setBusy(b: Boolean) {
        busy = b
        updatePhase()
    }

    fun refresh() {
        if (dead) return
        safe { spine.invalidate(); orb.invalidate() }
    }

    /** Spine / bubble tap: opens whichever UI the Studio's Overlay Style selects. */
    fun toggleFan() {
        when (mode) {
            OverlayMode.DIAL -> { closeDial(true); return }
            OverlayMode.GRID -> { if (expanded) collapse(true) else cb.closePanel(); return }
            OverlayMode.MINI_WORKSPACE -> { hideMiniChat(); return }
            else -> {}
        }
        if (ArcStyle.overlayStyle == ArcStyle.STYLE_CLASSIC) { if (bubbleMode) showMiniChat() else expand() } else openDial()
    }

    /** The classic popup grid is opening: park the deck, the dial and the mini workspace so nothing is stacked or ghosted. */
    fun enterGrid() {
        panelOpen = true
        closeDial(false)
        collapse(false)
        hideMiniChat()
    }

    /** The classic popup grid was dismissed. */
    fun panelClosed() { panelOpen = false; if (!dead) scheduleDim() }

    fun hideAway(hide: Boolean) {
        hiddenAway = hide
        host.visibility = if (hide) View.INVISIBLE else View.VISIBLE
    }

    fun closeDial(animated: Boolean) { try { dialUi?.close(animated) } catch (t: Throwable) { } }

    fun openDial() {
        if (dead) return
        safe {
            cb.closePanel()
            collapse(false)
            hideMiniChat()
            mainHandler.removeCallbacks(dimRun)
            host.alpha = 1f
            val hubY = spineParams.y + spineParams.height / 2
            val right = if (bubbleMode) spineParams.x + spineParams.width / 2 >= screenW() / 2 else onRight
            dialUi?.open(hubY, right)
        }
    }

    /** A crisp floating pill at the top of the screen (default 1 second). */
    @SuppressLint("SetTextI18n")
    fun flash(text: String, ms: Long = 1000L) {
        if (dead) return
        safe {
            flashRun?.let { mainHandler.removeCallbacks(it) }
            remWin(flashView)
            val tv = TextView(ctx).apply {
                this.text = text
                textSize = 13f
                setTextColor(0xFFE8ECF5.toInt())
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                background = GradientDrawable().apply {
                    setColor(0xE6111622.toInt()); cornerRadius = 20 * d
                    setStroke((1 * d).toInt().coerceAtLeast(1), 0x6600E5FF)
                }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (64 * d).toInt() }
            if (!addWin(tv, lp)) return
            flashView = tv
            val r = Runnable { remWin(tv); if (flashView === tv) flashView = null }
            flashRun = r
            mainHandler.postDelayed(r, ms)
        }
    }

    // ------------------------------------------------------------------ brain helpers
    private fun isLocal(): Boolean = AiRouter.willUseLocal(ctx, AiRouter.Origin.GENERAL)

    private fun localSlot(): Slot? = LocalEngine.loadedSlot ?: AiRouter.mode(ctx).slot

    fun brainLabel(): String {
        if (!isLocal()) {
            val v = Regex("gemini-([0-9.]+)").find(Prefs.model(ctx))?.groupValues?.get(1)
            return if (v != null) "Gemini $v" else "Gemini"
        }
        return localSlot()?.short ?: "Local"
    }

    private fun brainColor(): Int = if (isLocal()) EMERALD else CYAN

    /** Cloud Gemini <-> Local GGUF with a 1-second pill. */
    private fun switchBrain(cycleLocalFirst: Boolean) {
        safe {
            val before = AiRouter.mode(ctx)
            val msg = try {
                if (cycleLocalFirst && isLocal()) AiRouter.cycleLocal(ctx) else AiRouter.toggleGlobalLocal(ctx)
            } catch (t: Throwable) {
                "Couldn't switch: ${t.message}"
            }
            refresh()
            if (AiRouter.mode(ctx) == before) flash(msg.ifBlank { "Brain unchanged" }.take(90), 2200L)
            else flash((if (isLocal()) "▣ Local • " else "☁ Cloud • ") + brainLabel(), 1000L)
        }
    }

    private fun guardOn() = !Prefs.autoApprovePayments(ctx) && !Prefs.autoApproveDeletions(ctx) && !Prefs.autoApproveSystem(ctx)

    /** Make sure payments, deletions and system changes always ask first. (Relaxing them stays in Settings.) */
    private fun guardLongPress() {
        if (guardOn()) {
            flash("🛡 Guard ON — payments, deletions and system changes always ask. Relax in Settings.", 2200L)
        } else {
            Prefs.setAutoApprovePayments(ctx, false)
            Prefs.setAutoApproveDeletions(ctx, false)
            Prefs.setAutoApproveSystem(ctx, false)
            flash("🛡 Guard ON", 1200L)
        }
        refresh()
    }

    private fun globalAction(action: Int, minApi: Int, what: String) {
        val s = ControlService.instance
        if (s == null) { flash("Turn on ProtoAI control (Accessibility) to $what", 2200L); return }
        if (Build.VERSION.SDK_INT < minApi) { flash("Android is too old to $what", 1800L); return }
        host.visibility = View.INVISIBLE
        mainHandler.postDelayed({
            safe { s.performGlobalAction(action) }
            mainHandler.postDelayed({ if (!dead) host.visibility = View.VISIBLE }, if (action == AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) 6000L else 1800L)
        }, 200L)
    }

    private fun lockNow() = globalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, 28, "lock the screen")
    private fun screenshot() = globalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, 28, "take a screenshot")

    /** What a spine swipe triggers (chosen in the Studio). */
    private fun gesture(id: String) {
        when (id) {
            "jarvis" -> cb.run("jarvis")
            "solve" -> cb.run("solve")
            "brain" -> switchBrain(false)
            "bubble" -> toggleBubble()
            "screenshot" -> screenshot()
            "lock" -> lockNow()
            else -> {}
        }
    }

    // ------------------------------------------------------------------ shared animation clock
    private fun updatePhase() {
        val need = !dead && (jarvisState != JarvisState.OFF || busy || expanded)
        if (need && phaseAnim == null) {
            val a = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat())
            a.duration = 1400L
            a.repeatCount = ValueAnimator.INFINITE
            a.interpolator = android.view.animation.LinearInterpolator()
            a.addUpdateListener { if (!dead) { phase = it.animatedValue as Float; spine.invalidate(); orb.invalidate() } }
            phaseAnim = a
            whenAttached(host) { if (phaseAnim === a && !dead) a.start() }
        } else if (!need) {
            try { phaseAnim?.cancel() } catch (t: Throwable) { }
            phaseAnim = null
            refresh()
        }
    }

    // ------------------------------------------------------------------ idle dim
    private fun scheduleDim() {
        mainHandler.removeCallbacks(dimRun)
        host.alpha = 1f
        val s = ArcStyle.idleSecs
        if (s > 0 && !dead) mainHandler.postDelayed(dimRun, s * 1000L)
    }

    private fun dimNow() {
        if (dead || expanded || (bubbleMode && chatCard != null)) { scheduleDim(); return }
        host.alpha = if (bubbleMode) 0.55f else 0.3f
    }

    // ------------------------------------------------------------------ Surface A: spine
    private fun moveSpineY(y: Int) {
        spineParams.y = y.coerceIn(0, (screenH() - spineParams.height).coerceAtLeast(0))
        updWin(host, spineParams)
    }

    private fun setSide(right: Boolean) {
        onRight = right
        spineParams.gravity = Gravity.TOP or (if (right) Gravity.END else Gravity.START)
        spineParams.x = 0
        updWin(host, spineParams)
        Prefs.putText(ctx, "arc_side", if (right) "R" else "L")
        // spring: the spine overshoots into place
        val from = (if (right) 22 else -22) * d
        runAnim(0f, 1f, ArcStyle.animMs() + 60L, OvershootInterpolator(2.2f), spine, { spine.translationX = from * (1f - it) })
        spine.invalidate()
    }

    private inner class SpineView(c: Context) : View(c) {
        private val body = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val rect = RectF()
        private var downX = 0f
        private var downY = 0f
        private var startY = 0
        private var fired = false
        private var dragging = false
        private val longRun = Runnable {
            dragging = true
            fired = true
            buzz(this, HapticFeedbackConstants.LONG_PRESS)
            alpha = 0.75f
        }

        override fun onDetachedFromWindow() {
            mainHandler.removeCallbacks(longRun)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val bw = ArcStyle.spineW(d)
            val bh = ArcStyle.spineH(d)
            val top = (h - bh) / 2f
            val outerX = if (onRight) w else 0f
            val innerX = if (onRight) w - bw else bw
            val x0 = min(outerX, innerX)
            val x1 = maxOf(outerX, innerX)
            val rIn = bw / 2f
            val radii = if (onRight) floatArrayOf(rIn, rIn, 0f, 0f, 0f, 0f, rIn, rIn) else floatArrayOf(0f, 0f, rIn, rIn, rIn, rIn, 0f, 0f)
            body.color = when (ArcStyle.texture) { ArcStyle.CARBON -> 0xFF0E1117.toInt(); ArcStyle.NEON -> 0xFF0A0F1C.toInt(); ArcStyle.SOLID -> 0xFF14181F.toInt(); else -> 0xFF0D111A.toInt() }
            body.alpha = (255 * (0.55f + 0.45f * ArcStyle.alphaFactor())).toInt().coerceIn(0, 255)
            path.reset()
            rect.set(x0, top, x1, top + bh)
            path.addRoundRect(rect, radii, Path.Direction.CW)
            canvas.drawPath(path, body)

            val pulsing = jarvisState != JarvisState.OFF
            val wave = (0.5f + 0.5f * sin(phase))
            val base = brainColor()
            val color = when {
                pulsing && jarvisState == JarvisState.LISTENING -> blend(VIOLET, AMBER, wave)
                pulsing -> blend(base, VIOLET, wave)
                busy -> blend(base, Color.WHITE, wave * 0.6f)
                else -> base
            }
            val barW = maxOf(2 * d, bw / 3f)
            val bx0 = if (onRight) w - barW else 0f
            val by0 = top + bh * 0.12f
            val by1 = top + bh * 0.88f
            val gf = ArcStyle.glowFactor() * (if (ArcStyle.texture == ArcStyle.NEON) 1.4f else 1f)
            if (gf > 0f) {
                glow.color = color
                glow.alpha = ((if (pulsing || busy) 60 + 70 * wave else 55f) * gf).toInt().coerceIn(0, 255)
                val g = 2 * d * (0.8f + gf)
                rect.set(bx0 - g, by0 - g, bx0 + barW + g, by1 + g)
                canvas.drawRoundRect(rect, 4 * d, 4 * d, glow)
            }
            bar.color = color
            rect.set(bx0, by0, bx0 + barW, by1)
            canvas.drawRoundRect(rect, barW / 2, barW / 2, bar)
            if (pulsing || busy) {
                val seg = bh * 0.25f
                val sy = by0 + (by1 - by0 - seg) * (0.5f + 0.5f * sin(phase - 1.57f))
                bar.color = if (jarvisState == JarvisState.LISTENING) blend(AMBER, VIOLET, 1f - wave) else Color.WHITE
                bar.alpha = 220
                rect.set(bx0 - 0.5f * d, sy, bx0 + barW + 0.5f * d, sy + seg)
                canvas.drawRoundRect(rect, barW / 2, barW / 2, bar)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            try {
                val th = 24 * d
                scheduleDim()
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startY = spineParams.y
                        fired = false; dragging = false
                        mainHandler.postDelayed(longRun, 350L)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (dragging) { moveSpineY((startY + dy).toInt()); return true }
                        if (abs(dx) > 8 * d || abs(dy) > 8 * d) mainHandler.removeCallbacks(longRun)
                        if (fired) return true
                        val inward = if (onRight) -dx else dx
                        if (abs(dx) > abs(dy) && inward > th) {
                            fired = true; buzz(this); gesture(ArcStyle.gIn)
                        } else if (abs(dy) > abs(dx) && abs(dy) > th) {
                            fired = true; buzz(this)
                            gesture(if (dy < 0) ArcStyle.gUp else ArcStyle.gDown)
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longRun)
                        if (dragging) {
                            dragging = false
                            alpha = 1f
                            val right = when (ArcStyle.dock) { 0 -> true; 1 -> false; else -> e.rawX >= screenW() / 2f }
                            if (right != onRight) setSide(right)
                            Prefs.putText(ctx, "arc_y", spineParams.y.toString())
                        } else if (!fired) {
                            buzz(this)
                            toggleFan()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longRun)
                        if (dragging) { dragging = false; alpha = 1f; Prefs.putText(ctx, "arc_y", spineParams.y.toString()) }
                    }
                }
            } catch (t: Throwable) {
                try { CrashLogger.write(ctx, t) } catch (_: Throwable) {}
            }
            return true
        }
    }

    // ------------------------------------------------------------------ Surface C: classic bubble
    private fun orbSize() = (ArcStyle.bubbleSize * sc * d).toInt()

    fun toggleBubble() { if (bubbleMode) exitBubble() else enterBubble() }

    private fun enterBubble() {
        if (dead || bubbleMode) return
        safe {
            collapse(false)
            hideMiniChat()
            bubbleMode = true
            val s = orbSize()
            spine.visibility = View.GONE
            orb.visibility = View.VISIBLE
            spineParams.width = s; spineParams.height = s
            spineParams.gravity = Gravity.TOP or Gravity.START
            val sx = Prefs.getText(ctx, "orb_x", "").toIntOrNull()
            spineParams.x = (sx ?: (if (onRight) screenW() - s else 0)).coerceIn(0, (screenW() - s).coerceAtLeast(0))
            spineParams.y = spineParams.y.coerceIn(0, (screenH() - s).coerceAtLeast(0))
            updWin(host, spineParams)
            scheduleDim()
            flash("✦ Bubble mode — tap it for the mini workspace, drag it to ✕ to dock", 1800L)
        }
    }

    private fun exitBubble() {
        if (!bubbleMode) return
        safe {
            bubbleMode = false
            hideMiniChat()
            hideDismiss()
            orb.visibility = View.GONE
            spine.visibility = View.VISIBLE
            val h = (ArcStyle.spineH(d) + 36 * d).toInt()
            spineParams.width = (ArcStyle.spineW(d) + 18 * d).toInt()
            spineParams.height = h
            spineParams.gravity = Gravity.TOP or (if (onRight) Gravity.END else Gravity.START)
            spineParams.x = 0
            spineParams.y = (Prefs.getText(ctx, "arc_y", "").toIntOrNull() ?: spineParams.y).coerceIn(0, (screenH() - h).coerceAtLeast(0))
            updWin(host, spineParams)
            scheduleDim()
            flash("Docked to the edge spine", 1000L)
        }
    }

    private fun showDismiss() {
        if (dismissZone != null || dead) return
        val z = TextView(ctx).apply {
            text = "✕"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(0xFFFF3D57.toInt())
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE6111622.toInt()); setStroke((2 * d).toInt(), 0xAAFF3D57.toInt()) }
        }
        val s = (64 * d).toInt()
        val lp = WindowManager.LayoutParams(
            s, s, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = (56 * d).toInt() }
        if (addWin(z, lp)) dismissZone = z
    }

    private fun hideDismiss() { remWin(dismissZone); dismissZone = null }

    private fun overDismiss(rawX: Float, rawY: Float): Boolean {
        val cx = screenW() / 2f
        val cy = screenH() - (56 + 32) * d
        return hypot(rawX - cx, rawY - cy) < 64 * d
    }

    private inner class OrbView(c: Context) : View(c) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }
        private var downX = 0f
        private var downY = 0f
        private var sx = 0
        private var sy = 0
        private var moved = false
        private var overZone = false

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val cx = w / 2f
            val cy = height / 2f
            val r = w / 2f - 4 * d
            val pulsing = jarvisState != JarvisState.OFF || busy
            val wave = 0.5f + 0.5f * sin(phase)
            val color = when {
                jarvisState == JarvisState.LISTENING -> blend(VIOLET, AMBER, wave)
                pulsing -> blend(brainColor(), VIOLET, wave)
                else -> brainColor()
            }
            val gf = ArcStyle.glowFactor()
            if (gf > 0f) {
                ring.color = color; ring.strokeWidth = 6 * d; ring.alpha = ((if (pulsing) 70 + 60 * wave else 55f) * gf).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, r + 1 * d, ring)
            }
            fill.color = when (ArcStyle.texture) { ArcStyle.CARBON -> 0xFF0E1117.toInt(); ArcStyle.NEON -> 0xFF0A0F1C.toInt(); ArcStyle.SOLID -> 0xFF14181F.toInt(); else -> 0xFF111622.toInt() }
            fill.alpha = (255 * (0.6f + 0.4f * ArcStyle.alphaFactor())).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r, fill)
            ring.color = color; ring.strokeWidth = 2 * d; ring.alpha = 255
            canvas.drawCircle(cx, cy, r, ring)
            txt.textSize = 22 * d * sc
            canvas.drawText(if (jarvisState == JarvisState.OFF) "✦" else jarvisState.glyph, cx, cy + 8 * d * sc, txt)
        }

        override fun onDetachedFromWindow() { hideDismiss(); super.onDetachedFromWindow() }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            try {
                scheduleDim()
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; sx = spineParams.x; sy = spineParams.y; moved = false; overZone = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (!moved && (abs(dx) > 8 * d || abs(dy) > 8 * d)) { moved = true; showDismiss(); hideMiniChat() }
                        if (moved) {
                            val s = spineParams.width
                            spineParams.x = (sx + dx).toInt().coerceIn(0, (screenW() - s).coerceAtLeast(0))
                            spineParams.y = (sy + dy).toInt().coerceIn(0, (screenH() - s).coerceAtLeast(0))
                            updWin(host, spineParams)
                            val over = overDismiss(e.rawX, e.rawY)
                            if (over != overZone) { overZone = over; dismissZone?.scaleX = if (over) 1.25f else 1f; dismissZone?.scaleY = if (over) 1.25f else 1f; if (over) buzz(this) }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            val drop = overDismiss(e.rawX, e.rawY)
                            hideDismiss()
                            if (drop) { exitBubble(); return true }
                            // magnetic snap to the nearest side, with a little spring
                            val s = spineParams.width
                            val target = if (spineParams.x + s / 2 < screenW() / 2) 0 else (screenW() - s).coerceAtLeast(0)
                            val from = spineParams.x
                            runAnim(0f, 1f, ArcStyle.animMs() + 40L, OvershootInterpolator(1.6f), this, { f ->
                                spineParams.x = (from + (target - from) * f).toInt(); updWin(host, spineParams)
                            }, { Prefs.putText(ctx, "orb_x", target.toString()) })
                        } else {
                            buzz(this)
                            toggleFan()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> hideDismiss()
                }
            } catch (t: Throwable) {
                try { CrashLogger.write(ctx, t) } catch (_: Throwable) {}
            }
            return true
        }
    }

    // ------------------------------------------------------------------ Surface B: command matrix deck
    private val ramRun = object : Runnable {
        override fun run() {
            if (dead || deck == null) return
            safe { (deckCard?.findViewWithTag<TextView>("ram"))?.text = "RAM " + LocalEngine.gb(LocalEngine.availMemBytes(ctx)) }
            safe { (deckCard?.findViewWithTag<TextView>("brain"))?.text = brainChipText() }
            safe { (deckCard?.findViewWithTag<TextView>("ticker"))?.text = ArcTicker.text.ifBlank { "Tap for all tools  ›" } }
            mainHandler.postDelayed(this, 1200L)
        }
    }

    private fun brainChipText() = (if (isLocal()) "▣ " else "☁ ") + brainLabel() + "  ⇄"

    private fun smartFor(pkg: String): Pair<String, String> {
        val p = pkg.lowercase()
        return when {
            p.contains("whatsapp") || p.contains("telegram") || p.contains("messaging") || p.contains("messenger") ->
                "💬 Suggest a reply" to "ask:Read the latest messages on this screen and suggest a short, natural reply I can send."
            p.contains("chrome") || p.contains("firefox") || p.contains("browser") || p.contains("opera") || p.contains("edge") ->
                "📝 Summarize this page" to "summary"
            p.contains("termux") || p.contains("idea") || p.contains("androidstudio") || p.contains("acode") || p.contains("github") || p.contains("code") ->
                "🐞 Debug this screen" to "debug"
            p.contains("gm") || p.contains("mail") || p.contains("outlook") ->
                "✉ Draft a reply" to "ask:Read the email on this screen and draft a concise, polite reply."
            p.contains("youtube") -> "📝 Summarize this video page" to "summary"
            else -> "🖥 Explain this screen" to "ask:Explain what is on this screen and what I can do here."
        }
    }

    private fun tileView(t: DeckTool, on: Boolean, onClick: () -> Unit, onLong: (() -> Unit)? = null): View {
        val tv1 = TextView(ctx).apply { text = t.emoji; textSize = 20f * sc; gravity = Gravity.CENTER; setTextColor(Color.WHITE) }
        val tv2 = TextView(ctx).apply { text = t.label; textSize = 10.5f * sc; gravity = Gravity.CENTER; setTextColor(0xFFC9D2E6.toInt()); maxLines = 1 }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, (8 * sc * d).toInt(), 0, (7 * sc * d).toInt())
            background = GradientDrawable().apply {
                setColor(if (on) 0x4400E5FF else 0x1FFFFFFF); cornerRadius = 14 * d
                if (on) setStroke((1 * d).toInt().coerceAtLeast(1), 0xAAB388FF.toInt())
            }
            addView(tv1, LinearLayout.LayoutParams(-1, -2))
            addView(tv2, LinearLayout.LayoutParams(-1, -2))
            isClickable = true
            setOnClickListener { try { buzz(it); onClick() } catch (t: Throwable) { try { CrashLogger.write(ctx, t) } catch (_: Throwable) {} } }
            if (onLong != null) setOnLongClickListener { try { buzz(it, HapticFeedbackConstants.LONG_PRESS); onLong() } catch (t: Throwable) { }; true }
        }
    }

    private fun label(text: String) = TextView(ctx).apply {
        this.text = text; textSize = 9.5f * sc; setTextColor(0xFF7C879E.toInt()); letterSpacing = 0.12f
        setPadding((4 * d).toInt(), (8 * d).toInt(), 0, (3 * d).toInt())
    }

    private fun gridRows(items: List<View>, cols: Int = 4): List<View> = items.chunked(cols).map { row ->
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            for (v in row) addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt()) })
            repeat(cols - row.size) { addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f)) }
        }
    }

    private fun toolAction(id: String) {
        when (id) {
            "bubble" -> toggleBubble()
            "guard" -> lockNow()
            else -> cb.run(id)
        }
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun expand() {
        if (dead || deck != null) return
        safe {
            cb.closePanel(); closeDial(false); hideMiniChat()
            mainHandler.removeCallbacks(dimRun)
            host.alpha = 1f
            val screenWpx = screenW()
            val cardW = min((ArcStyle.deckWidth * sc * d), screenWpx - 20 * d).toInt()
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = ArcStyle.surface(d, 22f)
                elevation = 14 * d
                setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
                isClickable = true
            }
            // top bar: brain switcher, free RAM, settings, collapse
            fun chip(text: String, tag: String? = null, onClick: () -> Unit): TextView = TextView(ctx).apply {
                this.text = text; textSize = 11.5f * sc; setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxLines = 1
                setPadding((10 * d).toInt(), (7 * d).toInt(), (10 * d).toInt(), (7 * d).toInt())
                background = GradientDrawable().apply { setColor(0x2600E5FF); cornerRadius = 16 * d }
                if (tag != null) this.tag = tag
                setOnClickListener { try { buzz(it); onClick() } catch (t: Throwable) { } }
            }
            val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            bar.addView(chip(brainChipText(), "brain") { switchBrain(false); refresh() }, LinearLayout.LayoutParams(0, -2, 1f))
            bar.addView(chip("RAM …", "ram") {}.apply { setTextColor(0xFFA9B6D0.toInt()) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (6 * d).toInt() })
            bar.addView(chip("⚙") { collapse(true); cb.run("settings") }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (6 * d).toInt() })
            bar.addView(chip("⌄") { collapse(true) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (6 * d).toInt() })
            card.addView(bar, LinearLayout.LayoutParams(-1, -2))

            card.addView(label("CORE MODES"))
            val core = ArcStyle.coreModes.map { t ->
                val label = when {
                    t.id == "jarvis" && cb.isOn("jarvis") -> DeckTool(t.id, t.emoji, "Jarvis on")
                    t.id == "wake" -> DeckTool(t.id, if (cb.isOn("wake")) "🎙" else "🔇", if (cb.isOn("wake")) "Wake on" else "Wake off")
                    else -> t
                }
                tileView(label, (t.id == "jarvis" || t.id == "wake") && cb.isOn(t.id), { collapse(true); toolAction(t.id) })
            }
            gridRows(core).forEach { card.addView(it, LinearLayout.LayoutParams(-1, -2)) }

            card.addView(label("TOOLS"))
            val shown = ArcStyle.tools.filter { it.id !in ArcStyle.hidden }
            val ordered = shown.filter { it.id in ArcStyle.pinned } + shown.filter { it.id !in ArcStyle.pinned }
            val tiles = ordered.map { t ->
                val view = tileView(DeckTool(t.id, t.emoji, if (t.id == "guard") "Lock" else t.label), t.id in ArcStyle.pinned,
                    { collapse(true); toolAction(t.id) },
                    if (t.id == "guard") ({ guardLongPress() }) else null)
                view
            }
            gridRows(tiles).forEach { card.addView(it, LinearLayout.LayoutParams(-1, -2)) }

            // live transcript ticker
            val ticker = TextView(ctx).apply {
                tag = "ticker"
                text = ArcTicker.text.ifBlank { "Tap for all tools  ›" }
                textSize = 11f * sc; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(0xFFC9D2E6.toInt())
                setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                background = GradientDrawable().apply { setColor(0x33000000); cornerRadius = 14 * d }
                setOnClickListener { collapse(true); cb.run("more") }
            }
            card.addView(ticker, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })

            // contextual smart action for the app underneath
            val (smartLabel, smartId) = smartFor(cb.foregroundPkg())
            val smart = TextView(ctx).apply {
                text = smartLabel; textSize = 12.5f * sc; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x6600E5FF, 0x66B388FF)).apply { cornerRadius = 16 * d }
                setOnClickListener { try { buzz(it); collapse(true); cb.run(smartId) } catch (t: Throwable) { } }
            }
            card.addView(smart, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })

            card.measure(View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(screenH() - (48 * d).toInt(), View.MeasureSpec.AT_MOST))
            val mh = card.measuredHeight
            val centerY = spineParams.y + spineParams.height / 2
            val top = (centerY - mh / 2).coerceIn((24 * d).toInt(), (screenH() - mh - 24 * d).toInt().coerceAtLeast(0))

            val root = object : FrameLayout(ctx) {
                override fun onDetachedFromWindow() { mainHandler.removeCallbacks(ramRun); super.onDetachedFromWindow() }
            }.apply { background = ColorDrawable(0x14000000); isClickable = true; setOnClickListener { collapse(true) } }
            root.addView(card, FrameLayout.LayoutParams(cardW, -2, Gravity.TOP or (if (onRight) Gravity.END else Gravity.START)).apply {
                topMargin = top; marginStart = (10 * d).toInt(); marginEnd = (10 * d).toInt()
            })
            card.alpha = 0f; card.scaleX = 0.82f; card.scaleY = 0.82f
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            if (!addWin(root, lp)) return
            deck = root; deckCard = card
            expanded = true
            updatePhase()
            whenAttached(root) {
                card.pivotX = if (onRight) card.width.toFloat() else 0f
                card.pivotY = card.height / 2f
                runAnim(0f, 1f, ArcStyle.animMs(), OvershootInterpolator(1.6f), root, { f ->
                    card.alpha = f.coerceIn(0f, 1f); card.scaleX = 0.82f + 0.18f * f; card.scaleY = 0.82f + 0.18f * f
                })
                if (ArcStyle.animMs() == 0L) { card.alpha = 1f; card.scaleX = 1f; card.scaleY = 1f }
                mainHandler.post(ramRun)
            }
        }
    }

    fun collapse(animated: Boolean) {
        val root = deck ?: return
        val card = deckCard
        deck = null; deckCard = null
        expanded = false
        mainHandler.removeCallbacks(ramRun)
        fun finish() { remWin(root); updatePhase(); scheduleDim() }
        if (!animated || card == null || ArcStyle.animMs() == 0L || !root.isAttachedToWindow) { finish(); return }
        runAnim(1f, 0f, (ArcStyle.animMs() * 0.7f).toLong(), DecelerateInterpolator(), root, { f ->
            card.alpha = f; card.scaleX = 0.82f + 0.18f * f; card.scaleY = 0.82f + 0.18f * f
        }, { finish() })
    }

    // ------------------------------------------------------------------ Mini-chat & quick-tool card (290dp x 340dp, draggable)
    fun hideMiniChat() {
        remWin(chatCard)
        chatCard = null
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    fun showMiniChat() {
        if (dead) return
        if (chatCard != null) { hideMiniChat(); return } // a second tap closes it
        safe {
            cb.closePanel(); collapse(false); closeDial(false)
            val pad = (10 * d).toInt()
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad / 2) }
            val scroll = ScrollView(ctx).apply { addView(list, ViewGroup.LayoutParams(-1, -2)); isVerticalScrollBarEnabled = false }
            fun toBottom() { mainHandler.post { if (!dead) safe { scroll.fullScroll(View.FOCUS_DOWN) } } }

            fun addMsg(msg: String, user: Boolean): TextView {
                val tv = TextView(ctx).apply {
                    this.text = msg
                    textSize = 13f
                    setTextColor(0xFFE8ECF5.toInt())
                    setTextIsSelectable(true)
                    setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
                    background = GradientDrawable().apply { setColor(if (user) 0x4400E5FF else 0x33FFFFFF); cornerRadius = 12 * d }
                }
                list.addView(tv, LinearLayout.LayoutParams(-2, -2).apply {
                    gravity = if (user) Gravity.END else Gravity.START
                    topMargin = (4 * d).toInt()
                    if (user) marginStart = (36 * d).toInt() else marginEnd = (36 * d).toInt()
                })
                toBottom()
                return tv
            }
            for (m in miniSession.messages) addMsg(m.text, m.role == "user")
            if (miniSession.messages.isEmpty()) addMsg("Hi! Ask me anything, or tap a quick tool above — I stay right here over your app. (${brainLabel()})", false)

            val title = TextView(ctx).apply {
                text = "💬 Mini workspace • " + brainLabel()
                textSize = 12f; setTextColor(0xFFC9D2E6.toInt()); maxLines = 1; gravity = Gravity.CENTER_VERTICAL
            }
            val close = TextView(ctx).apply {
                text = "✕"; textSize = 15f; setTextColor(0xFFFF3D57.toInt()); gravity = Gravity.CENTER
                setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
                setOnClickListener { hideMiniChat() }
            }
            val header = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(pad, 0, 0, 0)
                addView(title, LinearLayout.LayoutParams(0, -1, 1f))
                addView(close, LinearLayout.LayoutParams(-2, -1))
            }
            // quick tools
            val quick = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(pad, 0, pad, (4 * d).toInt()) }
            val miniShown = ArcStyle.miniTools.filter { it.id !in ArcStyle.miniHidden }.ifEmpty { ArcStyle.miniTools }
            for (t in miniShown) {
                quick.addView(TextView(ctx).apply {
                    text = t.emoji + " " + t.label; textSize = 11.5f; setTextColor(Color.WHITE)
                    setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
                    background = GradientDrawable().apply { setColor(blend(0xFF111822.toInt(), ArcStyle.accentColor(), 0.22f)); cornerRadius = 14 * d }
                    setOnClickListener { try { buzz(it); hideMiniChat(); cb.run(t.id) } catch (e: Throwable) { } }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * d).toInt() })
            }
            val quickScroll = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                isHorizontalFadingEdgeEnabled = true          // soft fade at the right edge: more chips are scrollable
                setFadingEdgeLength((28 * d).toInt())
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(quick)
            }

            val input = EditText(ctx).apply {
                hint = "Ask anything…"
                textSize = 13f
                setTextColor(0xFFE8ECF5.toInt()); setHintTextColor(0xFF7C879E.toInt())
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                maxLines = 3
                background = GradientDrawable().apply { setColor(0x22FFFFFF); cornerRadius = 16 * d }
                setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            }
            val send = TextView(ctx).apply { text = "➤"; textSize = 18f; setTextColor(0xFF00E5FF.toInt()); gravity = Gravity.CENTER }
            var working = false
            send.setOnClickListener {
                val t = input.text.toString().trim()
                if (t.isEmpty() || working) return@setOnClickListener
                input.setText("")
                if (!miniSession.beginUser(t)) return@setOnClickListener
                addMsg(t, true)
                val ph = addMsg("…", false)
                working = true
                scope.launch {
                    val r = try { miniSession.reply(AiRouter.client(ctx)) } catch (t: Throwable) { Result.failure(t) }
                    working = false
                    if (dead) return@launch
                    r.onSuccess { ans ->
                        miniSession.addModel(ans); ph.text = ans.trim()
                        safe {
                            val row = ResponseTools.actionRow(ctx, ans, "Mini workspace")
                            val at = list.indexOfChild(ph)
                            if (at >= 0) list.addView(row, at + 1, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.START; topMargin = (2 * d).toInt() })
                        }
                    }
                        .onFailure { err -> miniSession.addError(err.message ?: "failed"); ph.text = "⚠ " + (err.message ?: "I couldn't answer that.") }
                    toBottom()
                }
            }
            val inputRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, pad / 2, pad / 2, pad)
                addView(input, LinearLayout.LayoutParams(0, -2, 1f))
                addView(send, LinearLayout.LayoutParams((44 * d).toInt(), (40 * d).toInt()))
            }
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = ArcStyle.surface(d, 18f)
                elevation = 10 * d
                addView(header, LinearLayout.LayoutParams(-1, (36 * d).toInt()))
                addView(quickScroll, LinearLayout.LayoutParams(-1, -2))
                addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(inputRow, LinearLayout.LayoutParams(-1, -2))
            }
            val w = (290 * d).toInt()
            val h = (340 * d).toInt()
            val lp = WindowManager.LayoutParams(
                w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (bubbleMode) {
                    val s = spineParams.width
                    x = (if (spineParams.x + s / 2 < screenW() / 2) spineParams.x + s + 8 * d else spineParams.x - w - 8 * d).toInt().coerceIn(0, (screenW() - w).coerceAtLeast(0))
                    y = spineParams.y.coerceIn(0, (screenH() - h).coerceAtLeast(0))
                } else {
                    x = ((screenW() - w) / 2).coerceAtLeast(0)
                    y = (screenH() * 0.10f).toInt()
                }
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            }
            var sx = 0; var sy = 0; var dx0 = 0f; var dy0 = 0f
            header.setOnTouchListener { _, e ->
                try {
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; dx0 = e.rawX; dy0 = e.rawY }
                        MotionEvent.ACTION_MOVE -> {
                            lp.x = (sx + e.rawX - dx0).toInt().coerceIn(0, (screenW() - lp.width).coerceAtLeast(0))
                            lp.y = (sy + e.rawY - dy0).toInt().coerceIn(0, (screenH() - lp.height).coerceAtLeast(0))
                            updWin(card, lp)
                        }
                    }
                } catch (t: Throwable) { }
                true
            }
            if (addWin(card, lp)) chatCard = card
        }
    }

    companion object {
        const val CYAN = 0xFF00E5FF.toInt()
        const val EMERALD = 0xFF00E676.toInt()
        const val VIOLET = 0xFFB388FF.toInt()
        const val AMBER = 0xFFFFB300.toInt()

        fun blend(a: Int, b: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt()
            val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt()
            val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt()
            return Color.rgb(r, g, bl)
        }
    }
}
