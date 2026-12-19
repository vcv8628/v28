package com.screenai.assistant.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.screenai.assistant.Speaker
import com.screenai.assistant.code.CodeRunner
import com.screenai.assistant.pin.Pinboard

private fun windowManager(ctx: Context) = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
private const val OVERLAY = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

/** A small floating pill near the bottom of the screen with a message and buttons (used by X-Ray, Remix, Game HUD). */
class ChipOverlay(private val ctx: Context) {
    private var view: View? = null
    val isShowing: Boolean get() = view != null

    fun show(text: String, actions: List<Pair<String, () -> Unit>>, bottomDp: Int = 96) {
        hide()
        OverlayUi.refresh(ctx)
        val card = OverlayUi.card(ctx)
        if (text.isNotBlank()) card.addView(OverlayUi.body(ctx, text))
        if (actions.isNotEmpty()) {
            val row = OverlayUi.row(ctx)
            actions.forEachIndexed { i, (label, action) ->
                row.addView(OverlayUi.button(ctx, label, i == 0) { action() }, OverlayUi.weighted(ctx, if (i == 0) 0 else 8))
            }
            card.addView(row, OverlayUi.lp(ctx, if (text.isBlank()) 0 else 8))
        }
        val p = WindowManager.LayoutParams(
            (ctx.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT, OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = OverlayUi.dp(ctx, bottomDp)
        }
        try {
            windowManager(ctx).addView(card, p)
            view = card
        } catch (t: Throwable) {
            view = null
        }
    }

    fun setVisible(visible: Boolean) {
        view?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun hide() {
        view?.let { runCatching { windowManager(ctx).removeView(it) } }
        view = null
    }
}

/** Feature #5: full-screen distraction-free reading layer with text size, theme and read-aloud controls. */
class ReaderOverlay(private val ctx: Context) {
    private var view: View? = null
    private var themeIndex = 0
    private val themes = listOf(0xFFFFFBF2.toInt() to 0xFF2B2B2B.toInt(), 0xFF121212.toInt() to 0xFFE6E6E6.toInt(), 0xFFF4ECD8.toInt() to 0xFF3B3226.toInt())
    val isShowing: Boolean get() = view != null

    fun show(title: String, body: String, onClose: () -> Unit) {
        hide()
        OverlayUi.refresh(ctx)
        var size = 18f
        val head = TextView(ctx).apply { text = title; textSize = 22f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val text = TextView(ctx).apply { this.text = body; textSize = size; setLineSpacing(0f, 1.3f) }
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val pad = OverlayUi.dp(ctx, 18)

        fun paint() {
            val (bg, fg) = themes[themeIndex]
            root.setBackgroundColor(bg)
            head.setTextColor(fg)
            text.setTextColor(fg)
        }

        fun tool(label: String, action: () -> Unit): TextView = TextView(ctx).apply {
            this.text = label
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = OverlayUi.rounded(0xCC333333.toInt(), OverlayUi.dp(ctx, 12))
            setPadding(OverlayUi.dp(ctx, 12), OverlayUi.dp(ctx, 8), OverlayUi.dp(ctx, 12), OverlayUi.dp(ctx, 8))
            setOnClickListener { action() }
        }

        var speaking = false
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = OverlayUi.dp(ctx, 8) } }
        bar.addView(tool("A−") { size = (size - 2f).coerceAtLeast(12f); text.textSize = size }, lp())
        bar.addView(tool("A+") { size = (size + 2f).coerceAtMost(34f); text.textSize = size }, lp())
        bar.addView(tool("🌓") { themeIndex = (themeIndex + 1) % themes.size; paint() }, lp())
        val listen = tool("🔊") {}
        listen.setOnClickListener {
            if (speaking) { Speaker.stop(); speaking = false; listen.text = "🔊" } else { Speaker.speak(ctx, body) { speaking = false; listen.text = "🔊" }; speaking = true; listen.text = "⏹" }
        }
        bar.addView(listen, lp())
        bar.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(tool("✕") { Speaker.stop(); onClose() }, lp())

        content.addView(head)
        content.addView(text, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = OverlayUi.dp(ctx, 12) })
        content.setPadding(pad, pad, pad, pad * 3)
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(pad / 2, OverlayUi.dp(ctx, 36), pad / 2, pad / 2)
        })
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        paint()
        val p = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try {
            windowManager(ctx).addView(root, p)
            view = root
        } catch (t: Throwable) {
            view = null
        }
    }

    fun hide() {
        view?.let { runCatching { windowManager(ctx).removeView(it) } }
        view = null
    }
}

/** Feature #7: a draggable floating window that runs a generated mini-app in a locked-down WebView (no network, no files). */
class MiniAppOverlay(private val ctx: Context) {
    private var view: View? = null
    private var web: WebView? = null
    val isShowing: Boolean get() = view != null

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun show(title: String, html: String, onClose: () -> Unit) {
        hide()
        OverlayUi.refresh(ctx)
        val wm = windowManager(ctx)
        val m = ctx.resources.displayMetrics
        val w = WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.blockNetworkLoads = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean = true
            }
            setBackgroundColor(Color.WHITE)
            loadDataWithBaseURL(null, CodeRunner.prepareMiniApp(html), "text/html", "utf-8", null)
        }
        val card = OverlayUi.card(ctx)
        val head = OverlayUi.row(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(OverlayUi.title(ctx, "✨ " + title.take(28)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(OverlayUi.button(ctx, "✕", false) { onClose() }.also { it.setPadding(OverlayUi.dp(ctx, 12), OverlayUi.dp(ctx, 6), OverlayUi.dp(ctx, 12), OverlayUi.dp(ctx, 6)) })
        card.addView(head)
        card.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (m.heightPixels * 0.42f).toInt()).apply { topMargin = OverlayUi.dp(ctx, 8) })
        val p = WindowManager.LayoutParams(
            (m.widthPixels * 0.86f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (m.widthPixels * 0.07f).toInt()
            y = OverlayUi.dp(ctx, 120)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
        head.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0; var sy = 0; var dx = 0f; var dy = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = p.x; sy = p.y; dx = e.rawX; dy = e.rawY }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = (sx + e.rawX - dx).toInt().coerceIn(0, (m.widthPixels - p.width).coerceAtLeast(0))
                        p.y = (sy + e.rawY - dy).toInt().coerceIn(0, (m.heightPixels - OverlayUi.dp(ctx, 120)).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(card, p) }
                    }
                }
                return true
            }
        })
        try {
            wm.addView(card, p)
            view = card
            web = w
        } catch (t: Throwable) {
            w.destroy()
        }
    }

    fun hide() {
        view?.let { runCatching { windowManager(ctx).removeView(it) } }
        view = null
        web?.destroy()
        web = null
    }
}

/** Feature #9: a small draggable checklist that floats over the app it was pinned to. */
class PinCardOverlay(private val ctx: Context) {
    private var view: View? = null
    private var shownKey = ""
    val isShowing: Boolean get() = view != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(pins: List<Pinboard.Pin>, onToggle: (Long, Int, Boolean) -> Unit, onHide: () -> Unit) {
        val key = pins.joinToString("|") { it.id.toString() }
        if (view != null && key == shownKey) return
        hide()
        if (pins.isEmpty()) return
        shownKey = key
        OverlayUi.refresh(ctx)
        val wm = windowManager(ctx)
        val m = ctx.resources.displayMetrics
        val card = OverlayUi.card(ctx)
        val head = OverlayUi.row(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(OverlayUi.title(ctx, "📌 " + pins.first().title.take(22)).also { it.textSize = 14f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(OverlayUi.button(ctx, "–", false) { onHide() }.also { it.setPadding(OverlayUi.dp(ctx, 10), OverlayUi.dp(ctx, 2), OverlayUi.dp(ctx, 10), OverlayUi.dp(ctx, 2)) })
        card.addView(head)
        for (pin in pins) {
            pin.items.forEachIndexed { idx, item ->
                val tv = OverlayUi.body(ctx, (if (item.done) "☑ " else "☐ ") + item.text)
                tv.textSize = 13.5f
                tv.setPadding(0, OverlayUi.dp(ctx, 5), 0, OverlayUi.dp(ctx, 5))
                tv.setOnClickListener {
                    item.done = !item.done
                    tv.text = (if (item.done) "☑ " else "☐ ") + item.text
                    onToggle(pin.id, idx, item.done)
                }
                card.addView(tv)
            }
        }
        val p = WindowManager.LayoutParams(
            (m.widthPixels * 0.58f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (m.widthPixels * 0.40f).toInt()
            y = OverlayUi.dp(ctx, 140)
        }
        head.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0; var sy = 0; var dx = 0f; var dy = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = p.x; sy = p.y; dx = e.rawX; dy = e.rawY }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = (sx + e.rawX - dx).toInt().coerceIn(0, (m.widthPixels - p.width).coerceAtLeast(0))
                        p.y = (sy + e.rawY - dy).toInt().coerceIn(0, (m.heightPixels - OverlayUi.dp(ctx, 120)).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(card, p) }
                    }
                }
                return true
            }
        })
        try {
            wm.addView(card, p)
            view = card
        } catch (t: Throwable) {
            view = null
        }
    }

    fun hide() {
        view?.let { runCatching { windowManager(ctx).removeView(it) } }
        view = null
        shownKey = ""
    }
}
