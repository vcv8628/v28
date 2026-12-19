package com.screenai.assistant.negotiator

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import com.screenai.assistant.Prefs
import com.screenai.assistant.docs.DocExporter
import com.screenai.assistant.knowledge.KnowledgeBase
import java.io.File

/**
 * Feature #8 helper. Supplies the agent with the owner's own facts (profile + Personal Brain notes) and the names of files
 * the owner allowed it to attach. Nothing leaves the device except the few snippets sent to Gemini with each step.
 */
object Negotiator {
    class Preset(val title: String, val goal: String)

    val PRESETS = listOf(
        Preset(
            "Refund request",
            "Open the support chat for my order on the screen and ask for a full refund. Give the order details from my notes, stay polite and firm, and reply to the agent's messages until the refund is confirmed."
        ),
        Preset(
            "Flight delay claim",
            "In the airline's support chat on screen, claim the compensation I'm entitled to for my delayed or cancelled flight. Use the booking and flight details from my notes and attach the boarding pass or booking file if asked."
        ),
        Preset(
            "Internet bill discount",
            "In my internet provider's support chat on screen, negotiate a lower monthly bill. Mention my plan and how long I've been a customer from my notes, and ask for the best loyalty or retention offer. Do not accept anything that raises my price."
        ),
        Preset(
            "Job application",
            "Fill in the job application form on screen using my profile and resume notes. Go page by page, attach my resume file when asked, and stop for my confirmation before the final submit."
        )
    )

    private const val FILES_KEY = "negotiator_files"

    /** Facts block for one agent step. The screen text is used only to find relevant notes. */
    fun facts(context: Context, goal: String, screen: String): String {
        val labels = Regex("\"([^\"]{3,})\"").findAll(screen).map { it.groupValues[1] }.toList().takeLast(12).joinToString(" ")
        val query = "$goal $labels"
        val sb = StringBuilder()
        val profile = Prefs.personalProfile(context).trim()
        if (profile.isNotEmpty()) sb.append("Owner profile: ").append(profile.take(1200)).append("\n\n")
        val notes = KnowledgeBase.retrieve(context, query, limit = 5)
        if (notes.isNotBlank()) {
            // drop the first instruction line ("cite source titles"): these notes must not be quoted back into chat messages
            sb.append("Owner notes:\n").append(notes.substringAfter("\n", notes).trim()).append("\n\n")
        }
        val files = availableFiles(context)
        if (files.isNotEmpty()) sb.append("Files available to attach (in the file picker, Downloads/ProtoAI): ").append(files.joinToString(", ")).append("\n")
        return sb.toString().trim().take(5000)
    }

    /** Files the owner staged for attaching, plus whatever is listable in Downloads/ProtoAI. */
    fun availableFiles(context: Context): List<String> {
        val staged = Prefs.getText(context, FILES_KEY, "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val listed = runCatching {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ProtoAI")
                .listFiles()?.filter { it.isFile }?.map { it.name } ?: emptyList()
        }.getOrDefault(emptyList())
        return (staged + listed).distinct().take(30)
    }

    /** Copies a file the owner picked into Downloads/ProtoAI (so the system file picker can find it) and remembers its name. */
    fun stage(context: Context, uri: Uri): Result<String> = try {
        var name = "file"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("Couldn't read that file.")
        require(bytes.size <= 20 * 1024 * 1024) { "That file is bigger than 20 MB." }
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        DocExporter.saveBytes(context, name, mime, bytes)
        val all = (availableFiles(context) + name).distinct().take(30)
        Prefs.putText(context, FILES_KEY, all.joinToString("\n"))
        Result.success(name)
    } catch (t: Throwable) {
        Result.failure(t)
    }

    fun clearStaged(context: Context) = Prefs.putText(context, FILES_KEY, "")
}
