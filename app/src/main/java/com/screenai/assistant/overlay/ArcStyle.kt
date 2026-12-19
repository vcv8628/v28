package com.screenai.assistant.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import com.screenai.assistant.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One tool that can appear in the Command Deck. */
class DeckTool(val id: String, val emoji: String, val label: String)

/**
 * Everything the "Floating & Sidebar Studio" can change. Values live in [Prefs] text slots, so they survive restarts;
 * [version] ticks on every change and FloatingService rebuilds the Neural Arc from it immediately.
 */
object ArcStyle {
    const val GLASS = 0
    const val CARBON = 1
    const val NEON = 2
    const val SOLID = 3

    val textureNames = listOf("Frosted Cyber Glass", "Carbon Matte", "Liquid Neon", "Minimal Solid")
    val spineNames = listOf("Compact 4×44", "Standard 6×58", "Bold 9×72")
    val glowNames = listOf("Off", "Subtle", "Vibrant")
    val animNames = listOf("Snappy (120 ms)", "Smooth Spring (220 ms)", "Instant")
    val idleChoices = listOf(0, 3, 5, 10)
    val dockNames = listOf("Right Edge", "Left Edge", "Auto-Snap Nearest")
    val gestureIds = listOf("jarvis", "solve", "brain", "bubble", "screenshot", "lock", "off")
    val gestureNames = listOf("Jarvis Live", "Screen Solve", "Switch AI Brain", "Toggle Bubble", "Take Screenshot", "Lock Screen", "Disabled")

    /** Which floating UI the spine opens: the Classic Grid (+ Mini workspace), the Fluid Watch Dial, or the Dial with buttons to the Classic Grid. */
    const val STYLE_CLASSIC = 0
    const val STYLE_DIAL = 1
    const val STYLE_HYBRID = 2
    val styleNames = listOf("Classic Grid + Mini Workspace", "Fluid Watch Dial", "Hybrid (Dial, with Grid / Mini buttons)")

    /** Accent presets: name, primary, secondary. Index 0 follows the app theme. */
    val accentNames = listOf("Theme", "Cyan", "Violet", "Emerald", "Amber", "Rose")
    private val accentA = intArrayOf(0, 0xFF00E5FF.toInt(), 0xFFB388FF.toInt(), 0xFF00E676.toInt(), 0xFFFFB300.toInt(), 0xFFFF4081.toInt())
    private val accentB = intArrayOf(0, 0xFF00B0FF.toInt(), 0xFF7C4DFF.toInt(), 0xFF00BFA5.toInt(), 0xFFFF6D00.toInt(), 0xFFD500F9.toInt())
    fun accentOr(default: Int) = if (accent in 1..5) accentA[accent] else default
    fun accentOr2(default: Int) = if (accent in 1..5) accentB[accent] else default
    fun accentColor() = accentOr(0xFF00E5FF.toInt())

    val hapticNames = listOf("Off", "Light", "Medium", "Strong")
    val collapseChoices = listOf(0, 5, 10, 20)

    /** Tools of the Watch Dial ring (the order is the order on the arc). */
    val dialTools = listOf(
        DeckTool("solve", "🧮", "Solve"), DeckTool("summary", "📝", "Summary"), DeckTool("translate", "🌐", "Translate"),
        DeckTool("chat", "💬", "Chat"), DeckTool("debug", "🐞", "Debug"), DeckTool("look", "📷", "Look"),
        DeckTool("capture", "🔤", "Capture"), DeckTool("pin", "📌", "Pin"), DeckTool("voice", "🎤", "Voice"),
        DeckTool("agent", "🤖", "Agent"), DeckTool("settings", "⚙️", "Settings"), DeckTool("close", "✕", "Close")
    )
    val dialHints = mapOf(
        "solve" to "Solve this screen", "summary" to "Short recap", "translate" to "Into English", "chat" to "Mini workspace",
        "debug" to "Find the bug", "look" to "Camera vision", "capture" to "Read all text", "pin" to "Pin to app",
        "voice" to "Speak a command", "agent" to "Control the screen", "settings" to "Open settings", "close" to "Back to edge"
    )

    /** Tiles of the classic popup grid (the 3-column card). */
    val gridTools = listOf(
        DeckTool("solve", "🧮", "Solve"), DeckTool("summary", "📝", "Summary"), DeckTool("translate", "🌐", "Translate"),
        DeckTool("chat", "💬", "Chat"), DeckTool("debug", "🐞", "Debug"), DeckTool("doc", "📄", "Document"),
        DeckTool("look", "📷", "Look"), DeckTool("codelab", "💻", "Code Lab"), DeckTool("voice", "🎤", "Voice"),
        DeckTool("live", "🎧", "Live"), DeckTool("agentvoice", "🎙", "Agent voice"), DeckTool("agenttask", "🤖", "Agent task"),
        DeckTool("assist", "⚡", "Assist"), DeckTool("brain", "🧠", "Brain"), DeckTool("settings", "⚙️", "Settings")
    )

    /** Chips of the Mini workspace's quick-tool row. */
    val miniTools = listOf(
        DeckTool("solve", "🧮", "Solve"), DeckTool("summary", "📝", "Summary"), DeckTool("translate", "🌐", "Translate"),
        DeckTool("debug", "🐞", "Debug"), DeckTool("look", "📷", "Look"), DeckTool("capture", "🔤", "Capture"),
        DeckTool("pin", "📌", "Pin"), DeckTool("jarvis", "🗣", "Jarvis"), DeckTool("screen", "🖥", "Screen")
    )

    val coreModes = listOf(
        DeckTool("bubble", "✦", "Bubble"),
        DeckTool("jarvis", "🗣", "Jarvis"),
        DeckTool("wake", "🎙", "Wake"),
        DeckTool("screen", "🖥", "Screen")
    )
    val tools = listOf(
        DeckTool("solve", "🧮", "Solve"),
        DeckTool("summary", "📝", "Summary"),
        DeckTool("translate", "🌐", "Translate"),
        DeckTool("debug", "🐞", "Debug"),
        DeckTool("look", "📷", "Look"),
        DeckTool("xray", "🛡", "X-Ray"),
        DeckTool("pin", "📌", "Pin"),
        DeckTool("doc", "📄", "Doc"),
        DeckTool("capture", "🔤", "Capture"),
        DeckTool("guard", "🔒", "Guard"),
        DeckTool("chat", "💬", "Chat"),
        DeckTool("more", "✨", "More")
    )

    var texture = GLASS; private set
    var spine = 1; private set
    var scale = 100; private set
    var opacity = 92; private set
    var glow = 2; private set
    var dock = 2; private set
    var idleSecs = 5; private set
    var hapticLevel = 2; private set
    val haptic: Boolean get() = hapticLevel > 0
    var overlayStyle = STYLE_CLASSIC; private set
    var accent = 0; private set
    var radiusDp = 0; private set          // 0 = automatic per surface
    var bubbleSize = 54; private set
    var deckWidth = 300; private set
    var collapseSecs = 0; private set
    var dialRadius = 140; private set
    var dialCount = 12; private set
    var dialGap = 4; private set
    var dialLabels = true; private set
    var gridHidden: Set<String> = emptySet(); private set
    var miniHidden: Set<String> = emptySet(); private set
    var dialHidden: Set<String> = emptySet(); private set
    var anim = 1; private set
    var gIn = "jarvis"; private set
    var gUp = "solve"; private set
    var gDown = "brain"; private set
    var pinned: Set<String> = emptySet(); private set
    var hidden: Set<String> = emptySet(); private set

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    fun load(c: Context) {
        fun i(k: String, d: Int) = Prefs.getText(c, "as_$k", d.toString()).toIntOrNull() ?: d
        fun set(k: String) = Prefs.getText(c, "as_$k", "").split(',').filter { it.isNotBlank() }.toSet()
        texture = i("tex", GLASS).coerceIn(0, 3)
        spine = i("spine", 1).coerceIn(0, 2)
        scale = i("scale", 100).coerceIn(80, 125)
        opacity = i("opacity", 92).coerceIn(40, 100)
        glow = i("glow", 2).coerceIn(0, 2)
        dock = i("dock", 2).coerceIn(0, 2)
        idleSecs = i("idle", 5).let { if (it in idleChoices) it else 5 }
        hapticLevel = i("hlevel", if (i("haptic", 1) == 1) 2 else 0).coerceIn(0, 3)
        overlayStyle = i("ostyle", STYLE_CLASSIC).coerceIn(0, 2)
        accent = i("accent", 0).coerceIn(0, 5)
        radiusDp = i("radius", 0).let { if (it == 0) 0 else it.coerceIn(8, 32) }
        bubbleSize = i("bsize", 54).coerceIn(40, 72)
        deckWidth = i("dwidth", 300).coerceIn(260, 360)
        collapseSecs = i("acollapse", 0).let { if (it in collapseChoices) it else 0 }
        dialRadius = i("dradius", 140).coerceIn(110, 170)
        dialCount = i("dcount", 12).coerceIn(6, 12)
        dialGap = i("dgap", 4).coerceIn(0, 10)
        dialLabels = i("dlabels", 1) == 1
        gridHidden = set("hid_grid"); miniHidden = set("hid_mini"); dialHidden = set("hid_dial")
        anim = i("anim", 1).coerceIn(0, 2)
        gIn = Prefs.getText(c, "as_gin", "jarvis").takeIf { it in gestureIds } ?: "jarvis"
        gUp = Prefs.getText(c, "as_gup", "solve").takeIf { it in gestureIds } ?: "solve"
        gDown = Prefs.getText(c, "as_gdown", "brain").takeIf { it in gestureIds } ?: "brain"
        pinned = set("pinned"); hidden = set("hidden")
    }

    fun put(c: Context, key: String, value: String) {
        Prefs.putText(c, "as_$key", value)
        load(c)
        _version.value = _version.value + 1
    }

    fun toggleIn(c: Context, key: String, id: String) {
        val cur = Prefs.getText(c, "as_$key", "").split(',').filter { it.isNotBlank() }.toMutableSet()
        if (!cur.add(id)) cur.remove(id)
        put(c, key, cur.joinToString(","))
    }

    fun reset(c: Context) {
        listOf("tex", "spine", "scale", "opacity", "glow", "dock", "idle", "haptic", "hlevel", "anim", "gin", "gup", "gdown", "pinned", "hidden",
            "ostyle", "accent", "radius", "bsize", "dwidth", "acollapse", "dradius", "dcount", "dgap", "dlabels", "hid_grid", "hid_mini", "hid_dial")
            .forEach { Prefs.putText(c, "as_$it", "") }
        Prefs.putText(c, "arc_y", ""); Prefs.putText(c, "arc_side", "R")
        load(c)
        _version.value = _version.value + 1
    }

    fun animMs(): Long = when (anim) { 0 -> 120L; 1 -> 220L; else -> 0L }
    fun spineW(d: Float) = (listOf(4, 6, 9)[spine] * d)
    fun spineH(d: Float) = (listOf(44, 58, 72)[spine] * d)
    fun glowFactor() = when (glow) { 0 -> 0f; 1 -> 0.55f; else -> 1f }
    fun alphaFactor() = opacity / 100f
    fun sc() = scale / 100f

    /** The deck / mini-card surface for the chosen texture. */
    fun surface(d: Float, radius: Float = 20f): Drawable {
        val r = (if (radiusDp > 0) radiusDp.toFloat() else radius) * d
        val d1: Drawable = when (texture) {
            CARBON -> LayerDrawable(arrayOf(
                GradientDrawable().apply { setColor(0xFF0E1117.toInt()); cornerRadius = r; setStroke(d.toInt().coerceAtLeast(1), 0x3300E5FF) },
                GridDrawable(d)
            ))
            NEON -> LayerDrawable(arrayOf(
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF00E5FF.toInt(), 0xFFB388FF.toInt())).apply { cornerRadius = r },
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF0A0F1C.toInt(), 0xFF17102E.toInt())).apply { cornerRadius = r - 2 * d }
            )).also { it.setLayerInset(1, (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt()) }
            SOLID -> GradientDrawable().apply { setColor(0xFF14181F.toInt()); cornerRadius = r; setStroke(d.toInt().coerceAtLeast(1), 0x33FFFFFF) }
            else -> GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xF0182233.toInt(), 0xE60F1420.toInt())).apply {
                cornerRadius = r; setStroke(d.toInt().coerceAtLeast(1), 0x6600E5FF)
            }
        }
        d1.alpha = (255 * alphaFactor()).toInt().coerceIn(0, 255)
        return d1
    }

    /** Faint 8dp micro-grid drawn over the Carbon Matte surface. */
    private class GridDrawable(private val d: Float) : Drawable() {
        private val p = Paint().apply { color = 0x1400E5FF; strokeWidth = 1f }
        override fun draw(canvas: Canvas) {
            val b = bounds
            val step = 8 * d
            var x = b.left + step
            while (x < b.right) { canvas.drawLine(x, b.top.toFloat(), x, b.bottom.toFloat(), p); x += step }
            var y = b.top + step
            while (y < b.bottom) { canvas.drawLine(b.left.toFloat(), y, b.right.toFloat(), y, p); y += step }
        }
        override fun setAlpha(alpha: Int) { p.alpha = (alpha * 0x14) / 255 }
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
