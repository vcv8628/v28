package com.screenai.assistant.ai

import org.json.JSONArray
import org.json.JSONObject

/** Forgiving JSON extraction for model replies (strips ``` fences and any text around the JSON). */
object JsonUtil {
    private fun strip(raw: String): String {
        var t = raw.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```").substringAfter("\n", t).removeSuffix("```").trim()
        }
        return t
    }

    fun obj(raw: String): JSONObject? {
        val t = strip(raw)
        val a = t.indexOf('{')
        val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try {
            JSONObject(t.substring(a, b + 1))
        } catch (e: Exception) {
            null
        }
    }

    fun arr(raw: String): JSONArray? {
        val t = strip(raw)
        val a = t.indexOf('[')
        val b = t.lastIndexOf(']')
        if (a < 0 || b <= a) return null
        return try {
            JSONArray(t.substring(a, b + 1))
        } catch (e: Exception) {
            null
        }
    }
}
