package com.screenai.assistant.pin

import com.screenai.assistant.ai.AiRouter

import android.content.Context
import android.util.Base64
import com.screenai.assistant.Prefs
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.JsonUtil
import com.screenai.assistant.security.Vault
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Feature #9 "AR Spatial Pinboard".
 *  - Screen pins: a floating checklist that appears only while a chosen app (and optionally a keyword on screen) is active.
 *  - Object pins: a note anchored to a real object. The anchor is a small photo plus an AI description; when the camera sees the
 *    object again, Gemini finds it in the frame and the note is drawn at that spot. (This is visual matching, not ARCore tracking.)
 * Everything is stored encrypted (Android Keystore) because notes may hold things like Wi-Fi passwords.
 */
object Pinboard {
    class Item(val text: String, var done: Boolean)

    class Pin(
        val id: Long,
        val kind: String,
        val title: String,
        val pkg: String,
        val keyword: String,
        val items: MutableList<Item>,
        val note: String,
        val label: String,
        val thumb: ByteArray?
    )

    class Match(val pin: Pin, val x: Float, val y: Float, val confidence: Float)

    const val SCREEN = "screen"
    const val OBJECT = "object"
    private val lock = Any()
    @Volatile private var cache: MutableList<Pin>? = null

    private fun file(context: Context) = File(context.filesDir, "pinboard.enc")

    fun all(context: Context): List<Pin> = synchronized(lock) { load(context).toList() }

    private fun load(context: Context): MutableList<Pin> {
        cache?.let { return it }
        val out = ArrayList<Pin>()
        val f = file(context)
        if (f.exists()) {
            try {
                val arr = JSONArray(Vault.decryptString(f.readBytes()))
                for (i in 0 until arr.length()) out.add(fromJson(arr.getJSONObject(i)))
            } catch (e: Exception) {
                // unreadable store: start fresh rather than crash
            }
        }
        cache = out
        return out
    }

    private fun save(context: Context) {
        val list = cache ?: return
        val arr = JSONArray()
        for (p in list) arr.put(toJson(p))
        file(context).writeBytes(Vault.encryptString(arr.toString()))
    }

    fun add(context: Context, pin: Pin) = synchronized(lock) {
        load(context).add(0, pin)
        save(context)
    }

    fun delete(context: Context, id: Long) = synchronized(lock) {
        load(context).removeAll { it.id == id }
        save(context)
    }

    fun setDone(context: Context, id: Long, index: Int, done: Boolean) = synchronized(lock) {
        load(context).firstOrNull { it.id == id }?.items?.getOrNull(index)?.done = done
        save(context)
    }

    fun clearChecks(context: Context, id: Long) = synchronized(lock) {
        load(context).firstOrNull { it.id == id }?.items?.forEach { it.done = false }
        save(context)
    }

    /** Checklists that belong on this app. A keyword, if set, must be in [screenText]. */
    fun forScreen(context: Context, pkg: String, screenText: String): List<Pin> =
        all(context).filter {
            it.kind == SCREEN && it.pkg == pkg &&
                (it.keyword.isBlank() || screenText.contains(it.keyword, ignoreCase = true))
        }

    fun hasScreenPinsFor(context: Context, pkg: String): Boolean = all(context).any { it.kind == SCREEN && it.pkg == pkg }

    private fun toJson(p: Pin): JSONObject {
        val items = JSONArray()
        for (i in p.items) items.put(JSONObject().put("t", i.text).put("d", i.done))
        return JSONObject().put("id", p.id).put("kind", p.kind).put("title", p.title).put("pkg", p.pkg).put("kw", p.keyword)
            .put("items", items).put("note", p.note).put("label", p.label)
            .put("thumb", p.thumb?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")
    }

    private fun fromJson(o: JSONObject): Pin {
        val items = ArrayList<Item>()
        o.optJSONArray("items")?.let { for (i in 0 until it.length()) { val x = it.getJSONObject(i); items.add(Item(x.optString("t"), x.optBoolean("d"))) } }
        val t = o.optString("thumb", "")
        return Pin(
            o.optLong("id"), o.optString("kind", SCREEN), o.optString("title"), o.optString("pkg"), o.optString("kw"),
            items, o.optString("note"), o.optString("label"), if (t.isEmpty()) null else Base64.decode(t, Base64.NO_WRAP)
        )
    }

    // ------------------------------------------------------------------ camera anchors
    /** A short visual description used later to recognise the same object. */
    suspend fun describeObject(context: Context, jpeg: ByteArray): Result<String> {
        val key = AiRouter.keyOrLocal(context)
        if (key.isBlank()) return Result.failure(IllegalStateException("Add your Gemini key in Settings first."))
        return AiRouter.client(context, AiRouter.Origin.GENERAL).generate(
            prompt = "Describe the main object in this photo in under 25 words so it can be recognised again later: kind of object, colour, brand or label text, and any distinctive marks. Do not describe people.",
            system = "You write short visual signatures of objects.", image = jpeg, mimeType = "image/jpeg", maxOutputTokens = 120
        ).map { it.replace("\n", " ").trim().take(200) }
    }

    /** Finds saved object pins in a camera frame. Positions are fractions 0..1 of the frame. */
    suspend fun matchObjects(context: Context, frame: ByteArray, pins: List<Pin>): Result<List<Match>> {
        val key = AiRouter.keyOrLocal(context)
        if (key.isBlank()) return Result.failure(IllegalStateException("Add your Gemini key in Settings first."))
        val anchors = pins.filter { it.kind == OBJECT }.take(6)
        if (anchors.isEmpty()) return Result.success(emptyList())
        val prompt = "Image 1 is a live camera frame. The other images are saved anchors, in this order:\n" +
            anchors.mapIndexed { i, p -> "Image ${i + 2}: id ${p.id} - ${p.label}" }.joinToString("\n") +
            "\nFor every anchor object that is clearly visible in image 1, return its centre. Return ONLY JSON [{\"id\":number,\"x\":0-1000,\"y\":0-1000,\"confidence\":0.0-1.0}]. Return [] if none are visible. Do not guess."
        val thumbs = anchors.map { it.thumb ?: ByteArray(0) }.filter { it.isNotEmpty() }
        val raw = AiRouter.client(context, AiRouter.Origin.GENERAL)
            .generate(prompt = prompt, system = "You match objects between photos.", image = frame, mimeType = "image/jpeg", extraImages = thumbs, maxOutputTokens = 600)
            .getOrElse { return Result.failure(it) }
        val arr = JsonUtil.arr(raw) ?: return Result.success(emptyList())
        val out = ArrayList<Match>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pin = anchors.firstOrNull { it.id == o.optLong("id", -1) } ?: continue
            val c = o.optDouble("confidence", 0.5).toFloat()
            if (c < 0.4f) continue
            out.add(Match(pin, (o.optDouble("x", 500.0) / 1000.0).toFloat().coerceIn(0f, 1f), (o.optDouble("y", 500.0) / 1000.0).toFloat().coerceIn(0f, 1f), c))
        }
        return Result.success(out)
    }

    fun parseItems(text: String): MutableList<Item> =
        text.split('\n', ',', ';').map { it.trim().trimStart('-', '•', '*', ' ') }.filter { it.isNotEmpty() }.take(30).map { Item(it, false) }.toMutableList()
}
