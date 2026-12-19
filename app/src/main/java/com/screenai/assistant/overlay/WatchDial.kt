package com.screenai.assistant.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import com.screenai.assistant.CrashLogger
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The Fluid Watch Dial (OverlayStyle WATCH_DIAL / HYBRID).
 *
 * A half-ring of tool slices blooms out of the docked hub with a spring, flips to whichever side the spine is docked on,
 * and is operated like a watch crown: put a finger on it and rotate around the hub — every slice you cross gives a haptic
 * tick and the centre readout shows its icon, name and a 2–3 word hint. Lift the finger on a slice to run it; tap the
 * centre to "Explain this screen". Everything (radius, slice count/gap, labels, opacity, accent, tools, haptics) comes
 * live from [ArcStyle]. Like [NeuralArc] it never touches a View's own handler and wraps every window call in try/catch.
 */
class WatchDial(
    private val ctx: Context,
    private val wm: WindowManager,
    private val host: Host
) {
    interface Host {
        fun runTool(id: String)
        fun openGrid()
        fun openMini()
        fun brainLabel(): String
        fun closed()
    }

    private val d = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private var dial: DialView? = null
    private var anim: ValueAnimator? = null
    private var closing = false
    private val closeRun = Runnable { close(true) }

    val isOpen: Boolean get() = root != null

    private fun log(t: Throwable) { try { CrashLogger.write(ctx, t) } catch (_: Throwable) {} }

    private fun tools(): List<DeckTool> {
        val shown = ArcStyle.dialTools.filter { it.id !in ArcStyle.dialHidden }.ifEmpty { ArcStyle.dialTools }
        return shown.take(ArcStyle.dialCount)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun open(hubY: Int, onRight: Boolean) {
        if (root != null) return
        try {
            val sw = ctx.resources.displayMetrics.widthPixels
            val sh = ctx.resources.displayMetrics.heightPixels
            val r = ArcStyle.dialRadius * d * ArcStyle.sc().coerceAtMost(1.1f)
            val hybrid = ArcStyle.overlayStyle == ArcStyle.STYLE_HYBRID
            val reserve = if (hybrid) 54 * d else 12 * d
            val minY = r + 12 * d
            val maxY = (sh - r - reserve).coerceAtLeast(minY)
            val hy = hubY.toFloat().coerceIn(minY, maxY)
            val hx = if (onRight) sw.toFloat() else 0f
            val v = DialView(ctx, hx, hy, r, onRight, tools())
            val fl = FrameLayout(ctx)
            fl.addView(v, FrameLayout.LayoutParams(-1, -1))
            if (hybrid) {
                fun pill(text: String, onClick: () -> Unit) = TextView(ctx).apply {
                    this.text = text; textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                    setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
                    background = GradientDrawable().apply {
                        setColor(0xF2111822.toInt()); cornerRadius = 18 * d
                        setStroke(d.toInt().coerceAtLeast(1), 0x55FFFFFF)
                    }
                    setOnClickListener { try { v.tick(); close(true) { onClick() } } catch (t: Throwable) { log(t) } }
                }
                val top = (hy + r + 10 * d).toInt().coerceAtMost(sh - (48 * d).toInt())
                val grid = pill("▦ Grid") { host.openGrid() }
                val mini = pill("💬 Mini") { host.openMini() }
                val gap = (8 * d).toInt()
                val edge = (10 * d).toInt()
                // the two buttons sit under the ring, on the docked side
                val lpGrid = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or (if (onRight) Gravity.END else Gravity.START)).apply {
                    topMargin = top; if (onRight) rightMargin = edge + (86 * d).toInt() + gap else leftMargin = edge
                }
                val lpMini = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or (if (onRight) Gravity.END else Gravity.START)).apply {
                    topMargin = top; if (onRight) rightMargin = edge else leftMargin = edge + (86 * d).toInt() + gap
                }
                fl.addView(grid, lpGrid)
                fl.addView(mini, lpMini)
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(fl, lp)
            root = fl; dial = v; closing = false
            v.setBloom(0f)
            if (ArcStyle.anim == 2) {
                v.setBloom(1f)
            } else {
                val a = ValueAnimator.ofFloat(0f, 1f)
                a.duration = 340L
                a.interpolator = OvershootInterpolator(1.5f)
                a.addUpdateListener { v.setBloom(it.animatedValue as Float) }
                anim = a
                a.start()
            }
            v.tick()
            armIdle()
        } catch (t: Throwable) {
            log(t)
            try { root?.let { wm.removeView(it) } } catch (_: Throwable) {}
            root = null; dial = null
        }
    }

    private fun armIdle() {
        handler.removeCallbacks(closeRun)
        val s = ArcStyle.collapseSecs
        if (s > 0 && root != null) handler.postDelayed(closeRun, s * 1000L)
    }

    /** Springs the ring back into the hub, removes the window, then runs [after]. */
    fun close(animated: Boolean, after: (() -> Unit)? = null) {
        val fl = root ?: return
        val v = dial
        handler.removeCallbacks(closeRun)
        try { anim?.cancel() } catch (_: Throwable) {}
        anim = null
        if (closing && animated) return
        closing = true
        fun finish() {
            try { wm.removeView(fl) } catch (_: Throwable) {}
            if (root === fl) { root = null; dial = null }
            closing = false
            try { host.closed() } catch (t: Throwable) { log(t) }
            try { after?.invoke() } catch (t: Throwable) { log(t) }
        }
        if (!animated || v == null || ArcStyle.anim == 2) { finish(); return }
        val a = ValueAnimator.ofFloat(v.bloom, 0f)
        a.duration = 170L
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener { v.setBloom(it.animatedValue as Float) }
        a.addListener(object : AnimatorListenerAdapter() {
            private var done = false
            override fun onAnimationEnd(animation: Animator) { if (!done) { done = true; finish() } }
            override fun onAnimationCancel(animation: Animator) { if (!done) { done = true; finish() } }
        })
        anim = a
        a.start()
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        try { anim?.cancel() } catch (_: Throwable) {}
        anim = null
        try { root?.let { wm.removeView(it) } } catch (_: Throwable) {}
        root = null; dial = null; closing = false
    }

    private fun freeRamLabel(): String = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        String.format(java.util.Locale.US, "%.1f GB free", mi.availMem / 1073741824.0)
    } catch (t: Throwable) { "" }

    private fun execute(id: String) {
        close(true) {
            when (id) {
                "close" -> {}
                "chat" -> host.openMini()
                else -> host.runTool(id)
            }
        }
    }

    // ------------------------------------------------------------------ the drawing + rotary touch surface
    private inner class DialView(
        c: Context, val hx: Float, val hy: Float, val R: Float, val right: Boolean, val items: List<DeckTool>
    ) : View(c) {
        private var bloomValue = 0f
        private var sel = -1
        private var downInCentre = false
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private val r0 = R * 0.55f
        private val n = items.size.coerceAtLeast(1)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d.coerceAtLeast(1f) }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Color.WHITE }
        private val path = Path()
        private val oval = RectF()
        private val oval2 = RectF()
        private val ram = freeRamLabel()

        fun setBloom(v: Float) { bloomValue = v; invalidate() }

        val bloom: Float get() = bloomValue

        fun tick() {
            val lv = ArcStyle.hapticLevel
            if (lv <= 0) return
            val type = when (lv) { 1 -> HapticFeedbackConstants.CLOCK_TICK; 2 -> HapticFeedbackConstants.VIRTUAL_KEY; else -> HapticFeedbackConstants.LONG_PRESS }
            try { performHapticFeedback(type) } catch (_: Throwable) {}
        }

        private fun centreAngle(i: Int): Float {
            val t = (i + 0.5f) / n
            return if (right) 270f - 180f * t else -90f + 180f * t
        }

        private fun hit(x: Float, y: Float): Int {
            val dx = x - hx; val dy = y - hy
            val dist = hypot(dx, dy)
            if (dist < r0 || dist > R * 1.6f) return -1
            // angle of the finger measured the same way the slices are laid out (0..180 from the top, clockwise on the dock side)
            var a = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            if (a < 0) a += 360f
            val t = if (right) (270f - a) / 180f else {
                val b = if (a >= 270f) a - 360f else a
                (b + 90f) / 180f
            }
            if (t < -0.02f || t > 1.02f) return -1
            return (t * n).toInt().coerceIn(0, n - 1)
        }

        private fun sliceSweep() = max(180f / n - ArcStyle.dialGap, 2f)

        override fun onDraw(canvas: Canvas) {
            try {
                val p = bloomValue
                val accent = ArcStyle.accentColor()
                val fadeP = p.coerceIn(0f, 1f)
                canvas.drawColor(((0x66 * fadeP).toInt() shl 24))
                val aMul = ((0.88f + 0.12f * ((ArcStyle.opacity - 40) / 60f)).coerceIn(0.88f, 1f)) * fadeP
                // hub backing disc: holds the centre readout
                val hubR = r0 * p.coerceAtLeast(0f)
                fill.style = Paint.Style.FILL
                fill.color = 0xFF0E141C.toInt(); fill.alpha = (255 * aMul).toInt()
                canvas.drawCircle(hx, hy, hubR, fill)
                line.color = accent; line.alpha = (110 * fadeP).toInt()
                canvas.drawCircle(hx, hy, hubR, line)

                for (i in 0 until n) {
                    val t = (i + 0.5f) / n
                    val q = ((p - 0.25f * t) / 0.75f).coerceIn(0f, 1.12f)
                    if (q <= 0.01f) continue
                    val selected = i == sel
                    val outer = R * q * (if (selected) 1.07f else 1f)
                    val inner = r0 * q + 2 * d
                    val sweep = sliceSweep()
                    val a0 = centreAngle(i) - sweep / 2f
                    oval.set(hx - outer, hy - outer, hx + outer, hy + outer)
                    oval2.set(hx - inner, hy - inner, hx + inner, hy + inner)
                    path.reset()
                    path.arcTo(oval, a0, sweep)
                    path.arcTo(oval2, a0 + sweep, -sweep)
                    path.close()
                    fill.style = Paint.Style.FILL
                    fill.color = if (selected) NeuralArc.blend(0xFF111822.toInt(), accent, 0.38f) else 0xFF111822.toInt()
                    fill.alpha = (255 * aMul * min(q, 1f)).toInt().coerceIn(0, 255)
                    canvas.drawPath(path, fill)
                    line.color = if (selected) accent else Color.WHITE
                    line.alpha = ((if (selected) 220 else 46) * fadeP).toInt()
                    canvas.drawPath(path, line)

                    // icon + optional label at the middle of the slice
                    val mid = (outer + inner) / 2f
                    val rad = Math.toRadians(centreAngle(i).toDouble())
                    val cx = hx + (mid * Math.cos(rad)).toFloat()
                    val cy = hy + (mid * Math.sin(rad)).toFloat()
                    txt.alpha = (255 * min(q, 1f) * fadeP).toInt().coerceIn(0, 255)
                    txt.typeface = Typeface.DEFAULT
                    txt.textSize = (if (selected) 24f else 20f) * d
                    val iconY = if (ArcStyle.dialLabels) cy - 2 * d else cy + txt.textSize * 0.35f
                    canvas.drawText(items[i].emoji, cx, iconY, txt)
                    if (ArcStyle.dialLabels) {
                        txt.textSize = 9f * d
                        txt.typeface = Typeface.DEFAULT_BOLD
                        val w = (R - r0) * 0.95f
                        canvas.drawText(TextUtils.ellipsize(items[i].label, android.text.TextPaint(txt), w, TextUtils.TruncateAt.END).toString(), cx, cy + 15 * d, txt)
                    }
                }
                drawReadout(canvas, accent, fadeP)
            } catch (t: Throwable) { log(t) }
        }

        private fun drawReadout(canvas: Canvas, accent: Int, a: Float) {
            if (a < 0.3f) return
            val inward = if (right) -1f else 1f
            val cx = hx + inward * r0 * 0.50f
            val w = r0 * 0.88f
            val s = sel
            val icon: String; val name: String; val hint: String
            if (s in 0 until n) {
                val t = items[s]; icon = t.emoji; name = t.label; hint = ArcStyle.dialHints[t.id] ?: ""
            } else { icon = "✦"; name = "Explain"; hint = "this screen" }
            txt.alpha = (255 * a).toInt()
            txt.textSize = 24f * d; txt.typeface = Typeface.DEFAULT
            canvas.drawText(icon, cx, hy - 20 * d, txt)
            txt.textSize = 13f * d; txt.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(TextUtils.ellipsize(name, android.text.TextPaint(txt), w, TextUtils.TruncateAt.END).toString(), cx, hy + 4 * d, txt)
            txt.textSize = 9.5f * d; txt.typeface = Typeface.DEFAULT
            txt.color = 0xFFC9D2E6.toInt(); txt.alpha = (255 * a).toInt()
            canvas.drawText(TextUtils.ellipsize(hint, android.text.TextPaint(txt), w, TextUtils.TruncateAt.END).toString(), cx, hy + 18 * d, txt)
            // Model / RAM badge
            txt.textSize = 8.5f * d; txt.color = accent; txt.alpha = (230 * a).toInt()
            canvas.drawText(TextUtils.ellipsize(host.brainLabel(), android.text.TextPaint(txt), w, TextUtils.TruncateAt.END).toString(), cx, hy + 33 * d, txt)
            if (ram.isNotEmpty()) {
                txt.color = 0xFFA9B6D0.toInt(); txt.alpha = (200 * a).toInt()
                canvas.drawText(ram, cx, hy + 44 * d, txt)
            }
            txt.color = Color.WHITE
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            try {
                armIdle()
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x; downY = e.y; moved = false
                        downInCentre = hypot(e.x - hx, e.y - hy) < r0
                        val h = hit(e.x, e.y)
                        if (h != sel) { sel = h; if (h >= 0) tick(); invalidate() }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (hypot(e.x - downX, e.y - downY) > 12 * d) moved = true
                        val h = hit(e.x, e.y)
                        if (h != sel) { sel = h; if (h >= 0) tick(); invalidate() }
                    }
                    MotionEvent.ACTION_UP -> {
                        val h = hit(e.x, e.y)
                        val dist = hypot(e.x - hx, e.y - hy)
                        sel = -1
                        invalidate()
                        when {
                            h >= 0 -> execute(items[h].id)
                            downInCentre && !moved && dist < r0 -> { tick(); execute("ask:Explain what is on my screen in a few short sentences.") }
                            dist > R * 1.15f -> close(true)
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> { sel = -1; invalidate() }
                }
            } catch (t: Throwable) { log(t) }
            return true
        }
    }
}
