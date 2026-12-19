package com.screenai.assistant.control

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** One visible element of the current screen, read through the accessibility service. */
class ScreenNode(
    val index: Int,
    val label: String,
    val cls: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val scrollable: Boolean,
    val viewId: String,
    val selectedText: String,
    val info: AccessibilityNodeInfo
)

/** A snapshot of the active window: package name plus its visible elements (password fields are never included). */
class ScreenRead(val pkg: String, val nodes: List<ScreenNode>, val screenWidth: Int, val screenHeight: Int) {

    /** Same line format the agent uses: [i] Class "label" @[l,t-r,b] {flags}. */
    fun asPrompt(maxChars: Int = 9000): String {
        val sb = StringBuilder("App: ").append(pkg).append('\n')
        for (n in nodes) {
            val flags = ArrayList<String>()
            if (n.clickable) flags.add("tap")
            if (n.editable) flags.add("edit")
            if (n.scrollable) flags.add("scroll")
            if (n.checkable) flags.add(if (n.checked) "checked" else "unchecked")
            val line = StringBuilder()
            line.append('[').append(n.index).append("] ").append(n.cls)
                .append(" \"").append(n.label.take(90)).append('"')
                .append(" @[").append(n.bounds.left).append(',').append(n.bounds.top).append('-')
                .append(n.bounds.right).append(',').append(n.bounds.bottom).append(']')
            if (flags.isNotEmpty()) line.append(" {").append(flags.joinToString(",")).append('}')
            line.append('\n')
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString()
    }

    /** Compact element list for local text-only models (see [CompactScreen]). */
    fun compact(maxElements: Int = CompactScreen.MAX_ELEMENTS): String = CompactScreen.build(
        pkg,
        nodes.map {
            CompactScreen.Item(it.index, it.label, it.clickable, it.editable, it.scrollable, it.checked, it.bounds.centerX(), it.bounds.centerY())
        },
        maxElements
    )

    /** All visible text in reading order, one element per line, without duplicates. */
    fun plainText(maxChars: Int = 12000): String {
        val seen = LinkedHashSet<String>()
        for (n in nodes) {
            val t = n.label.trim()
            if (t.isNotEmpty() && !t.startsWith("hint:")) seen.add(t)
        }
        val out = seen.joinToString("\n")
        return if (out.length > maxChars) out.take(maxChars) else out
    }

    /** Text the owner has highlighted (long-press selection) on screen, if any. */
    fun selectedText(): String = nodes.map { it.selectedText }.filter { it.isNotBlank() }.joinToString("\n")

    /** Web addresses visible on screen, including a browser address bar that shows a bare domain. */
    fun urls(): List<String> {
        val found = LinkedHashSet<String>()
        val rx = Regex("https?://[^\\s\"'<>)\\]]+")
        for (n in nodes) {
            rx.findAll(n.label).forEach { found.add(it.value.trimEnd('.', ',', ';')) }
            val id = n.viewId.lowercase()
            val t = n.label.trim()
            if ((id.contains("url") || id.contains("omnibox") || id.contains("address")) &&
                t.isNotEmpty() && !t.contains(' ') && t.contains('.')
            ) {
                found.add(if (t.startsWith("http")) t else "https://$t")
            }
        }
        return found.toList()
    }

    /** Changes whenever the visible text changes (used to notice that the owner tapped something). */
    fun signature(): Int = (pkg + nodes.joinToString("|") { it.label }).hashCode()
}
