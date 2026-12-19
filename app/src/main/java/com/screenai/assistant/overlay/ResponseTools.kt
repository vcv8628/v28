package com.screenai.assistant.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.pin.Pinboard

/** One-tap helpers shown under every answer: copy just the code or the maths, or pin the answer to the Pinboard. */
object ResponseTools {
    private val FENCE = Regex("```[A-Za-z+#]*[ \\t]*\\r?\\n([\\s\\S]*?)```")
    private val MATH_LINE = Regex("[=√²³×÷≈≤≥∑∫π±]|\\d\\s*[+\\-*/^]\\s*\\d")

    /** The code block of an answer (first fenced block, else lines that look like code), or its maths lines; null if neither is there. */
    fun codeOrMath(text: String): Pair<String, String>? {
        FENCE.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList().takeIf { it.isNotEmpty() }
            ?.let { return "code" to it.joinToString("\n\n") }
        val lines = text.lines()
        val codey = lines.filter { l ->
            val t = l.trim()
            t.isNotEmpty() && (l.startsWith("    ") || l.startsWith("\t") || Regex("^(def |class |fun |val |var |import |#include|for \\(|if \\(|while \\(|return |public |private |function |const |let )").containsMatchIn(t) || t.endsWith(";") || t.endsWith("{") || t == "}")
        }
        if (codey.size >= 2) return "code" to codey.joinToString("\n") { it.trimEnd() }
        val math = lines.map { it.trim() }.filter { it.length in 3..160 && MATH_LINE.containsMatchIn(it) }
        if (math.isNotEmpty()) return "math" to math.joinToString("\n")
        return null
    }

    fun copy(ctx: Context, text: String, what: String = "Copied") {
        try {
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ProtoAI", text))
            Toast.makeText(ctx, what, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(ctx, "Couldn't copy", Toast.LENGTH_SHORT).show()
        }
    }

    /** Saves an answer as a Pinboard checklist for the app that is open (one line per item). Returns the message to show. */
    fun pin(ctx: Context, title: String, text: String): String {
        val pkg = ControlService.lastExternalPkg.value.ifBlank { ControlService.foregroundPkg.value }
        if (pkg.isBlank()) return "Open an app first, then pin the answer to it."
        val lines = text.lines().map { it.trim().trimStart('-', '•', '*', ' ') }.filter { it.isNotEmpty() }.take(14).map { it.take(160) }
        if (lines.isEmpty()) return "Nothing to pin."
        val label = runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        Pinboard.add(ctx, Pinboard.Pin(System.currentTimeMillis(), Pinboard.SCREEN, title.take(40).ifBlank { "Answer" }, pkg, "",
            lines.map { Pinboard.Item(it, false) }.toMutableList(), "", label, null))
        return "Pinned to $label."
    }

    /** A compact row: 📋 Copy code / Copy math (only when the answer has some), 📋 Copy, 📌 Pin. */
    fun actionRow(ctx: Context, text: String, title: String = "Answer"): View {
        fun chip(label: String, onClick: () -> Unit) = TextView(ctx).apply {
            this.text = label
            textSize = 11.5f
            setTextColor(OverlayUi.TEXT)
            gravity = Gravity.CENTER
            background = OverlayUi.rounded(OverlayUi.SECONDARY, OverlayUi.dp(ctx, 12))
            setPadding(OverlayUi.dp(ctx, 10), OverlayUi.dp(ctx, 5), OverlayUi.dp(ctx, 10), OverlayUi.dp(ctx, 5))
            setOnClickListener { try { onClick() } catch (t: Throwable) { } }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val cm = codeOrMath(text)
        if (cm != null) row.addView(chip("📋 Copy ${cm.first}") { copy(ctx, cm.second, "Copied the ${cm.first}") })
        row.addView(chip("📋 Copy") { copy(ctx, text) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = if (cm != null) OverlayUi.dp(ctx, 6) else 0 })
        row.addView(chip("📌 Pin") { Toast.makeText(ctx, pin(ctx, title, text), Toast.LENGTH_SHORT).show() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = OverlayUi.dp(ctx, 6) })
        return row
    }
}
