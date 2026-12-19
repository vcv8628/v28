package com.screenai.assistant.control

/**
 * Tiny text view of a screen for 1B-1.5B local models (they can't see pictures and choke on long prompts).
 * Keeps at most [MAX_ELEMENTS] elements (editable fields first, then tappable, scrollable, plain text), about 1,000 tokens.
 * Element ids are the SAME indices the agent uses, so an answer like {"do":"tap","id":7} maps straight back to the real node.
 */
object CompactScreen {
    const val MAX_ELEMENTS = 40
    private const val MAX_CHARS = 3400

    class Item(
        val index: Int,
        val label: String,
        val tap: Boolean,
        val edit: Boolean,
        val scroll: Boolean,
        val checked: Boolean,
        val cx: Int,
        val cy: Int
    )

    /** Agent preset for the 1B local models: top 15 elements, under ~250 tokens, so prompt prefill takes well under a second. */
    fun buildAgent(pkg: String, items: List<Item>): String =
        build(pkg, items, maxElements = 15, maxChars = 900, labelLen = 28, coords = false, header = false)

    fun build(
        pkg: String, items: List<Item>, maxElements: Int = MAX_ELEMENTS, maxChars: Int = MAX_CHARS,
        labelLen: Int = 40, coords: Boolean = true, header: Boolean = true
    ): String {
        fun rank(i: Item): Int = when {
            i.edit -> 0
            i.tap && i.label.isNotBlank() -> 1
            i.scroll -> 2
            i.label.isNotBlank() -> 3
            else -> 4
        }
        val chosen = items.filter { it.label.isNotBlank() || it.edit || it.scroll }
            .sortedWith(compareBy({ rank(it) }, { it.index }))
            .take(maxElements)
            .sortedBy { it.index }
        val sb = StringBuilder()
        if (header) sb.append("App: ").append(pkg).append("\nElements (id label flags [x,y]):\n")
        else sb.append(pkg.substringAfterLast('.')).append(":\n")
        for (i in chosen) {
            val flags = buildList {
                if (i.tap) add("tap")
                if (i.edit) add("edit")
                if (i.scroll) add("scroll")
                if (i.checked) add("on")
            }.joinToString(",")
            val line = "[" + i.index + "] " + i.label.replace('\n', ' ').take(labelLen) +
                (if (flags.isNotEmpty()) " {$flags}" else "") + (if (coords) " [" + i.cx + "," + i.cy + "]" else "") + "\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString()
    }
}
