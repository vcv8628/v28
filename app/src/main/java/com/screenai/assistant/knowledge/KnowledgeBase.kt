package com.screenai.assistant.knowledge

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

/** Local, private knowledge store. Source text and indexed chunks stay on this device. */
object KnowledgeBase {
    data class Document(val id: Long, val title: String, val tags: String, val createdAt: Long, val chunkCount: Int)
    data class Match(val title: String, val text: String, val score: Int)

    private class Db(context: Context) : SQLiteOpenHelper(context.applicationContext, "screenai_knowledge.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE documents(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, tags TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE chunks(id INTEGER PRIMARY KEY AUTOINCREMENT, document_id INTEGER NOT NULL, chunk_index INTEGER NOT NULL, body TEXT NOT NULL, FOREIGN KEY(document_id) REFERENCES documents(id) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX chunks_document_idx ON chunks(document_id)")
            db.execSQL("CREATE TABLE chunk_terms(term TEXT NOT NULL, chunk_id INTEGER NOT NULL, document_id INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX chunk_terms_term_idx ON chunk_terms(term)")
            db.execSQL("CREATE INDEX chunk_terms_document_idx ON chunk_terms(document_id)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { }
    }

    @Volatile private var helper: Db? = null
    private fun db(context: Context): Db = helper ?: synchronized(this) { helper ?: Db(context).also { helper = it } }

    /** Adds a source and its overlapping text chunks atomically. Returns the new document ID. */
    fun add(context: Context, title: String, text: String, tags: String = ""): Long {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "There is no readable text to save." }
        val database = db(context).writableDatabase
        database.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("title", title.trim().ifBlank { "Untitled note" })
                put("tags", tags.trim())
                put("created_at", System.currentTimeMillis())
            }
            val id = database.insertOrThrow("documents", null, values)
            val chunks = split(clean)
            chunks.forEachIndexed { index, chunk ->
                val cv = ContentValues().apply { put("document_id", id); put("chunk_index", index); put("body", chunk) }
                val chunkId = database.insertOrThrow("chunks", null, cv)
                tokenize("$chunk $title $tags").distinct().forEach { term ->
                    val termValues = ContentValues().apply {
                        put("term", term)
                        put("chunk_id", chunkId)
                        put("document_id", id)
                    }
                    database.insertWithOnConflict("chunk_terms", null, termValues, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            database.setTransactionSuccessful()
            return id
        } finally { database.endTransaction() }
    }

    fun list(context: Context): List<Document> {
        val out = ArrayList<Document>()
        val sql = "SELECT d.id,d.title,d.tags,d.created_at,COUNT(c.id) FROM documents d LEFT JOIN chunks c ON c.document_id=d.id GROUP BY d.id ORDER BY d.created_at DESC"
        db(context).readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) out.add(Document(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4)))
        }
        return out
    }

    fun delete(context: Context, id: Long) {
        val database = db(context).writableDatabase
        database.beginTransaction()
        try {
            database.delete("chunk_terms", "document_id=?", arrayOf(id.toString()))
            database.delete("chunks", "document_id=?", arrayOf(id.toString()))
            database.delete("documents", "id=?", arrayOf(id.toString()))
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }

    /** Keyword-ranked retrieval. Returns a compact, source-labelled context block for the model. */
    fun retrieve(context: Context, query: String, limit: Int = 4): String {
        val terms = tokenize(query).distinct().filter { it.length > 2 }.toSet()
        if (terms.isEmpty()) return ""
        val matches = ArrayList<Match>()
        val placeholders = terms.joinToString(",") { "?" }
        val sql = "SELECT d.title,d.tags,c.body,COUNT(DISTINCT t.term) " +
            "FROM chunk_terms t JOIN chunks c ON c.id=t.chunk_id JOIN documents d ON d.id=c.document_id " +
            "WHERE t.term IN ($placeholders) GROUP BY c.id"
        db(context).readableDatabase.rawQuery(sql, terms.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val title = c.getString(0)
                val tags = c.getString(1)
                val body = c.getString(2)
                val titleTerms = tokenize(title + " " + tags).toSet()
                val score = c.getInt(3) * 2 + terms.count { it in titleTerms } * 4
                matches.add(Match(title, body, score))
            }
        }
        val ranked = matches.sortedByDescending { it.score }.take(limit)
        if (ranked.isEmpty()) return ""
        return buildString {
            append("PERSONAL KNOWLEDGE CONTEXT (retrieved from the user's on-device notes). Use it as the primary source when relevant. If the notes do not contain the answer, say so rather than inventing details. Cite source titles in the answer.\n")
            ranked.forEachIndexed { index, match ->
                append("\n[Source ${index + 1}: ").append(match.title).append("]\n")
                append(match.text).append('\n')
            }
        }
    }

    private fun split(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n").replace(Regex("[\\t ]+"), " ").trim()
        val out = ArrayList<String>()
        var start = 0
        val size = 1000
        val overlap = 140
        while (start < normalized.length) {
            var end = (start + size).coerceAtMost(normalized.length)
            if (end < normalized.length) {
                val boundary = normalized.lastIndexOfAny(charArrayOf('\n', '.', '!', '?'), end)
                if (boundary > start + size / 2) end = boundary + 1
            }
            val part = normalized.substring(start, end).trim()
            if (part.isNotEmpty()) out.add(part)
            if (end >= normalized.length) break
            start = (end - overlap).coerceAtLeast(start + 1)
        }
        return out
    }

    private fun tokenize(value: String): List<String> = Regex("[\\p{L}\\p{N}_]{2,}")
        .findAll(value.lowercase(Locale.ROOT)).map { it.value }.toList()
}
