package com.screenai.assistant.ai

import android.content.Context
import com.screenai.assistant.Prefs
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.local.LocalEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Drop-in replacement for GeminiClient. Same generate / chat signatures, plus optional compact prompts that are used
 * only when the request ends up on a local model (see [AiRouter]).
 */
class AiClient(private val ctx: Context, private val origin: AiRouter.Origin) {
    private fun cloud() = GeminiClient(Prefs.apiKey(ctx), Prefs.model(ctx))

    suspend fun generate(
        prompt: String,
        system: String? = null,
        image: ByteArray? = null,
        mimeType: String? = null,
        thinkingLevel: String? = null,
        maxOutputTokens: Int = 4096,
        readTimeoutMs: Int = 60_000,
        extraImages: List<ByteArray> = emptyList(),
        localPrompt: String? = null,
        localSystem: String? = null,
        needsScreen: Boolean = false,
        jsonReply: Boolean = false,
        localMaxTokens: Int = 0,
        localTemp: Float = -1f,
        localTimeoutMs: Long = 0L
    ): Result<String> {
        val route = AiRouter.route(ctx, origin)
        if (route is AiRouter.Route.Cloud) {
            val r = cloud().generate(prompt, system, image, mimeType, thinkingLevel, maxOutputTokens, readTimeoutMs, extraImages)
            if (r.isSuccess) {
                AiRouter.lastWasLocal = false
                return r
            }
            if (!(AiRouter.canFallback(ctx) && AiRouter.isNetworkError(r.exceptionOrNull()))) return r
            AiRouter.markShifted(true)
        }
        val slot = (route as? AiRouter.Route.Local)?.slot ?: AiRouter.localSlotFor(ctx, AiRouter.mode(ctx), origin)
        val hasPicture = image != null || extraImages.isNotEmpty()
        return runLocal(
            slot = slot,
            system = localSystem ?: system,
            turns = listOf("user" to (localPrompt ?: prompt)),
            hasPicture = hasPicture || needsScreen,
            keepPromptAsIs = localPrompt != null,
            maxOutputTokens = if (localMaxTokens > 0) localMaxTokens else maxOutputTokens,
            jsonReply = jsonReply, temp = localTemp, timeoutMs = localTimeoutMs
        )
    }

    suspend fun chat(
        turns: List<GeminiClient.Turn>,
        system: String? = null,
        thinkingLevel: String? = null,
        maxOutputTokens: Int = 4096,
        readTimeoutMs: Int = 90_000
    ): Result<String> {
        val route = AiRouter.route(ctx, origin)
        if (route is AiRouter.Route.Cloud) {
            val r = cloud().chat(turns, system, thinkingLevel, maxOutputTokens, readTimeoutMs)
            if (r.isSuccess) {
                AiRouter.lastWasLocal = false
                return r
            }
            if (!(AiRouter.canFallback(ctx) && AiRouter.isNetworkError(r.exceptionOrNull()))) return r
            AiRouter.markShifted(true)
        }
        val slot = (route as? AiRouter.Route.Local)?.slot ?: AiRouter.localSlotFor(ctx, AiRouter.mode(ctx), origin)
        val hasPicture = turns.any { it.media.isNotEmpty() }
        return runLocal(
            slot = slot,
            system = system,
            turns = turns.map { (if (it.role == "model") "assistant" else "user") to it.text },
            hasPicture = hasPicture,
            keepPromptAsIs = false,
            maxOutputTokens = maxOutputTokens
        )
    }

    // ------------------------------------------------------------------ local path
    private suspend fun runLocal(
        slot: com.screenai.assistant.local.Slot,
        system: String?,
        turns: List<Pair<String, String>>,
        hasPicture: Boolean,
        keepPromptAsIs: Boolean,
        maxOutputTokens: Int,
        jsonReply: Boolean = false,
        temp: Float = -1f,
        timeoutMs: Long = 0L
    ): Result<String> {
        val loaded = LocalEngine.ensureLoaded(ctx, slot).getOrElse {
            AiRouter.say(it.message ?: "Couldn't load the local model.")
            return Result.failure(it)
        }
        if (loaded.note.isNotBlank()) AiRouter.say(loaded.note)

        // Local models are text-only: never a bitmap. Use the compact accessibility text of the screen instead.
        val msgs = ArrayList<Pair<String, String>>()
        msgs.add("system" to compactSystem(system))
        val list = turns.toMutableList()
        if (hasPicture && !keepPromptAsIs) {
            val screen = ControlService.instance?.readScreen(160)?.compact().orEmpty()
            if (screen.isBlank()) {
                return Result.failure(
                    IllegalStateException(
                        "The local models can't look at pictures. Switch on ProtoAI control (Agent screen) so I can read the screen as text, or say \"go global\" to use Gemini."
                    )
                )
            }
            val last = list.lastIndex
            list[last] = list[last].first to (list[last].second + "\n\nScreen text (you cannot see the image):\n" + screen)
        }
        msgs.addAll(fit(list))

        val t = if (temp >= 0f) temp else if (origin == AiRouter.Origin.GENERAL) 0.6f else 0.2f
        val maxNew = maxOutputTokens.coerceIn(16, AiRouter.localTokenCap(origin))
        val r = if (timeoutMs > 0L) timed(msgs, maxNew, t, jsonReply, timeoutMs) else LocalEngine.generate(msgs, maxNew, t, jsonReply)
        AiRouter.lastWasLocal = r.isSuccess
        return r
    }

    /** Hard per-request limit: when it expires the native loop is told to stop, so a step never hangs. */
    private suspend fun timed(msgs: List<Pair<String, String>>, maxNew: Int, t: Float, json: Boolean, timeoutMs: Long): Result<String> =
        coroutineScope {
            val job = async { LocalEngine.generate(msgs, maxNew, t, json) }
            val first = withTimeoutOrNull(timeoutMs) { job.await() }
            if (first != null) {
                first
            } else {
                LocalEngine.cancelGeneration()
                val late = job.await()
                val text = late.getOrNull()
                if (text != null && text.contains('}')) Result.success(text)
                else Result.failure(IllegalStateException("The local AI timed out after ${timeoutMs / 1000} s."))
            }
        }

    private fun compactSystem(system: String?): String {
        return com.screenai.assistant.ai.Prompts.forLocal(system, MAX_SYSTEM)
    }

    /** Keeps the conversation inside the ~2k-token window: drops the oldest turns first, always starts with a user turn. */
    private fun fit(turns: List<Pair<String, String>>): List<Pair<String, String>> {
        val out = turns.map { it.first to it.second }.toMutableList()
        fun size() = out.sumOf { it.second.length }
        while (out.size > 1 && size() > MAX_BODY) out.removeAt(0)
        while (out.isNotEmpty() && out.first().first != "user") out.removeAt(0)
        if (out.isEmpty()) return listOf("user" to "Hello")
        if (size() > MAX_BODY) {
            val last = out.last()
            val t = last.second
            val keep = MAX_BODY
            out[out.lastIndex] = last.first to (t.take(keep / 6) + "\n...\n" + t.takeLast(keep - keep / 6))
        }
        return out
    }

    private companion object {
        const val MAX_SYSTEM = 600
        const val MAX_BODY = 4000
    }
}
