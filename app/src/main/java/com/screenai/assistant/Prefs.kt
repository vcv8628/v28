package com.screenai.assistant

import android.content.Context

object Prefs {
    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

    private fun sp(context: Context) =
        context.applicationContext.getSharedPreferences("screenai", Context.MODE_PRIVATE)

    /** The key typed in the app, or the one baked in at build time (GEMINI_API_KEY secret). */
    fun apiKey(context: Context): String {
        val saved = sp(context).getString("api_key", "").orEmpty().trim()
        return saved.ifBlank { BuildConfig.DEFAULT_GEMINI_KEY }
    }

    fun setApiKey(context: Context, key: String) {
        sp(context).edit().putString("api_key", key.trim()).apply()
    }

    fun model(context: Context): String =
        sp(context).getString("model", DEFAULT_MODEL).orEmpty().trim().ifBlank { DEFAULT_MODEL }

    fun setModel(context: Context, model: String) {
        sp(context).edit().putString("model", model.trim()).apply()
    }

    // ---- hybrid AI: mode, local model files (Storage Access Framework URIs), auto fallback
    fun aiMode(context: Context): String = sp(context).getString("ai_mode", "CLOUD_GEMINI").orEmpty()
    fun hasAiMode(context: Context): Boolean = sp(context).contains("ai_mode")
    fun setAiMode(context: Context, mode: String) {
        sp(context).edit().putString("ai_mode", mode).apply()
    }

    fun localUri(context: Context, slot: String): String = sp(context).getString("local_uri_$slot", "").orEmpty()
    fun setLocalUri(context: Context, slot: String, uri: String) {
        sp(context).edit().putString("local_uri_$slot", uri).apply()
    }

    fun autoFallback(context: Context): Boolean = sp(context).getBoolean("ai_auto_fallback_v2", false)
    fun setAutoFallback(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("ai_auto_fallback_v2", on).apply()
    }

    fun wakeListening(context: Context): Boolean = sp(context).getBoolean("wake_listening_v2", false)
    fun setWakeListening(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("wake_listening_v2", on).apply()
    }

    /** "Show live agent steps popup": OFF = only a tiny pulsing "⚡ Step n" chip while an agent task runs. */
    /** Which SIM the "Mobile data" prompt should pick on dual-SIM phones (1 or 2). */
    fun simPref(context: Context): Int = getText(context, "sim_pref", "1").toIntOrNull()?.coerceIn(1, 2) ?: 1
    fun setSimPref(context: Context, sim: Int) = putText(context, "sim_pref", sim.coerceIn(1, 2).toString())

    // ---- Jarvis & Agent automation toggles (Settings). Defaults: chats ON, everything high-stakes OFF.
    private fun flag(context: Context, key: String, def: Boolean) = sp(context).getBoolean(key, def)
    private fun setFlag(context: Context, key: String, on: Boolean) { sp(context).edit().putBoolean(key, on).apply() }

    /** "Send message" in a chat app runs directly. */
    fun autoApproveMessages(context: Context) = flag(context, "auto_msgs", true)
    fun setAutoApproveMessages(context: Context, on: Boolean) = setFlag(context, "auto_msgs", on)
    /** Pay / Pay again / Send money / UPI / Buy now / Place order. */
    fun autoApprovePayments(context: Context) = flag(context, "auto_pay", false)
    fun setAutoApprovePayments(context: Context, on: Boolean) = setFlag(context, "auto_pay", on)
    /** Delete / Remove / Uninstall / Clear all. */
    fun autoApproveDeletions(context: Context) = flag(context, "auto_del", false)
    fun setAutoApproveDeletions(context: Context, on: Boolean) = setFlag(context, "auto_del", on)
    /** Reset / erase / disable / permission changes inside system Settings. */
    fun autoApproveSystem(context: Context) = flag(context, "auto_sys", false)
    fun setAutoApproveSystem(context: Context, on: Boolean) = setFlag(context, "auto_sys", on)
    /** Jarvis asks high-stakes questions aloud and listens for yes / no (the on-screen buttons always exist). */
    fun voicePermission(context: Context) = flag(context, "voice_perm", true)
    fun setVoicePermission(context: Context, on: Boolean) = setFlag(context, "voice_perm", on)
    /** Adaptive 150 ms UI polling instead of fixed 1.3 s sleeps in the agent loop. */
    fun turbo(context: Context) = flag(context, "turbo", true)
    fun setTurbo(context: Context, on: Boolean) = setFlag(context, "turbo", on)
    /** Step 5 of a scheduled run: swipe the app out of Recents. */
    fun autoCloseRecents(context: Context) = flag(context, "auto_close", true)
    fun setAutoCloseRecents(context: Context, on: Boolean) = setFlag(context, "auto_close", on)
    /** Steps 6-7 of a scheduled run: mobile data OFF and lock the phone. */
    fun autoCutDataLock(context: Context) = flag(context, "auto_cut", true)
    fun setAutoCutDataLock(context: Context, on: Boolean) = setFlag(context, "auto_cut", on)

    fun liveSteps(context: Context): Boolean = sp(context).getBoolean("agent_live_steps", false)
    fun setLiveSteps(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("agent_live_steps", on).apply()
    }

    fun speakLocal(context: Context): Boolean = sp(context).getBoolean("ai_speak_status_v2", false)
    fun setSpeakLocal(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("ai_speak_status_v2", on).apply()
    }

    fun autoSavePhotos(context: Context): Boolean = sp(context).getBoolean("auto_save_photos", false)
    fun setAutoSavePhotos(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("auto_save_photos", on).apply()
    }

    fun history(context: Context): Boolean = sp(context).getBoolean("history", true)

    fun setHistory(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("history", on).apply()
    }

    fun getText(context: Context, key: String, default: String): String =
        sp(context).getString(key, null) ?: default

    fun putText(context: Context, key: String, value: String) {
        sp(context).edit().putString(key, value).apply()
    }

    const val DEFAULT_COMPILER = "https://ce.judge0.com"

    fun compilerUrl(context: Context): String =
        sp(context).getString("compiler_url", "").orEmpty().trim().ifBlank { DEFAULT_COMPILER }

    fun setCompilerUrl(context: Context, url: String) = putText(context, "compiler_url", url.trim())

    fun compilerToken(context: Context): String = sp(context).getString("compiler_token", "").orEmpty()

    fun setCompilerToken(context: Context, token: String) = putText(context, "compiler_token", token.trim())

    fun themeId(context: Context): String = sp(context).getString("theme_id", "cyber").orEmpty()
    fun setThemeId(context: Context, id: String) = putText(context, "theme_id", id)

    /** "auto", "light" or "dark" */
    fun themeMode(context: Context): String = sp(context).getString("theme_mode", "auto").orEmpty()
    fun setThemeMode(context: Context, mode: String) = putText(context, "theme_mode", mode)

    fun overlayGlass(context: Context): Boolean = sp(context).getBoolean("overlay_glass", true)
    fun setOverlayGlass(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("overlay_glass", on).apply()
    }

    /** Opacity of floating panels in percent (glass style only). */
    fun overlayAlpha(context: Context): Int = sp(context).getInt("overlay_alpha", 82)
    fun setOverlayAlpha(context: Context, percent: Int) {
        sp(context).edit().putInt("overlay_alpha", percent.coerceIn(30, 100)).apply()
    }

    /** Seconds of inactivity before the floating button slides to the edge (0 = never). */
    fun idleSeconds(context: Context): Int = sp(context).getInt("idle_seconds", 5)
    fun setIdleSeconds(context: Context, seconds: Int) {
        sp(context).edit().putInt("idle_seconds", seconds).apply()
    }

    private const val ITEM_SEPARATOR = "\u001F"

    fun customPromptTemplates(context: Context): List<Pair<String, String>> =
        sp(context).getStringSet("custom_prompt_templates", emptySet()).orEmpty().mapNotNull { raw ->
            val parts = raw.split(ITEM_SEPARATOR, limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) parts[0] to parts[1] else null
        }.sortedBy { it.first.lowercase() }

    fun addCustomPromptTemplate(context: Context, title: String, prompt: String) {
        if (title.isBlank() || prompt.isBlank()) return
        val values = sp(context).getStringSet("custom_prompt_templates", emptySet()).orEmpty().toMutableSet()
        values.add(title.trim() + ITEM_SEPARATOR + prompt.trim())
        sp(context).edit().putStringSet("custom_prompt_templates", values.take(30).toSet()).apply()
    }

    fun removeCustomPromptTemplate(context: Context, title: String, prompt: String) {
        val values = sp(context).getStringSet("custom_prompt_templates", emptySet()).orEmpty().toMutableSet()
        values.remove(title + ITEM_SEPARATOR + prompt)
        sp(context).edit().putStringSet("custom_prompt_templates", values).apply()
    }

    fun agentMacros(context: Context): List<Pair<String, String>> =
        sp(context).getStringSet("agent_macros", emptySet()).orEmpty().mapNotNull { raw ->
            val parts = raw.split(ITEM_SEPARATOR, limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) parts[0] to parts[1] else null
        }.sortedBy { it.first.lowercase() }

    fun addAgentMacro(context: Context, name: String, goal: String) {
        if (name.isBlank() || goal.isBlank()) return
        val values = sp(context).getStringSet("agent_macros", emptySet()).orEmpty().toMutableSet()
        values.removeAll { it.substringBefore(ITEM_SEPARATOR).equals(name.trim(), true) }
        values.add(name.trim() + ITEM_SEPARATOR + goal.trim())
        sp(context).edit().putStringSet("agent_macros", values.take(30).toSet()).apply()
        setLastAgentMacro(context, goal)
    }

    fun removeAgentMacro(context: Context, name: String, goal: String) {
        val values = sp(context).getStringSet("agent_macros", emptySet()).orEmpty().toMutableSet()
        values.remove(name + ITEM_SEPARATOR + goal)
        sp(context).edit().putStringSet("agent_macros", values).apply()
        if (lastAgentMacro(context) == goal) {
            val fallback = values.firstOrNull()?.split(ITEM_SEPARATOR, limit = 2)?.getOrNull(1).orEmpty()
            setLastAgentMacro(context, fallback)
        }
    }

    fun googleWebClientId(context: Context): String = sp(context).getString("google_web_client_id", "").orEmpty().trim()
    fun setGoogleWebClientId(context: Context, id: String) = putText(context, "google_web_client_id", id.trim())

    fun agentVolumeStop(context: Context): Boolean = sp(context).getBoolean("agent_volume_stop", false)
    fun setAgentVolumeStop(context: Context, enabled: Boolean) {
        sp(context).edit().putBoolean("agent_volume_stop", enabled).apply()
    }

    fun lastAgentMacro(context: Context): String = sp(context).getString("agent_last_macro", "").orEmpty()
    fun setLastAgentMacro(context: Context, goal: String) = putText(context, "agent_last_macro", goal.trim())

    fun agentMaxSteps(context: Context): Int = sp(context).getInt("agent_max_steps", 35).coerceIn(10, 50)
    fun setAgentMaxSteps(context: Context, steps: Int) {
        sp(context).edit().putInt("agent_max_steps", steps.coerceIn(10, 50)).apply()
    }

    fun useMyKnowledge(context: Context): Boolean = sp(context).getBoolean("use_my_knowledge", false)
    fun setUseMyKnowledge(context: Context, enabled: Boolean) {
        sp(context).edit().putBoolean("use_my_knowledge", enabled).apply()
    }

    fun personalProfile(context: Context): String = sp(context).getString("personal_ai_profile", "").orEmpty()
    fun setPersonalProfile(context: Context, profile: String) {
        sp(context).edit().putString("personal_ai_profile", profile.trim()).apply()
    }

    fun voiceLang(context: Context): String = sp(context).getString("voice_lang", "").orEmpty().trim()
    fun setVoiceLang(context: Context, tag: String) = putText(context, "voice_lang", tag.trim())

    // ---- Batch 1: self-mutating UI (Feature #42) and Time-Travel memory (#1)
    fun evolveJson(context: Context): String = sp(context).getString("evolve_json", "[]").orEmpty()
    fun setEvolveJson(context: Context, json: String) {
        sp(context).edit().putString("evolve_json", json).apply()
    }

    fun evolveShake(context: Context): Boolean = sp(context).getBoolean("evolve_shake", true)
    fun setEvolveShake(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("evolve_shake", on).apply()
    }

    fun timelineOn(context: Context): Boolean = sp(context).getBoolean("timeline_on", false)
    fun setTimelineOn(context: Context, on: Boolean) {
        sp(context).edit().putBoolean("timeline_on", on).apply()
    }

    fun timelineSeconds(context: Context): Int = sp(context).getInt("timeline_seconds", 10).coerceIn(5, 120)
    fun setTimelineSeconds(context: Context, seconds: Int) {
        sp(context).edit().putInt("timeline_seconds", seconds.coerceIn(5, 120)).apply()
    }

    fun timelineKeepHours(context: Context): Int = sp(context).getInt("timeline_keep_hours", 48).coerceIn(1, 336)
    fun setTimelineKeepHours(context: Context, hours: Int) {
        sp(context).edit().putInt("timeline_keep_hours", hours.coerceIn(1, 336)).apply()
    }
}
