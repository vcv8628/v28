package com.screenai.assistant

import com.screenai.assistant.ai.AiRouter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.knowledge.KnowledgeBase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Live assist: a hands-free voice conversation. It listens, thinks, speaks the answer, then listens again. Say "stop" to end. */
class LiveActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { ScreenAITheme { LiveScreen(onBack = { finish() }) } }
    }
}

private enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

/** Feature #4: saying one of these in Live starts the on-screen Guide (circle and arrow) instead of a chat answer. */
private val GUIDE_PHRASES = listOf("guide me", "show me how", "walk me through", "help me find")

private class LiveEngine(private val ctx: Context, private val scope: CoroutineScope) {
    val session = ChatSession()
    var phase by mutableStateOf(Phase.IDLE)
    var partial by mutableStateOf("")
    var note by mutableStateOf("Tap the orb and talk.")
    var useKnowledge by mutableStateOf(Prefs.useMyKnowledge(ctx))
    var live = false
    private var recognizer: SpeechRecognizer? = null
    private var failures = 0
    private var job: Job? = null
    @Volatile private var lastCallback = 0L
    private var watchdog: Job? = null

    private fun killRecognizer() {
        watchdog?.cancel()
        BeepMuter.restoreNow()
        try { recognizer?.cancel(); recognizer?.destroy() } catch (t: Throwable) { }
        recognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { lastCallback = System.currentTimeMillis(); BeepMuter.restoreSoon() }
        override fun onBeginningOfSpeech() { lastCallback = System.currentTimeMillis() }
        override fun onRmsChanged(rmsdB: Float) { lastCallback = System.currentTimeMillis() }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) {
            partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        }

        override fun onResults(results: Bundle?) {
            watchdog?.cancel()
            BeepMuter.restoreNow()
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            partial = ""
            if (text.isEmpty()) retryListening() else handle(text)
        }

        override fun onError(error: Int) {
            watchdog?.cancel()
            BeepMuter.restoreNow()
            partial = ""
            if (!live) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> end("Microphone permission is off.")
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retryListening()
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> scope.launch { delay(600); if (live) listen() }
                else -> {
                    failures++
                    if (failures >= 3) end("Speech recognition isn't working right now. Check your internet and tap the orb.") else scope.launch { delay(700); if (live) listen() }
                }
            }
        }
    }

    fun toggle() {
        if (live) end("Stopped. Tap the orb to talk again.") else begin()
    }

    private fun begin() {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            note = "This phone has no speech recognition service."
            return
        }
        live = true
        MicLock.held = true
        failures = 0
        note = "Listening…"
        listen()
    }

    private var quiet = 0
    private fun retryListening() {
        quiet++
        if (quiet >= 5) {
            end("No one spoke for a while. Tap the orb to continue.")
        } else if (live) {
            scope.launch { delay(250); if (live) listen() }
        }
    }

    private fun listen() {
        if (!live) return
        phase = Phase.LISTENING
        try {
            killRecognizer()
            val r = SpeechRecognizer.createSpeechRecognizer(ctx)
            r.setRecognitionListener(listener)
            recognizer = r
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            val lang = Prefs.voiceLang(ctx)
            if (lang.isNotBlank()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            if (!com.screenai.assistant.ai.NetState.online.value) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            lastCallback = System.currentTimeMillis()
            BeepMuter.mute(ctx)
            r.startListening(i)
            watchdog = scope.launch {
                // Android can stall silently: if nothing is heard from the recogniser for 6 s, rebuild it
                while (live && phase == Phase.LISTENING) {
                    delay(1000)
                    if (System.currentTimeMillis() - lastCallback > 6000L) { listen(); break }
                }
            }
        } catch (t: Throwable) {
            end("Couldn't start listening: ${t.message}")
        }
    }

    private fun handle(text: String) {
        quiet = 0
        failures = 0
        val low = text.lowercase().trim().trimEnd('.', '!')
        // barge-in by voice: "jarvis stop" / "cancel" silences the voice and aborts any phone task, but keeps the conversation going
        if (Regex("^(?:jarvis[, ]+)?(cancel|abort|never ?mind|jarvis stop|be quiet)$").containsMatchIn(low)) {
            Speaker.stop()
            job?.cancel()
            com.screenai.assistant.control.ControlService.instance?.stopAgent()
            note = "Cancelled. Listening…"
            retryListening()
            return
        }
        if (low in setOf("stop", "exit", "end", "goodbye", "bye", "stop live", "end live")) {
            end("Ended. Tap the orb to talk again.")
            return
        }
        killRecognizer() // half-duplex: the microphone is closed before anything is spoken
        AiRouter.handleCommand(ctx, text)?.let { reply ->
            phase = Phase.SPEAKING
            note = reply
            Speaker.speak(ctx, SpeechText.clean(reply)) { resumeAfterSpeech() }
            return
        }
        val key = AiRouter.keyOrLocal(ctx)
        if (key.isBlank()) {
            end("Add your Gemini key (or a local model) in Settings first.")
            return
        }
        if (GUIDE_PHRASES.any { low.startsWith(it) || low.contains(" $it") }) {
            val svc = com.screenai.assistant.control.ControlService.instance
            if (svc != null) {
                svc.startGuide(text)
                end("Guiding you on screen. Switch to the app and follow the circle.")
                return
            }
            note = "Turn on ProtoAI control in the Agent screen to use Guide mode."
        }
        if (!session.beginUser(text)) { retryListening(); return }
        phase = Phase.THINKING
        note = "Thinking…"
        job?.cancel()
        job = scope.launch {
            val r = try {
                val retrieved = if (useKnowledge) withContext(Dispatchers.IO) { KnowledgeBase.retrieve(ctx, session.lastUserText().orEmpty()) } else ""
                val system = Prompts.withPersonalKnowledge(Prompts.CHAT_SYSTEM, Prefs.personalProfile(ctx), retrieved) + com.screenai.assistant.evolve.Evolution.chatSuffix()
                session.reply(AiRouter.client(ctx, AiRouter.Origin.GENERAL), system)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) { Result.failure(t) }
            r.onSuccess {
                val t = Prompts.tidy(it)
                session.addModel(t)
                if (!live) return@onSuccess
                phase = Phase.SPEAKING
                note = "Speaking… (tap the orb to stop)"
                Speaker.speak(ctx, SpeechText.clean(t, 700)) { resumeAfterSpeech() }
            }.onFailure {
                session.addError(it.friendly())
                if (live) { note = "Listening…"; listen() }
            }
        }
    }

    /** The mic is paused while the assistant speaks (no echo); listening resumes 300 ms after the speech ends. */
    private fun resumeAfterSpeech() {
        if (!live) return
        scope.launch {
            delay(350L)
            if (live && !Speaker.isSpeaking) { note = "Listening…"; listen() }
        }
    }

    /** Tapping the orb while it talks interrupts the voice and goes straight back to listening. */
    fun bargeIn() {
        if (!live) return
        Speaker.stop()
        job?.cancel()
        note = "Listening…"
        listen()
    }

    fun end(message: String) {
        live = false
        MicLock.held = false
        job?.cancel()
        Speaker.stop()
        try { recognizer?.destroy() } catch (_: Throwable) {}
        recognizer = null
        phase = Phase.IDLE
        partial = ""
        note = message
    }

    fun destroy() = end("")
}

@Composable
private fun LiveScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { LiveEngine(ctx, scope) }
    val list = rememberLazyListState()
    DisposableEffect(Unit) { onDispose { engine.destroy() } }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) engine.toggle() else Toast.makeText(ctx, "Microphone permission is needed for Live.", Toast.LENGTH_LONG).show()
    }
    fun tapOrb() {
        if (!ContextCompatGranted(ctx)) ask.launch(Manifest.permission.RECORD_AUDIO)
        else if (engine.live && engine.phase == Phase.SPEAKING) engine.bargeIn()
        else engine.toggle()
    }

    val count = engine.session.messages.size
    LaunchedEffect(count) { if (count > 0) list.animateScrollToItem(count - 1) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Live assist", onBack) {
            TextButton(onClick = { engine.end("New conversation."); engine.session.clear() }) { Text("New", color = Color.White) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Use My Knowledge", modifier = Modifier.weight(1f), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Switch(checked = engine.useKnowledge, onCheckedChange = { engine.useKnowledge = it; Prefs.setUseMyKnowledge(ctx, it) })
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(engine.session.messages.toList()) { m ->
                val mine = m.role == "user"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    SelectionContainer {
                        Text(
                            m.text, fontSize = 15.sp, lineHeight = 22.sp,
                            color = if (mine) Color.White else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clip(RoundedCornerShape(16.dp))
                                .background(if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                                .padding(12.dp)
                        )
                    }
                }
            }
        }
        if (engine.partial.isNotEmpty()) Text(engine.partial, Modifier.padding(horizontal = 24.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val color = when (engine.phase) {
                Phase.LISTENING -> listOf(Color(0xFF2EC4B6), Color(0xFF5B8DEF))
                Phase.THINKING -> listOf(Color(0xFFFFB347), Color(0xFFFF7E5F))
                Phase.SPEAKING -> listOf(Color(0xFF9B6DFF), Color(0xFF5B4BDB))
                Phase.IDLE -> listOf(Color(0xFF6E56F5), Color(0xFF9B6DFF))
            }
            Box(
                Modifier.size(88.dp).clip(CircleShape).background(Brush.linearGradient(color)).clickable { tapOrb() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    when (engine.phase) { Phase.LISTENING -> "🎙"; Phase.THINKING -> "…"; Phase.SPEAKING -> "🔊"; Phase.IDLE -> "✦" },
                    fontSize = 34.sp, color = Color.White
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(engine.note, fontSize = 13.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
            Text("Say \"stop\" to end, \"cancel\" to interrupt. Tap the orb while it talks to cut in.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun ContextCompatGranted(ctx: Context): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
