package com.screenai.assistant.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.screenai.assistant.Prefs
import com.screenai.assistant.Themes
import com.screenai.assistant.evolve.Evolution
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Plain Android views for the floating panels. Colours follow the chosen theme and the Solid/Glass setting. */
object OverlayUi {
    val TEXT = 0xFFE8ECF5.toInt()
    val SUBTLE = 0xFF8A94A8.toInt()
    val ERROR = 0xFFFF3D57.toInt()
    const val BORDER = 0xFF232A3B.toInt()

    /** Text colour that stays readable on the accent (dark on Electric Cyan, white on deep palettes). */
    fun onAccent(): Int = if (ColorUtils.calculateLuminance(ACCENT_A) > 0.35) 0xFF0B0D12.toInt() else Color.WHITE

    var CARD = 0xFF1F1B2E.toInt(); private set
    var SECONDARY = 0xFF2E2946.toInt(); private set
    var ACCENT_A = 0xFF5B4BDB.toInt(); private set
    var ACCENT_B = 0xFF9B6DFF.toInt(); private set
    var glass = false; private set

    // Feature #42: live UI rules from Evolution (sizes, corner radius, text size). Defaults match the v5 look.
    var bubbleScale = 1f; private set
    var sidebarScale = 1f; private set
    var textScale = 1f; private set
    var panelWidthPct = 0.78f; private set
    var cornerDp = 20; private set

    /** Re-reads the theme and transparency settings. Call before building any panel. */
    fun refresh(ctx: Context) {
        val p = Themes.current
        val rules = Evolution.current()
        bubbleScale = rules.bubbleScale
        sidebarScale = rules.sidebarScale
        textScale = rules.textScale
        panelWidthPct = rules.panelWidthPct
        cornerDp = rules.cornerDp
        ACCENT_A = p.a
        ACCENT_B = p.b
        glass = rules.glass ?: Prefs.overlayGlass(ctx)
        // Popups are never see-through: the card is at least 95% opaque (#F2...) so the app underneath never bleeds into the text.
        // The Studio's opacity slider (40-100%) only moves it between #F2 and #FF.
        val alpha = (242 + 13 * ((ArcStyle.opacity - 40).coerceIn(0, 60) / 60f)).roundToInt()
        val base = ColorUtils.blendARGB(0xFF111822.toInt(), ArcStyle.accentOr(p.a), 0.03f)
        val sec = ColorUtils.blendARGB(0xFF1A2130.toInt(), ArcStyle.accentOr(p.a), 0.05f)
        CARD = ColorUtils.setAlphaComponent(base, alpha)
        SECONDARY = ColorUtils.setAlphaComponent(sec, 255)
        ACCENT_A = ArcStyle.accentOr(p.a)
        ACCENT_B = ArcStyle.accentOr2(p.b)
        cornerDp = ArcStyle.radiusDp.takeIf { it > 0 } ?: cornerDp
    }

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    /** Full-screen, click-through, never-focused window used for drawings over other apps. */
    fun layerParams(windowType: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

    fun rounded(color: Int, radiusPx: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx.toFloat()
    }

    fun gradient(radiusPx: Int) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(ACCENT_A, ACCENT_B)
    ).apply { cornerRadius = radiusPx.toFloat() }

    fun bubbleBackground() = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(ACCENT_A, ACCENT_B)
    ).apply { shape = GradientDrawable.OVAL }

    fun pillBackground(ctx: Context) = GradientDrawable().apply {
        setColor(ColorUtils.setAlphaComponent(ACCENT_A, 220))
        cornerRadius = dp(ctx, 8).toFloat()
    }

    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        refresh(ctx)
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, dp(ctx, cornerDp)).apply {
            setStroke(dp(ctx, 1), 0x33FFFFFF)
        }
        setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
        elevation = dp(ctx, 12).toFloat()
    }

    fun title(ctx: Context, value: String, color: Int = TEXT) = TextView(ctx).apply {
        text = value
        setTextColor(color)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
    }

    fun subtitle(ctx: Context, value: String) = TextView(ctx).apply {
        text = value
        setTextColor(SUBTLE)
        textSize = 12.5f
    }

    /** Body text. Selectable text lets you long-press a word, or drag the handles, then Copy. */
    fun body(ctx: Context, value: String, color: Int = TEXT, selectable: Boolean = false) = TextView(ctx).apply {
        text = value
        setTextColor(color)
        textSize = 14f * textScale
        setLineSpacing(0f, 1.12f)
        if (selectable) {
            setTextIsSelectable(true)
            highlightColor = ColorUtils.setAlphaComponent(ACCENT_B, 110)
        }
    }

    fun button(ctx: Context, label: String, primary: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 13f * textScale
        typeface = Typeface.DEFAULT_BOLD
        // "primary" is a quiet accent now (tinted dark fill + thin accent border), not a bright block that outshouts the grid
        setTextColor(TEXT)
        background = if (primary) rounded(ColorUtils.blendARGB(SECONDARY, ACCENT_A, 0.26f), dp(ctx, 12)).apply { setStroke(dp(ctx, 1), ColorUtils.setAlphaComponent(ACCENT_A, 150)) }
        else rounded(SECONDARY, dp(ctx, 12)).apply { setStroke(dp(ctx, 1), 0x22FFFFFF) }
        setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8))
        isClickable = true
        isFocusable = false
        setOnClickListener { onClick() }
    }

    fun input(ctx: Context, hintText: String) = EditText(ctx).apply {
        hint = hintText
        setHintTextColor(SUBTLE)
        setTextColor(TEXT)
        textSize = 14f
        background = rounded(SECONDARY, dp(ctx, 12))
        setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
        minLines = 1
        maxLines = 4
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }

    fun lp(ctx: Context, topDp: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(ctx, topDp) }

    fun weighted(ctx: Context, startDp: Int = 0) = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
    ).apply { marginStart = dp(ctx, startDp) }

    fun row(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
}

/** ScrollView that never grows taller than [maxHeightPx], so long answers scroll inside the card. */
class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST))
    }
}


/**
 * A full-screen, see-through drawing layer: glowing boxes, circles, arrows, translated text patches and heat cells.
 * Coordinates are real screen pixels. Used by X-Ray (#3), Guide mode (#4), Reality Remix (#5) and the Game HUD (#6).
 */
class HighlightLayer(context: Context) : View(context) {
    class Mark(
        val kind: Int,
        val rect: RectF? = null,
        val from: PointF? = null,
        val to: PointF? = null,
        val label: String = "",
        val color: Int = 0xFFFF3B30.toInt(),
        val fill: Int = 0,
        val alpha: Float = 1f
    )

    companion object {
        const val BOX = 0
        const val CIRCLE = 1
        const val ARROW = 2
        const val TEXT = 3
        const val HEAT = 4
    }

    private var marks: List<Mark> = emptyList()
    private var phase = 0f
    private var animator: ValueAnimator? = null
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    /** Turn the pulsing glow off for static drawings (e.g. translated text patches). */
    var pulse = true

    fun setMarks(list: List<Mark>) {
        marks = list
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pulse) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun d(v: Float) = v * resources.displayMetrics.density

    private fun glow(canvas: Canvas, color: Int, draw: (Paint) -> Unit) {
        val base = d(3f)
        for (i in 3 downTo 1) {
            stroke.color = color
            stroke.alpha = (28 + 20 * phase).toInt() / i
            stroke.strokeWidth = base + d(4f) * i + d(3f) * phase
            draw(stroke)
        }
        stroke.color = color
        stroke.alpha = 255
        stroke.strokeWidth = base
        draw(stroke)
    }

    override fun onDraw(canvas: Canvas) {
        for (m in marks) {
            when (m.kind) {
                BOX -> m.rect?.let { r ->
                    val rr = RectF(r.left - d(4f), r.top - d(4f), r.right + d(4f), r.bottom + d(4f))
                    glow(canvas, m.color) { canvas.drawRoundRect(rr, d(10f), d(10f), it) }
                    drawTag(canvas, m.label, rr.left, rr.top - d(6f), m.color)
                }
                CIRCLE -> m.rect?.let { r ->
                    val radius = max(r.width(), r.height()) / 2f + d(14f) + d(6f) * phase
                    glow(canvas, m.color) { canvas.drawCircle(r.centerX(), r.centerY(), radius, it) }
                    if (m.label.isNotBlank()) drawTag(canvas, m.label, r.centerX() - radius, r.centerY() - radius - d(6f), m.color)
                }
                ARROW -> {
                    val a = m.from
                    val b = m.to
                    if (a != null && b != null) drawArrow(canvas, a, b, m.color)
                    if (m.label.isNotBlank() && a != null) drawTag(canvas, m.label, a.x, a.y - d(6f), m.color)
                }
                TEXT -> m.rect?.let { r -> drawTextPatch(canvas, r, m.label, m.fill, m.color) }
                HEAT -> m.rect?.let { r ->
                    fillPaint.color = m.color
                    fillPaint.alpha = (m.alpha.coerceIn(0f, 1f) * 150).toInt()
                    canvas.drawRoundRect(r, d(6f), d(6f), fillPaint)
                    if (m.label.isNotBlank()) {
                        labelPaint.textSize = d(11f)
                        labelPaint.color = Color.WHITE
                        canvas.drawText(m.label, r.left + d(4f), r.centerY() + d(4f), labelPaint)
                    }
                }
            }
        }
    }

    private fun drawArrow(canvas: Canvas, a: PointF, b: PointF, color: Int) {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val angle = atan2(dy, dx)
        // shorten so the tip stops just before the target
        val tipX = b.x - cos(angle) * d(6f)
        val tipY = b.y - sin(angle) * d(6f)
        glow(canvas, color) { p ->
            canvas.drawLine(a.x, a.y, tipX, tipY, p)
        }
        val head = d(18f) + d(4f) * phase
        val path = Path().apply {
            moveTo(tipX, tipY)
            lineTo(tipX - head * cos(angle - 0.45f), tipY - head * sin(angle - 0.45f))
            moveTo(tipX, tipY)
            lineTo(tipX - head * cos(angle + 0.45f), tipY - head * sin(angle + 0.45f))
        }
        stroke.color = color
        stroke.alpha = 255
        stroke.strokeWidth = d(4f)
        canvas.drawPath(path, stroke)
    }

    private fun drawTag(canvas: Canvas, text: String, x: Float, y: Float, color: Int) {
        if (text.isBlank()) return
        labelPaint.textSize = d(11f)
        val t = if (text.length > 34) text.take(33) + "…" else text
        val w = labelPaint.measureText(t) + d(12f)
        val h = d(20f)
        val left = x.coerceIn(0f, max(0f, width - w))
        val top = (y - h).coerceAtLeast(0f)
        fillPaint.color = color
        fillPaint.alpha = 235
        canvas.drawRoundRect(RectF(left, top, left + w, top + h), d(6f), d(6f), fillPaint)
        labelPaint.color = Color.WHITE
        canvas.drawText(t, left + d(6f), top + d(14f), labelPaint)
    }

    /** A solid patch that covers the original text and shows the translation in the same place, shrinking the font to fit. */
    private fun drawTextPatch(canvas: Canvas, r: RectF, text: String, fill: Int, textColor: Int) {
        if (text.isBlank() || r.width() < d(8f) || r.height() < d(8f)) return
        fillPaint.color = if (fill != 0) fill else 0xFFFFFFFF.toInt()
        fillPaint.alpha = 255
        canvas.drawRoundRect(r, d(4f), d(4f), fillPaint)
        bodyPaint.color = textColor
        var size = min(d(20f), r.height() * 0.8f)
        val minSize = d(8f)
        val avail = max(1, (r.width() - d(6f)).toInt())
        var layout: StaticLayout
        while (true) {
            bodyPaint.textSize = size
            layout = StaticLayout.Builder.obtain(text, 0, text.length, bodyPaint, avail)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            if (layout.height <= r.height() - d(2f) || size <= minSize) break
            size -= d(1f)
        }
        canvas.save()
        canvas.clipRect(r)
        canvas.translate(r.left + d(3f), r.top + max(0f, (r.height() - layout.height) / 2f))
        layout.draw(canvas)
        canvas.restore()
    }
}

/** Adds and removes one [HighlightLayer] window. Works from FloatingService (application overlay) and ControlService (accessibility overlay). */
class LayerHost(private val ctx: Context, private val windowType: Int) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var layer: HighlightLayer? = null

    val isShowing: Boolean get() = layer != null

    fun show(marks: List<HighlightLayer.Mark>, pulse: Boolean = true) {
        val l = layer ?: HighlightLayer(ctx).also {
            it.pulse = pulse
            try {
                wm.addView(it, OverlayUi.layerParams(windowType))
                layer = it
            } catch (t: Throwable) {
                return
            }
        }
        l.setMarks(marks)
    }

    fun hide() {
        layer?.let { runCatching { wm.removeView(it) } }
        layer = null
    }
}
