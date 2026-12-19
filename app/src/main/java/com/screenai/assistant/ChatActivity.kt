package com.screenai.assistant

import com.screenai.assistant.ai.AiRouter

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.docs.Attachments
import com.screenai.assistant.docs.Library
import com.screenai.assistant.knowledge.KnowledgeBase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Continuous multi-turn chat with voice input and file attachments. Also receives "Share to ProtoAI". */
class ChatActivity : ComponentActivity() {
    private var sharedUris: List<Uri> = emptyList()
    private var sharedText: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ChatStore.main.busy = false
        readShare(intent)
        setContent {
            ScreenAITheme {
                ChatScreen(ChatStore.main, onBack = { finish() }, sharedUris = sharedUris, sharedText = sharedText)
            }
        }
    }

    private fun readShare(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<Uri>()
        try {
            when (i.action) {
                Intent.ACTION_SEND -> @Suppress("DEPRECATION") (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
                Intent.ACTION_SEND_MULTIPLE -> @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
            }
        } catch (_: Throwable) {
        }
        sharedUris = uris
        sharedText = i.getStringExtra(Intent.EXTRA_TEXT)
    }
}

@Composable
private fun ChatScreen(session: ChatSession, onBack: () -> Unit, sharedUris: List<Uri>, sharedText: String?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf(sharedText ?: "") }
    var createText by remember { mutableStateOf<String?>(null) }
    var useKnowledge by remember { mutableStateOf(Prefs.useMyKnowledge(ctx)) }
    val listState = rememberLazyListState()

    fun attach(uri: Uri) {
        scope.launch {
            try {
                val a = withContext(Dispatchers.IO) { Attachments.read(ctx, uri) }
                if (!session.addAttachment(a)) Toast.makeText(ctx, "You can attach up to 6 files.", Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Toast.makeText(ctx, t.message ?: "Couldn't read that file.", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(Unit) { sharedUris.forEach { attach(it) } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) attach(uri) }
    val speak = rememberVoiceInput { spoken -> input = if (input.isBlank()) spoken else input.trimEnd() + " " + spoken }

    fun send() {
        if (session.busy) return
        if (AiRouter.intercept(ctx, input)) {
            input = ""
            return
        }
        val key = AiRouter.keyOrLocal(ctx)
        if (key.isBlank()) {
            Toast.makeText(ctx, "Add your Gemini key in Settings first.", Toast.LENGTH_LONG).show()
            return
        }
        if (!session.beginUser(input)) return
        input = ""
        session.busy = true
        scope.launch {
            val r = try {
                val retrieved = if (useKnowledge) withContext(Dispatchers.IO) {
                    KnowledgeBase.retrieve(ctx, session.lastUserText().orEmpty())
                } else ""
                val system = Prompts.withPersonalKnowledge(Prompts.CHAT_SYSTEM, Prefs.personalProfile(ctx), retrieved) + com.screenai.assistant.evolve.Evolution.chatSuffix()
                session.reply(AiRouter.client(ctx, AiRouter.Origin.GENERAL), system)
            } catch (t: Throwable) {
                Result.failure(t)
            }
            r.onSuccess {
                val t = Prompts.tidy(it)
                session.addModel(t)
                if (Prefs.history(ctx)) Library.add(ctx, "Chat", t)
            }.onFailure { session.addError(it.message ?: "Something went wrong. Try again.") }
            session.busy = false
        }
    }

    val count = session.messages.size + (if (session.busy) 1 else 0)
    LaunchedEffect(count) {
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
        ScreenHeader("Chat", onBack) {
            TextButton(onClick = { ctx.startActivity(Intent(ctx, KnowledgeActivity::class.java)) }) { Text("🧠", fontSize = 19.sp) }
            TextButton(onClick = { session.lastModelText()?.let { createText = it } }) { Text("📦", fontSize = 20.sp) }
            TextButton(onClick = { session.clear(); input = "" }) { Text("New", color = Cyber.Cyan) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (session.messages.isEmpty() && !session.busy) {
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("💬", fontSize = 40.sp)
                    Spacer(Modifier.padding(4.dp))
                    Text("Ask anything", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Type, tap 🎤 to speak, or 📎 to attach a photo, PDF, Word, PowerPoint or code file. Follow-ups keep the context.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            LazyColumn(
                state = listState, modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(session.messages.toList()) { m -> Bubble(m) }
                if (session.busy) item { Bubble(ChatMsg("model", "Thinking…")) }
            }
        }

        val lastMsg = session.messages.lastOrNull()
        if (lastMsg != null && lastMsg.role != "user" && !lastMsg.isError && !session.busy) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for ((label, prompt) in listOf(
                    "Simpler" to "Explain that more simply, like I'm new to it.",
                    "More detail" to "Go deeper with more detail.",
                    "Example" to "Give a concrete example.",
                    "Shorter" to "Make that much shorter: 2 sentences.",
                    "Quiz me" to "Quiz me on that with 3 questions, one at a time."
                )) OptionChip(label, false) { input = prompt; send() }
                OptionChip("🔊 Listen", false) { Speaker.speak(ctx, lastMsg.text) }
                OptionChip("⏹ Stop voice", false) { Speaker.stop() }
                OptionChip("Save to Brain", false) {
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { KnowledgeBase.add(ctx, "Chat answer", lastMsg.text, "#Chat") }
                            Toast.makeText(ctx, "Saved to Personal Brain", Toast.LENGTH_SHORT).show()
                        } catch (t: Throwable) { Toast.makeText(ctx, t.message ?: "Couldn't save", Toast.LENGTH_LONG).show() }
                    }
                }
            }
        }

        if (session.pending.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                session.pending.forEachIndexed { i, a ->
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primaryContainer)
                            .clickableNoRipple { session.removeAttachment(i) }.padding(horizontal = 10.dp, vertical = 5.dp)
                    ) { Text("📎 ${a.name.take(18)}  ✕", fontSize = 12.sp) }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val templates = listOf(
                "Explain concept" to "Explain this concept step by step for a beginner, with an example.",
                "Summarize" to "Summarize the provided material into key points and important details.",
                "Translate" to "Translate the provided text into clear English, preserving its meaning.",
                "Explain code" to "Explain this code line by line, including what each important function does.",
                "Extract data" to "Extract all important names, dates, numbers and facts into a structured list."
            ) + Prefs.customPromptTemplates(ctx)
            for ((label, prompt) in templates) OptionChip(label.take(22), false) { input = prompt }
        }
        
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Use My Knowledge", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Switch(checked = useKnowledge, onCheckedChange = { useKnowledge = it; Prefs.setUseMyKnowledge(ctx, it) })
        }
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp),
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("📎", fontSize = 20.sp) }
            OutlinedTextField(
                value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
                placeholder = { Text("Message") }, maxLines = 5, shape = RoundedCornerShape(20.dp)
            )
            TextButton(onClick = speak) { Text("🎤", fontSize = 20.sp) }
            Button(onClick = { send() }, enabled = !session.busy, shape = RoundedCornerShape(16.dp)) { Text("Send") }
        }
    }

    createText?.let { t ->
        // Lets the person pick: last reply, or the whole chat.
        CreateDialog(t) { createText = null }
    }
}

@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(onClick = onClick))

@Composable
private fun Bubble(m: ChatMsg) {
    val mine = m.role == "user"
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        if (mine) Spacer(Modifier.width(40.dp))
        Column(
            Modifier.clip(RoundedCornerShape(18.dp))
                .background(
                    when {
                        m.isError -> Cyber.ErrorSurface
                        mine -> MaterialTheme.colorScheme.primary
                        else -> Cyber.SlateHigh
                    }
                ).padding(12.dp)
        ) {
            if (!mine && !m.isError) {
                // model badge: which brain is active (the bubble doesn't record it per message)
                StatusChip(brainLabel(ctx), if (brainLabel(ctx).startsWith("Cloud")) Cyber.Cyan else Cyber.Emerald)
                Spacer(Modifier.height(6.dp))
            }
            for (f in m.files) Text("📎 $f", fontSize = 11.sp, color = if (mine) Cyber.Obsidian else Cyber.TextLo)
            val bodyColor = when {
                m.isError -> Cyber.Crimson
                mine -> Cyber.Obsidian
                else -> Cyber.TextHi
            }
            // text and fenced code blocks (``` ... ```) are split so each code block gets its own Copy button
            val fence = "`" + "`" + "`"
            val parts = m.text.split(fence)
            parts.forEachIndexed { i, part ->
                if (i % 2 == 0) {
                    if (part.isNotBlank()) SelectionContainer { Text(part.trim('\n'), fontSize = 15.sp, lineHeight = 22.sp, color = bodyColor) }
                } else {
                    val code = part.substringAfter('\n', part).trimEnd()
                    Column(Modifier.padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Cyber.Obsidian).padding(10.dp)) {
                        SelectionContainer {
                            Text(code, fontSize = 12.5.sp, lineHeight = 18.sp, color = Cyber.Cyan, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        }
                        TextButton(onClick = { copyText(ctx, "code", code) }) { Text("Copy code", color = Cyber.Cyan, fontSize = 12.sp) }
                    }
                }
            }
        }
        if (!mine) Spacer(Modifier.width(40.dp))
    }
}
