package com.screenai.assistant.docs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.screenai.assistant.ai.ImageOptimizer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlin.math.max

/** A file the user stuck into a chat. Images and PDFs go to Gemini as bytes, other files as text. */
class Attachment(val name: String, val mime: String, val bytes: ByteArray?, val text: String?)

/** Carries files chosen in the floating picker back to the floating service. */
object AttachBus {
    sealed interface Event {
        class Added(val attachment: Attachment) : Event
        class Failed(val message: String) : Event
        object Cancelled : Event
    }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 4)
    val events: SharedFlow<Event> = _events
    fun emit(e: Event) {
        _events.tryEmit(e)
    }
}

object Attachments {
    private const val MAX_PDF_BYTES = 15 * 1024 * 1024
    private const val MAX_TEXT_CHARS = 120_000

    private val TEXT_EXT = setOf(
        "txt", "md", "csv", "tsv", "json", "xml", "html", "htm", "css", "js", "ts", "kt", "java", "py", "c", "h", "cpp",
        "cs", "go", "rs", "rb", "php", "sh", "sql", "yaml", "yml", "ini", "log", "tex", "swift"
    )

    /** Blocking. Call from a background dispatcher. */
    fun read(context: Context, uri: Uri): Attachment {
        val cr = context.contentResolver
        val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "file"
        val mime = cr.getType(uri).orEmpty()
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")

        return when {
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "gif") -> {
                val bmp = decodeImage(context, uri) ?: throw IOException("Couldn't open that image")
                val opt = ImageOptimizer.optimize(bmp)
                Attachment(name, opt.mimeType, opt.bytes, null)
            }
            mime == "application/pdf" || ext == "pdf" -> {
                val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Couldn't open that file")
                if (bytes.size > MAX_PDF_BYTES) throw IOException("That PDF is larger than 15 MB")
                Attachment(name, "application/pdf", bytes, null)
            }
            ext == "docx" -> Attachment(name, "text/plain", null, limit(docxText(cr.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0))))
            ext == "pptx" -> Attachment(name, "text/plain", null, limit(pptxText(cr.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0))))
            mime.startsWith("text/") || ext in TEXT_EXT -> {
                val text = cr.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: throw IOException("Couldn't open that file")
                Attachment(name, "text/plain", null, limit(text))
            }
            else -> throw IOException("This file type isn't supported yet. Images, PDF, Word, PowerPoint, text and code files work.")
        }
    }

    private fun limit(s: String): String {
        val t = s.trim()
        if (t.isEmpty()) throw IOException("No readable text found in that file")
        return if (t.length > MAX_TEXT_CHARS) t.take(MAX_TEXT_CHARS) + "\n[file shortened]" else t
    }

    private fun unescape(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun entries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                val n = e.name
                if (n == "word/document.xml" || (n.startsWith("ppt/slides/slide") && n.endsWith(".xml"))) {
                    out[n] = zip.readBytes().toString(Charsets.UTF_8)
                }
                e = zip.nextEntry
            }
        }
        return out
    }

    private fun docxText(bytes: ByteArray): String {
        val xml = entries(bytes)["word/document.xml"] ?: return ""
        return unescape(xml.replace("</w:p>", "\n").replace("<w:tab/>", "\t").replace(Regex("<[^>]+>"), ""))
    }

    private fun pptxText(bytes: ByteArray): String {
        val slides = entries(bytes).filterKeys { it.startsWith("ppt/slides/slide") }
        val sorted = slides.entries.sortedBy { Regex("(\\d+)").find(it.key.substringAfterLast('/'))?.value?.toIntOrNull() ?: 0 }
        val sb = StringBuilder()
        for ((i, e) in sorted.withIndex()) {
            sb.append("Slide ").append(i + 1).append(":\n")
            val xml = e.value.replace("</a:p>", "\n")
            for (m in Regex("<a:t[^>]*>(.*?)</a:t>|\n", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                if (m.value == "\n") sb.append('\n') else sb.append(unescape(m.groupValues[1]))
            }
            sb.append("\n\n")
        }
        return sb.toString()
    }

    private fun decodeImage(context: Context, uri: Uri): Bitmap? {
        return try {
            val cr = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 3000) sample *= 2
            val bmp = cr.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val orientation = cr.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (degrees == 0f) bmp else {
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
                if (rotated !== bmp) bmp.recycle()
                rotated
            }
        } catch (t: Throwable) {
            null
        }
    }
}
