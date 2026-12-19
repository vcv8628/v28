package com.screenai.assistant.docs

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Private on-device history of answers (a JSON file in app storage; never uploaded). */
object Library {
    class Entry(val id: Long, val kind: String, val title: String, val text: String, val time: Long, val favorite: Boolean = false)

    private const val FILE = "library.json"
    private const val MAX = 60

    private fun file(context: Context) = File(context.filesDir, FILE)

    @Synchronized
    fun load(context: Context): List<Entry> = try {
        val f = file(context)
        if (!f.exists()) emptyList() else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(o.getLong("id"), o.optString("kind"), o.optString("title"), o.optString("text"), o.optLong("time"), o.optBoolean("favorite", false))
            }
        }
    } catch (t: Throwable) {
        emptyList()
    }

    @Synchronized
    fun add(context: Context, kind: String, text: String) {
        if (text.isBlank()) return
        val now = System.currentTimeMillis()
        val list = ArrayList<Entry>()
        list.add(Entry(now, kind, DocExporter.title(text), text, now, false))
        list.addAll(load(context))
        write(context, list.take(MAX))
    }

    @Synchronized
    fun delete(context: Context, id: Long) = write(context, load(context).filter { it.id != id })

    @Synchronized
    fun toggleFavorite(context: Context, id: Long) {
        write(context, load(context).map { if (it.id == id) Entry(it.id, it.kind, it.title, it.text, it.time, !it.favorite) else it })
    }

    @Synchronized
    fun clear(context: Context) = write(context, emptyList())

    private fun write(context: Context, list: List<Entry>) {
        try {
            val arr = JSONArray()
            for (e in list) {
                arr.put(JSONObject().put("id", e.id).put("kind", e.kind).put("title", e.title).put("text", e.text).put("time", e.time).put("favorite", e.favorite))
            }
            file(context).writeText(arr.toString())
        } catch (t: Throwable) {
            // history is a convenience; never crash because of it
        }
    }
}
