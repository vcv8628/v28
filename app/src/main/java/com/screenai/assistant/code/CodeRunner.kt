package com.screenai.assistant.code

import android.content.Context
import android.util.Base64
import com.screenai.assistant.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException

/** Runs C, C++, Java, Python, JavaScript, Go, Rust, Kotlin, C#, PHP, Ruby and Bash on a free online compiler (Judge0 CE, with a Piston fallback). HTML is previewed locally. */
object CodeRunner {

    class RunOutput(
        val ok: Boolean,
        val status: String,
        val stdout: String,
        val stderr: String,
        val compile: String,
        val time: String?,
        val backend: String
    )

    private val languageCache = HashMap<String, Int>()

    suspend fun run(context: Context, lang: Lang, code: String, stdin: String): Result<RunOutput> =
        withContext(Dispatchers.IO) {
            val base = Prefs.compilerUrl(context).trim().trimEnd('/')
            val token = Prefs.compilerToken(context).trim()
            try {
                Result.success(judge0(base, token, lang, code, stdin))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                try {
                    Result.success(piston(lang, code, stdin))
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) {
                    Result.failure(IOException("The online compiler isn't reachable right now (${e.message}). Check your internet and try again."))
                }
            }
        }

    // --------------------------------------------------------------- mini-apps (Feature #7)
    /**
     * Makes generated HTML safe to run as a floating mini-app: forces a viewport and a Content-Security-Policy that blocks every
     * network request, so a mini-app can never send data anywhere.
     */
    fun prepareMiniApp(html: String): String {
        val csp = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; connect-src 'none'; form-action 'none'\">"
        val meta = "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" + csp
        val headAt = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        if (headAt != null) {
            return html.substring(0, headAt.range.last + 1) + meta + html.substring(headAt.range.last + 1)
        }
        val htmlAt = Regex("<html[^>]*>", RegexOption.IGNORE_CASE).find(html)
        if (htmlAt != null) {
            return html.substring(0, htmlAt.range.last + 1) + "<head>" + meta + "</head>" + html.substring(htmlAt.range.last + 1)
        }
        return "<!doctype html><html><head>" + meta + "</head><body>" + html + "</body></html>"
    }

    // ------------------------------------------------------------------- Judge0
    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun field(o: JSONObject, key: String): String {
        if (o.isNull(key)) return ""
        return try {
            String(Base64.decode(o.getString(key), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            o.getString(key)
        }
    }

    private fun versionOf(name: String): List<Int> {
        val m = Regex("(\\d+(?:\\.\\d+)*)").find(name.substringAfter('(', name)) ?: return emptyList()
        return m.value.split('.').mapNotNull { it.toIntOrNull() }
    }

    private fun newer(a: List<Int>, b: List<Int>): Boolean {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun languageId(base: String, token: String, lang: Lang): Int {
        val key = base + "|" + lang.name
        languageCache[key]?.let { return it }
        val arr = JSONArray(http("GET", "$base/languages", null, token))
        var bestId = -1
        var bestVer: List<Int> = emptyList()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.getString("name")
            val match = lang.judge.isNotEmpty() && name.startsWith(lang.judge)
            if (!match) continue
            val ver = versionOf(name)
            if (bestId < 0 || newer(ver, bestVer)) {
                bestId = o.getInt("id")
                bestVer = ver
            }
        }
        if (bestId < 0) throw IOException("${lang.label} is not offered by this compiler server")
        languageCache[key] = bestId
        return bestId
    }

    private suspend fun judge0(base: String, token: String, lang: Lang, code: String, stdin: String): RunOutput {
        val id = languageId(base, token, lang)
        val payload = JSONObject()
            .put("source_code", b64(code))
            .put("language_id", id)
            .put("stdin", b64(stdin))
        val created = JSONObject(http("POST", "$base/submissions?base64_encoded=true&wait=false", payload.toString(), token))
        val sub = created.getString("token")
        repeat(30) {
            delay(900)
            val r = JSONObject(
                http(
                    "GET",
                    "$base/submissions/$sub?base64_encoded=true&fields=stdout,stderr,compile_output,message,status,time",
                    null, token
                )
            )
            val status = r.optJSONObject("status")
            val sid = status?.optInt("id") ?: 0
            if (sid > 2) {
                val extra = field(r, "message")
                return RunOutput(
                    ok = sid == 3,
                    status = status?.optString("description").orEmpty().ifBlank { "Finished" },
                    stdout = field(r, "stdout"),
                    stderr = field(r, "stderr") + (if (extra.isNotBlank()) "\n$extra" else ""),
                    compile = field(r, "compile_output"),
                    time = if (r.isNull("time")) null else r.optString("time"),
                    backend = "Judge0"
                )
            }
        }
        throw IOException("Timed out waiting for the compiler")
    }

    // ------------------------------------------------------------------- Piston
    private fun piston(lang: Lang, code: String, stdin: String): RunOutput {
        if (lang.piston.isEmpty()) throw IOException("${lang.label} runs on your phone")
        val language = lang.piston
        val body = JSONObject()
            .put("language", language)
            .put("version", "*")
            .put("files", JSONArray().put(JSONObject().put("content", code)))
            .put("stdin", stdin)
        val r = JSONObject(http("POST", "https://emkc.org/api/v2/piston/execute", body.toString(), ""))
        val run = r.optJSONObject("run")
        val comp = r.optJSONObject("compile")
        val compileOut = comp?.optString("output").orEmpty().takeIf { (comp?.optInt("code", 0) ?: 0) != 0 }.orEmpty()
        val exit = run?.optInt("code", 0) ?: 0
        return RunOutput(
            ok = compileOut.isBlank() && exit == 0,
            status = if (compileOut.isNotBlank()) "Compilation error" else if (exit == 0) "Finished" else "Exited with code $exit",
            stdout = run?.optString("stdout").orEmpty(),
            stderr = run?.optString("stderr").orEmpty(),
            compile = compileOut,
            time = null,
            backend = "Piston"
        )
    }

    // --------------------------------------------------------------------- http
    private fun http(method: String, url: String, body: String?, token: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) conn.setRequestProperty("X-Auth-Token", token)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("HTTP $code ${text.take(120)}")
            return text
        } finally {
            conn.disconnect()
        }
    }
}
