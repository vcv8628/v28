package com.screenai.assistant.control

/**
 * Remembers the last readable screen as compact text for ~3 minutes. Assist opens its own window on top of the app you
 * were using, so the floating service stores the screen here just before launching it; an offline model can then answer
 * "reply to this" without any screenshot.
 */
object ScreenContextCache {
    private const val FRESH_MS = 3 * 60 * 1000L

    @Volatile private var text = ""
    @Volatile private var at = 0L

    fun put(read: ScreenRead?) {
        if (read == null) return
        val items = read.nodes.map {
            CompactScreen.Item(it.index, it.label, it.clickable, it.editable, it.scrollable, it.checked, it.bounds.centerX(), it.bounds.centerY())
        }
        text = CompactScreen.build(read.pkg, items, maxChars = 1800, labelLen = 60, coords = false, header = true)
        at = System.currentTimeMillis()
    }

    /** The cached screen text, or "" when nothing fresh is stored. */
    fun get(): String = if (text.isNotBlank() && System.currentTimeMillis() - at < FRESH_MS) text else ""
}
