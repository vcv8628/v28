package com.screenai.assistant.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/**
 * Minimal Gemini REST client (generateContent) for Gemini 3.x models.
 *  - sends NO temperature / top_p / top_k (rejected by Gemini 3.5 models)
 *  - optional thinkingLevel, silently dropped if the API rejects it
 *  - if the chosen model returns 404 it falls back to the next known model
 */
class GeminiClient(private val apiKey: String, private val preferredModel: String) {

    class GeminiException(message: String, val code: Int = -1, val retryable: Boolean = false) : IOException(message)

    /** A file or image sent inline (JPEG, PNG, PDF ...). */
    class Media(val mime: String, val bytes: ByteArray)

    /** One message of a conversation. [role] is "user" or "model". */
    class Turn(val role: String, val text: String, val media: List<Media> = emptyList())

    suspend fun generate(
        prompt: String,
        system: String? = null,
        image: ByteArray? = null,
        mimeType: String? = null,
        thinkingLevel: String? = null,
        maxOutputTokens: Int = 4096,
        readTimeoutMs: Int = 60_000,
        extraImages: List<ByteArray> = emptyList()
    ): Result<String> {
        val media = ArrayList<Media>()
        if (image != null && mimeType != null) media.add(Media(mimeType, image))
        for (e in extraImages) media.add(Media(mimeType ?: "image/jpeg", e))
        return chat(listOf(Turn("user", prompt, media)), system, thinkingLevel, maxOutputTokens, readTimeoutMs)
    }

    /** Multi-turn conversation: pass the whole history, the last turn must be from the user. */
    suspend fun chat(
        turns: List<Turn>,
        system: String? = null,
        thinkingLevel: String? = null,
        maxOutputTokens: Int = 4096,
        readTimeoutMs: Int = 90_000
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GeminiException("No Gemini API key set."))
        }
        val trimmed = limitMedia(turns, 14_000_000)
        val models = listOf(preferredModel.trim().ifBlank { DEFAULT_MODEL }, DEFAULT_MODEL, "gemini-3.5-flash", "gemini-flash-lite-latest")
            .distinct()
        var lastError: Throwable? = null
        var handshakeRetries = 0 // right after mobile data comes on the radio is often not ready: up to 2 extra tries (1 s, 2 s)
        for (model in models) {
            var useThinking = thinkingLevel != null
            var attempt = 0
            while (attempt < MAX_ATTEMPTS) {
                try {
                    val body = buildBody(system, trimmed, if (useThinking) thinkingLevel else null, maxOutputTokens)
                    return@withContext Result.success(post(model, body, readTimeoutMs))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GeminiException) {
                    lastError = e
                    if (e.code == 404) break // model not available: try the next one
                    if (e.code == 400 && useThinking) {
                        useThinking = false // thinking option not accepted: retry without it
                        continue
                    }
                    if (!e.retryable) return@withContext Result.failure(e)
                } catch (e: IOException) {
                    lastError = e
                    if (isHandshakeError(e) && handshakeRetries < 2) {
                        handshakeRetries++
                        delay(1000L * handshakeRetries)
                        continue
                    }
                }
                attempt++
                if (attempt < MAX_ATTEMPTS) delay((1000L shl (attempt - 1)) + Random.nextLong(0, 250))
            }
        }
        Result.failure(lastError ?: GeminiException("Unknown error"))
    }

    private fun isHandshakeError(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 4) {
            if (t is UnknownHostException || t is ConnectException || t is SocketTimeoutException) return true
            t = t.cause
            depth++
        }
        return false
    }

    /** Keeps the request small: when attachments get too big the oldest ones are dropped. */
    private fun limitMedia(turns: List<Turn>, budget: Int): List<Turn> {
        var used = 0
        val out = ArrayList<Turn>()
        for (turn in turns.asReversed()) {
            val size = turn.media.sumOf { it.bytes.size }
            if (turn.media.isEmpty() || used + size <= budget) {
                used += size
                out.add(turn)
            } else {
                out.add(Turn(turn.role, turn.text + "\n[an earlier attachment was left out to keep the request small]"))
            }
        }
        out.reverse()
        return out
    }

    private fun buildBody(system: String?, turns: List<Turn>, thinkingLevel: String?, maxOutputTokens: Int): String {
        val contents = JSONArray()
        for (turn in turns) {
            val parts = JSONArray()
            for (m in turn.media) {
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().put("mimeType", m.mime).put("data", Base64.encodeToString(m.bytes, Base64.NO_WRAP))
                    )
                )
            }
            parts.put(JSONObject().put("text", turn.text.ifBlank { "(empty)" }))
            contents.put(JSONObject().put("role", turn.role).put("parts", parts))
        }
        val gen = JSONObject().put("maxOutputTokens", maxOutputTokens)
        if (thinkingLevel != null) {
            gen.put("thinkingConfig", JSONObject().put("thinkingLevel", thinkingLevel))
        }
        val root = JSONObject().put("contents", contents).put("generationConfig", gen)
        if (!system.isNullOrBlank()) {
            root.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        }
        return root.toString()
    }

    private fun post(model: String, body: String, readTimeoutMs: Int): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw GeminiException("Gemini error $code: ${errorMessage(text)}", code, retryable = code == 429 || code >= 500)
            }
            return parse(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(raw: String): String = try {
        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty().ifBlank { raw.take(200) }
    } catch (e: JSONException) {
        raw.take(200)
    }

    private fun parse(raw: String): String {
        val json = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw GeminiException("Unreadable response from Gemini")
        }
        val block = json.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
        if (block.isNotBlank()) throw GeminiException("Blocked by Gemini safety filters ($block)")
        val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw GeminiException("Gemini returned no answer")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                if (!p.optBoolean("thought", false)) sb.append(p.optString("text", ""))
            }
        }
        val text = sb.toString().trim()
        if (text.isEmpty()) throw GeminiException("Gemini returned an empty answer (${candidate.optString("finishReason", "unknown")})")
        return text
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        private const val MAX_ATTEMPTS = 3
    }
}

fun Throwable.friendly(): String = when {
    this is GeminiClient.GeminiException && code == 429 -> "Gemini is busy or your free quota is used up. Try again in a minute."
    this is GeminiClient.GeminiException && (code == 400 || code == 401 || code == 403) ->
        "Gemini rejected the request. Check that your API key is valid.\n\n$message"
    this is GeminiClient.GeminiException && code == 404 -> "That Gemini model isn't available. Change the model name in the app.\n\n$message"
    this is SocketTimeoutException -> "Gemini took too long to answer. Try again."
    this is UnknownHostException -> "No internet connection."
    else -> message ?: "Something went wrong."
}
