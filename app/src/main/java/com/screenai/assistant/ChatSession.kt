package com.screenai.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.docs.Attachment

class ChatMsg(val role: String, val text: String, val files: List<String> = emptyList(), val isError: Boolean = false)

/** A running conversation (history + files waiting to be sent). Used by the app chat and the floating chat. */
class ChatSession {
    val messages = mutableStateListOf<ChatMsg>()
    val pending = mutableStateListOf<Attachment>()
    var busy by mutableStateOf(false)
    private val turns = ArrayList<GeminiClient.Turn>()

    fun addAttachment(a: Attachment): Boolean {
        if (pending.size >= 6) return false
        pending.add(a)
        return true
    }

    fun removeAttachment(index: Int) {
        if (index in pending.indices) pending.removeAt(index)
    }

    /** Adds the user's message (plus pending files) to the conversation. Returns false if there was nothing to send. */
    fun beginUser(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() && pending.isEmpty()) return false
        val media = pending.mapNotNull { a -> a.bytes?.let { GeminiClient.Media(a.mime, it) } }
        val sb = StringBuilder()
        for (a in pending) if (a.text != null) sb.append("[Attached file: ").append(a.name).append("]\n").append(a.text).append("\n\n")
        sb.append(if (t.isEmpty()) "Please look at the attached file(s) and tell me what they contain." else t)
        turns.add(GeminiClient.Turn("user", sb.toString(), media))
        messages.add(ChatMsg("user", t, pending.map { it.name }))
        pending.clear()
        return true
    }

    fun addModel(text: String) {
        turns.add(GeminiClient.Turn("model", text))
        messages.add(ChatMsg("model", text))
    }

    fun addError(text: String) {
        messages.add(ChatMsg("model", text, isError = true))
    }

    /** Puts an earlier exchange into the conversation, e.g. a screenshot answer that the user wants to continue. */
    fun seed(userText: String, media: List<GeminiClient.Media>, answer: String) {
        turns.add(GeminiClient.Turn("user", userText, media))
        turns.add(GeminiClient.Turn("model", answer))
        messages.add(ChatMsg("model", answer))
    }

    fun lastModelText(): String? = messages.lastOrNull { it.role == "model" && !it.isError }?.text

    fun clear() {
        messages.clear()
        pending.clear()
        turns.clear()
        busy = false
    }

    fun asMarkdown(): String {
        val sb = StringBuilder("# Chat with ProtoAI\n\n")
        for (m in messages) {
            if (m.isError) continue
            sb.append(if (m.role == "user") "## You\n" else "## AI\n").append(m.text).append("\n\n")
        }
        return sb.toString().trim()
    }

    fun lastUserText(): String? = messages.lastOrNull { it.role == "user" }?.text

    suspend fun reply(client: com.screenai.assistant.ai.AiClient, system: String = Prompts.CHAT_SYSTEM): Result<String> =
        client.chat(ArrayList(turns), system)
}

/** One shared conversation for the in-app Chat screen (survives rotation). */
internal object ChatStore {
    val main = ChatSession()
}
