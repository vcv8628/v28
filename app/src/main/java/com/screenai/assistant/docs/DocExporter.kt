package com.screenai.assistant.docs

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The most recent file made by the app, so Assist can attach it to an email. */
object LastFile {
    @Volatile var saved: DocExporter.Saved? = null
}

/** Builds real PDF and Word (.docx) files from Markdown-ish text, with no extra libraries. */
object DocExporter {

    enum class Format(val ext: String, val mime: String) {
        PDF("pdf", "application/pdf"),
        DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        HTML("html", "text/html"),
        MD("md", "application/octet-stream"),
        TXT("txt", "text/plain"),
        ZIP("zip", "application/zip")
    }

    class Saved(val uri: Uri, val where: String, val mime: String)

    private enum class Kind { H1, H2, H3, BULLET, NUMBER, PARA }
    private class Block(val kind: Kind, val text: String)

    // ------------------------------------------------------------------ parsing
    private fun parse(md: String): List<Block> {
        val out = ArrayList<Block>()
        for (raw in md.replace("\r", "").lines()) {
            val t = raw.trim()
            if (t.isEmpty() || t.startsWith("```")) continue
            when {
                t.startsWith("### ") -> out.add(Block(Kind.H3, t.drop(4).trim()))
                t.startsWith("## ") -> out.add(Block(Kind.H2, t.drop(3).trim()))
                t.startsWith("# ") -> out.add(Block(Kind.H1, t.drop(2).trim()))
                t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ") -> out.add(Block(Kind.BULLET, t.drop(2).trim()))
                Regex("^\\d+[.)]\\s+.*").matches(t) -> out.add(Block(Kind.NUMBER, t))
                else -> out.add(Block(Kind.PARA, t))
            }
        }
        if (out.isEmpty()) out.add(Block(Kind.PARA, md.trim()))
        return out
    }

    private fun plain(s: String) = s.replace("**", "").replace("__", "").replace("`", "")

    fun title(md: String): String {
        val first = md.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("```") } ?: ""
        val cleaned = plain(first.trimStart('#', '-', '*', '•', ' '))
        return cleaned.take(60).ifBlank { "ProtoAI" }
    }

    private fun fileName(md: String): String =
        title(md).replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifBlank { "ProtoAI" }

    // ---------------------------------------------------------------------- PDF
    fun toPdf(md: String): ByteArray {
        val pageW = 595
        val pageH = 842
        val margin = 48
        val doc = PdfDocument()
        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
        var canvas = page.canvas
        var y = margin.toFloat()

        fun newPage() {
            doc.finishPage(page)
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
            canvas = page.canvas
            y = margin.toFloat()
        }

        for (b in parse(md)) {
            val size: Float
            val bold: Boolean
            val before: Float
            val after: Float
            val indent: Float
            when (b.kind) {
                Kind.H1 -> { size = 22f; bold = true; before = 0f; after = 8f; indent = 0f }
                Kind.H2 -> { size = 16f; bold = true; before = 14f; after = 4f; indent = 0f }
                Kind.H3 -> { size = 13.5f; bold = true; before = 10f; after = 3f; indent = 0f }
                Kind.BULLET -> { size = 11.5f; bold = false; before = 0f; after = 3f; indent = 16f }
                Kind.NUMBER -> { size = 11.5f; bold = false; before = 0f; after = 3f; indent = 4f }
                Kind.PARA -> { size = 11.5f; bold = false; before = 0f; after = 6f; indent = 0f }
            }
            val text = plain(b.text)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                color = Color.BLACK
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val width = (pageW - 2 * margin - indent).toInt()
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setLineSpacing(0f, 1.2f)
                .build()

            if (y > margin) y += before
            for (i in 0 until layout.lineCount) {
                val top = layout.getLineTop(i)
                val h = (layout.getLineBottom(i) - top).toFloat()
                if (y + h > pageH - margin) newPage()
                val baseline = y + (layout.getLineBaseline(i) - top)
                if (i == 0 && b.kind == Kind.BULLET) canvas.drawText("•", margin.toFloat(), baseline, paint)
                canvas.drawText(text, layout.getLineStart(i), layout.getLineEnd(i), margin + indent, baseline, paint)
                y += h
            }
            y += after
        }
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    // --------------------------------------------------------------------- DOCX
    private fun esc(s: String) = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun run(text: String, bold: Boolean, halfPoints: Int): String {
        if (text.isEmpty()) return ""
        val b = if (bold) "<w:b/>" else ""
        return "<w:r><w:rPr>$b<w:sz w:val=\"$halfPoints\"/></w:rPr><w:t xml:space=\"preserve\">${esc(text)}</w:t></w:r>"
    }

    private fun runs(text: String, allBold: Boolean, halfPoints: Int): String {
        val clean = text.replace("__", "").replace("`", "")
        val sb = StringBuilder()
        clean.split("**").forEachIndexed { i, part -> sb.append(run(part, allBold || i % 2 == 1, halfPoints)) }
        return sb.toString()
    }

    fun toDocx(md: String): ByteArray {
        val body = StringBuilder()
        for (b in parse(md)) {
            val ppr: String
            val content: String
            when (b.kind) {
                Kind.H1 -> { ppr = "<w:spacing w:before=\"0\" w:after=\"160\"/>"; content = runs(b.text, true, 40) }
                Kind.H2 -> { ppr = "<w:keepNext/><w:spacing w:before=\"280\" w:after=\"80\"/>"; content = runs(b.text, true, 30) }
                Kind.H3 -> { ppr = "<w:keepNext/><w:spacing w:before=\"200\" w:after=\"60\"/>"; content = runs(b.text, true, 26) }
                Kind.BULLET -> { ppr = "<w:spacing w:after=\"60\"/><w:ind w:left=\"540\" w:hanging=\"270\"/>"; content = run("•  ", false, 22) + runs(b.text, false, 22) }
                Kind.NUMBER -> { ppr = "<w:spacing w:after=\"60\"/><w:ind w:left=\"540\" w:hanging=\"360\"/>"; content = runs(b.text, false, 22) }
                Kind.PARA -> { ppr = "<w:spacing w:after=\"120\"/>"; content = runs(b.text, false, 22) }
            }
            body.append("<w:p><w:pPr>").append(ppr).append("</w:pPr>").append(content).append("</w:p>")
        }
        val document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" +
            body +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
            "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
            "</w:sectPr></w:body></w:document>"
        val contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "</Types>"
        val rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "</Relationships>"

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("[Content_Types].xml", contentTypes)
            add("_rels/.rels", rels)
            add("word/document.xml", document)
        }
        return out.toByteArray()
    }

    // --------------------------------------------------------------------- HTML
    private fun inlineHtml(s: String): String {
        var t = esc(s)
        t = Regex("\\*\\*(.+?)\\*\\*").replace(t, "<strong>\$1</strong>")
        t = Regex("`([^`]+)`").replace(t, "<code>\$1</code>")
        return t
    }

    fun toHtml(md: String): String {
        val sb = StringBuilder()
        var list: String? = null
        fun closeList() {
            val l = list
            if (l != null) sb.append("</").append(l).append(">\n")
            list = null
        }
        for (b in parse(md)) {
            when (b.kind) {
                Kind.BULLET -> {
                    if (list != "ul") { closeList(); sb.append("<ul>\n"); list = "ul" }
                    sb.append("<li>").append(inlineHtml(b.text)).append("</li>\n")
                }
                Kind.NUMBER -> {
                    if (list != "ol") { closeList(); sb.append("<ol>\n"); list = "ol" }
                    sb.append("<li>").append(inlineHtml(b.text.replace(Regex("^\\d+[.)]\\s+"), ""))).append("</li>\n")
                }
                else -> {
                    closeList()
                    val tag = when (b.kind) {
                        Kind.H1 -> "h1"
                        Kind.H2 -> "h2"
                        Kind.H3 -> "h3"
                        else -> "p"
                    }
                    sb.append("<").append(tag).append(">").append(inlineHtml(b.text)).append("</").append(tag).append(">\n")
                }
            }
        }
        closeList()
        val css = "body{font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;max-width:760px;margin:0 auto;padding:20px;" +
            "line-height:1.65;color:#1b1830;background:#fff}h1{color:#5b4bdb;margin-top:0}" +
            "h2{border-bottom:2px solid #ece9ff;padding-bottom:4px;margin-top:1.6em}" +
            "code{background:#f1eeff;padding:2px 6px;border-radius:5px}li{margin:4px 0}"
        return "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n" +
            "<title>" + esc(title(md)) + "</title>\n<style>" + css + "</style>\n</head>\n<body>\n" +
            sb + "</body>\n</html>\n"
    }

    // ------------------------------------------------------------------ photos
    private fun photosToPdf(photos: List<ByteArray>): ByteArray {
        val pageW = 595
        val pageH = 842
        val margin = 24
        val doc = PdfDocument()
        var count = 0
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (bytes in photos) {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
            count++
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, count).create())
            val scale = minOf((pageW - 2 * margin).toFloat() / bmp.width, (pageH - 2 * margin).toFloat() / bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            val left = (pageW - w) / 2f
            val top = (pageH - h) / 2f
            page.canvas.drawBitmap(bmp, null, RectF(left, top, left + w, top + h), paint)
            doc.finishPage(page)
            bmp.recycle()
        }
        if (count == 0) {
            doc.close()
            throw IllegalStateException("The photos couldn't be read")
        }
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    private fun photosToDocx(photos: List<ByteArray>): ByteArray {
        val maxW = 6_100_000L
        val maxH = 8_600_000L
        val body = StringBuilder()
        val rels = StringBuilder()
        photos.forEachIndexed { i, bytes ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            val w = if (o.outWidth > 0) o.outWidth else 1000
            val h = if (o.outHeight > 0) o.outHeight else 1400
            val s = minOf(maxW.toDouble() / w, maxH.toDouble() / h)
            val cx = (w * s).toLong()
            val cy = (h * s).toLong()
            val n = i + 1
            val rid = "rId" + (i + 10)
            rels.append("<Relationship Id=\"$rid\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/image$n.jpeg\"/>")
            val pPr = if (i > 0) "<w:pPr><w:pageBreakBefore/></w:pPr>" else ""
            body.append("<w:p>").append(pPr)
                .append("<w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
                .append("<wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"$n\" name=\"Picture $n\"/>")
                .append("<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
                .append("<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                .append("<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                .append("<pic:nvPicPr><pic:cNvPr id=\"$n\" name=\"image$n.jpeg\"/><pic:cNvPicPr/></pic:nvPicPr>")
                .append("<pic:blipFill><a:blip r:embed=\"$rid\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                .append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm>")
                .append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic>")
                .append("</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")
        }
        val document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
            "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
            "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"><w:body>" +
            body +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
            "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
            "</w:sectPr></w:body></w:document>"
        val contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "</Types>"
        val rootRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "</Relationships>"
        val docRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + rels + "</Relationships>"

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            add("[Content_Types].xml", contentTypes.toByteArray(Charsets.UTF_8))
            add("_rels/.rels", rootRels.toByteArray(Charsets.UTF_8))
            add("word/document.xml", document.toByteArray(Charsets.UTF_8))
            add("word/_rels/document.xml.rels", docRels.toByteArray(Charsets.UTF_8))
            photos.forEachIndexed { i, bytes -> add("word/media/image" + (i + 1) + ".jpeg", bytes) }
        }
        return out.toByteArray()
    }

    /** Turns several JPEG photos into one PDF or Word file (one photo per page). Blocking. */
    fun exportPhotos(context: Context, photos: List<ByteArray>, format: Format): Saved {
        require(photos.isNotEmpty()) { "No photos" }
        val bytes = if (format == Format.DOCX) photosToDocx(photos) else photosToPdf(photos)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return save(context, "protoV9 photos $stamp.${format.ext}", format.mime, bytes)
    }

    // ------------------------------------------------------------ save / share
    /** Blocking (file IO). Call from a background dispatcher. */
    fun export(context: Context, md: String, format: Format): Saved {
        val bytes = render(md, format)
        val name = fileName(md) + "." + format.ext
        return save(context, name, format.mime, bytes).also { LastFile.saved = it }
    }

    /** Saves a camera photo into Pictures/ProtoAI so it shows up in the gallery. */
    fun saveToGallery(context: Context, bytes: ByteArray, mime: String = "image/jpeg", index: Int = 0): Saved {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val name = "ProtoAI_${stamp}_$index.jpg"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ProtoAI")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Couldn't create a picture")
            (resolver.openOutputStream(uri) ?: throw IllegalStateException("Couldn't write the picture")).use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return Saved(uri, "Pictures/ProtoAI/$name", mime)
        }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
        val dir = File(base, "ProtoAI").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        return Saved(FileProvider.getUriForFile(context, context.packageName + ".files", file), file.absolutePath, mime)
    }

    private fun render(md: String, format: Format): ByteArray = when (format) {
        Format.PDF -> toPdf(md)
        Format.DOCX -> toDocx(md)
        Format.PPTX -> toPptx(md)
        Format.HTML -> toHtml(md).toByteArray(Charsets.UTF_8)
        Format.MD -> md.trim().toByteArray(Charsets.UTF_8)
        Format.TXT -> toText(md).toByteArray(Charsets.UTF_8)
        Format.ZIP -> bundle(md)
    }

    /** One zip with the same content as PDF, Word, PowerPoint, HTML and Markdown. */
    private fun bundle(md: String): ByteArray {
        val base = fileName(md)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for (f in listOf(Format.PDF, Format.DOCX, Format.PPTX, Format.HTML, Format.MD)) {
                zip.putNextEntry(ZipEntry(base + "." + f.ext))
                zip.write(render(md, f))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun toText(md: String): String {
        val sb = StringBuilder()
        for (b in parse(md)) {
            when (b.kind) {
                Kind.H1 -> sb.append(plain(b.text).uppercase()).append("\n\n")
                Kind.H2, Kind.H3 -> sb.append('\n').append(plain(b.text)).append('\n')
                Kind.BULLET -> sb.append("- ").append(plain(b.text)).append('\n')
                Kind.NUMBER, Kind.PARA -> sb.append(plain(b.text)).append('\n')
            }
        }
        return sb.toString().trim() + "\n"
    }

    // --------------------------------------------------------------------- PPTX
    fun toPptx(md: String): ByteArray {
        val slides = ArrayList<PptxBuilder.Slide>()
        val fallbackTitle = title(md)
        var slideTitle = ""
        var bullets = ArrayList<String>()
        var chars = 0
        var started = false

        fun flush() {
            if (!started) return
            slides.add(PptxBuilder.Slide(slideTitle, bullets))
            bullets = ArrayList()
            chars = 0
        }

        fun addBullet(text: String) {
            if (!started) {
                slideTitle = fallbackTitle
                started = true
            }
            val clean = plain(text)
            if (bullets.size >= 6 || chars + clean.length > 800) {
                val previous = slideTitle
                flush()
                slideTitle = if (previous.endsWith("(cont.)")) previous else "$previous (cont.)"
            }
            bullets.add(clean)
            chars += clean.length
        }

        for (b in parse(md)) {
            when (b.kind) {
                Kind.H1, Kind.H2 -> {
                    flush()
                    slideTitle = plain(b.text)
                    started = true
                }
                else -> addBullet(b.text)
            }
        }
        flush()
        return PptxBuilder.build(slides)
    }

    /** Saves any bytes (a document, a code file...) into Downloads/ScreenAI. Blocking. */
    fun saveBytes(context: Context, name: String, mime: String, bytes: ByteArray): Saved = save(context, name, mime, bytes)

    private fun save(context: Context, name: String, mime: String, bytes: ByteArray): Saved {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ProtoAI")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Couldn't create a file in Downloads")
            val stream = resolver.openOutputStream(uri) ?: throw IllegalStateException("Couldn't write the file")
            stream.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return Saved(uri, "Downloads/ProtoAI/$name", mime)
        }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        val dir = File(base, "ProtoAI").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        return Saved(uri, file.absolutePath, mime)
    }

    fun open(context: Context, saved: Saved) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(saved.uri, saved.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "No app found to open this file. It is saved in ${saved.where}", Toast.LENGTH_LONG).show()
        }
    }

    fun share(context: Context, saved: Saved) {
        val send = Intent(Intent.ACTION_SEND)
            .setType(saved.mime)
            .putExtra(Intent.EXTRA_STREAM, saved.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(context, "Couldn't open the share sheet", Toast.LENGTH_LONG).show()
        }
    }
}
