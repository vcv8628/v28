package com.screenai.assistant

import com.screenai.assistant.ai.AiRouter

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.code.AgentCoder
import com.screenai.assistant.code.CodeRunner
import com.screenai.assistant.evolve.Evolution
import com.screenai.assistant.evolve.ShakeDetector
import com.screenai.assistant.overlay.FloatingService
import com.screenai.assistant.vibe.VibeApp
import com.screenai.assistant.code.Lang
import com.screenai.assistant.code.Linter
import com.screenai.assistant.docs.DocExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A small coding playground: write, check, run (12 languages online; HTML on the phone) and fix with AI. */
class CodeLabActivity : ComponentActivity() {
    private val shakes = mutableStateOf(0)
    private var shake: ShakeDetector? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { CodeLabScreen(onBack = { finish() }, shakeCount = shakes.value) } }
    }

    override fun onResume() {
        super.onResume()
        // Feature #42: a "when I'm coding" mutation applies while this screen is in front.
        Evolution.setCodingHint(true)
        if (Prefs.evolveShake(this)) {
            shake?.stop()
            shake = ShakeDetector { shakes.value = shakes.value + 1 }.also { it.start(this) }
        }
    }

    override fun onPause() {
        Evolution.setCodingHint(false)
        shake?.stop()
        shake = null
        super.onPause()
    }

    companion object {
        const val EXTRA_LANG = "lang"
        const val EXTRA_CODE = "code"
        const val EXTRA_RUN = "run"
    }
}

private val Terminal = Color(0xFF14111F)
private val TerminalText = Color(0xFFE9E5FF)

@Composable
private fun CodeLabScreen(onBack: () -> Unit, shakeCount: Int = 0) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var lang by remember { mutableStateOf(Lang.PYTHON) }
    val codes = remember {
        mutableStateMapOf<Lang, String>().also { m ->
            for (l in Lang.values()) m[l] = Prefs.getText(ctx, "code_" + l.name, l.template)
        }
    }
    var stdin by remember { mutableStateOf("") }
    var aiRequest by remember { mutableStateOf("") }

    var issues by remember { mutableStateOf<List<Linter.Issue>?>(null) }
    var output by remember { mutableStateOf<CodeRunner.RunOutput?>(null) }
    var outputError by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiReply by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    val code = codes[lang].orEmpty()
    var autoRun by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val i = (ctx as? android.app.Activity)?.intent
        val incoming = i?.getStringExtra(CodeLabActivity.EXTRA_CODE)
        if (!incoming.isNullOrBlank()) {
            val tag = i.getStringExtra(CodeLabActivity.EXTRA_LANG).orEmpty()
            val l = if (tag == "html") Lang.HTML else Lang.values().firstOrNull { it.piston == tag } ?: Lang.PYTHON
            lang = l
            codes[l] = incoming
            Prefs.putText(ctx, "code_" + l.name, incoming)
            i.removeExtra(CodeLabActivity.EXTRA_CODE)
            if (i.getBooleanExtra(CodeLabActivity.EXTRA_RUN, false)) autoRun = true
        }
    }

    fun setCode(value: String) {
        codes[lang] = value
        Prefs.putText(ctx, "code_" + lang.name, value)
    }

    fun clearResults() {
        issues = null; output = null; outputError = null; aiReply = null; preview = null; note = null
    }

    fun check() {
        issues = Linter.check(lang, code)
    }

    fun run() {
        val found = Linter.check(lang, code)
        issues = found
        output = null
        outputError = null
        aiReply = null
        if (lang == Lang.HTML) {
            preview = code
            return
        }
        preview = null
        running = true
        scope.launch {
            val r = CodeRunner.run(ctx, lang, code, stdin)
            running = false
            r.onSuccess { output = it }.onFailure { outputError = it.message ?: "Couldn't run the code" }
        }
    }

    LaunchedEffect(autoRun) {
        if (autoRun) {
            autoRun = false
            run()
        }
    }

    fun problemsText(): String {
        val sb = StringBuilder()
        issues?.forEach { sb.append("Line ").append(it.line).append(": ").append(it.message).append('\n') }
        output?.let {
            val extra = (it.compile + "\n" + it.stderr).trim()
            if (extra.isNotEmpty()) sb.append(extra.take(1500))
        }
        return sb.toString()
    }

    fun fixWithAi() {
        val key = AiRouter.keyOrLocal(ctx)
        if (key.isBlank()) {
            note = "Add your Gemini API key in Settings first."
            return
        }
        aiBusy = true
        aiReply = null
        note = null
        scope.launch {
            val r = AiRouter.client(ctx, AiRouter.Origin.CODE).generate(
                prompt = Prompts.codeFix(lang.label, code, problemsText()),
                system = Prompts.CODE_SYSTEM,
                thinkingLevel = "medium",
                maxOutputTokens = 8192
            )
            aiBusy = false
            r.onSuccess { aiReply = it }.onFailure { note = it.friendly() }
        }
    }

    fun writeWithAi() {
        val key = AiRouter.keyOrLocal(ctx)
        val request = aiRequest.trim()
        if (request.isEmpty()) return
        if (key.isBlank()) {
            note = "Add your Gemini API key in Settings first."
            return
        }
        aiBusy = true
        note = null
        scope.launch {
            val r = AiRouter.client(ctx, AiRouter.Origin.CODE).generate(
                prompt = Prompts.codeGen(lang.label, request),
                system = Prompts.CODE_GEN_SYSTEM,
                maxOutputTokens = 8192
            )
            aiBusy = false
            r.onSuccess {
                setCode(Prompts.stripFences(it) + "\n")
                clearResults()
                note = "Code written. Tap Run to try it."
            }.onFailure { note = it.friendly() }
        }
    }

    // ---- agentic loop: Plan -> Generate -> Lint -> Execute -> Debug (up to 3 retries)
    var agentLog by remember { mutableStateOf<List<String>>(emptyList()) }
    var agentPlan by remember { mutableStateOf("") }
    var agentJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun autoBuild() {
        val key = AiRouter.keyOrLocal(ctx)
        val request = aiRequest.trim()
        if (request.isEmpty()) return
        if (key.isBlank()) {
            note = "Add your Gemini API key in Settings first."
            return
        }
        aiBusy = true
        note = null
        agentLog = emptyList()
        agentPlan = ""
        clearResults()
        val target = lang
        agentJob = scope.launch {
            try {
                val outcome = AgentCoder.run(
                    context = ctx,
                    client = AiRouter.client(ctx, AiRouter.Origin.CODE),
                    lang = target,
                    request = request,
                    stdin = stdin,
                    maxRetries = 3,
                    onStep = { agentLog = agentLog + it }
                )
                agentPlan = outcome.plan
                if (outcome.code.isNotBlank()) {
                    codes[target] = outcome.code + "\n"
                    Prefs.putText(ctx, "code_" + target.name, outcome.code + "\n")
                }
                outcome.output?.let { output = it }
                if (target == Lang.HTML && outcome.code.isNotBlank()) preview = outcome.code
                note = if (outcome.ok) "Auto-build finished in ${outcome.attempts} attempt(s)."
                else "Auto-build stopped: " + outcome.error.take(300)
            } catch (e: kotlinx.coroutines.CancellationException) {
                note = "Auto-build stopped."
            } catch (t: Throwable) {
                note = "Auto-build failed: ${t.message}"
            } finally {
                aiBusy = false
            }
        }
    }

    // ---- Feature #7: Vibe-to-App micro-widget
    var vibeHtml by remember { mutableStateOf<String?>(null) }

    fun buildVibeApp() {
        val key = AiRouter.keyOrLocal(ctx)
        val request = aiRequest.trim()
        if (request.isEmpty()) return
        if (key.isBlank()) {
            note = "Add your Gemini API key in Settings first."
            return
        }
        aiBusy = true
        note = null
        scope.launch {
            val r = VibeApp.build(ctx, request, "", null, null)
            aiBusy = false
            r.onSuccess {
                vibeHtml = it.html
                note = it.notes.ifBlank { "Mini-app ready below." }
            }.onFailure { note = it.friendly() }
        }
    }

    // ---- Feature #42: Self-Mutating App
    var evolveText by remember { mutableStateOf("") }
    var evolveNote by remember { mutableStateOf<String?>(null) }
    var evolveBusy by remember { mutableStateOf(false) }
    var evolveOpen by remember { mutableStateOf(false) }
    LaunchedEffect(shakeCount) { if (shakeCount > 0) evolveOpen = true }

    fun evolve(request: String) {
        if (request.isBlank()) return
        evolveBusy = true
        evolveNote = null
        scope.launch {
            val r = Evolution.mutate(ctx, request)
            evolveBusy = false
            r.onSuccess { evolveNote = "Applied: " + Evolution.describe(it) }.onFailure { evolveNote = it.friendly() }
        }
    }

    fun saveFile() {
        scope.launch {
            try {
                val s = withContext(Dispatchers.IO) {
                    DocExporter.saveBytes(ctx, "protoV9 code.${lang.ext}", lang.mime, code.toByteArray(Charsets.UTF_8))
                }
                note = "Saved to ${s.where}"
            } catch (t: Throwable) {
                note = "Couldn't save: ${t.message}"
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Code Lab", onBack)
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // language tabs
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (l in Lang.values()) {
                    val sel = l == lang
                    Text(
                        l.label,
                        color = if (sel) Color.White else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (sel) Violet else MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { if (!sel) { lang = l; clearResults() } }
                            .padding(horizontal = 20.dp, vertical = 9.dp)
                    )
                }
            }

            // AI writes code
            val speakRequest = rememberVoiceInput { aiRequest = if (aiRequest.isBlank()) it else aiRequest.trimEnd() + " " + it }
            OutlinedTextField(
                value = aiRequest,
                onValueChange = { aiRequest = it },
                trailingIcon = { TextButton(onClick = speakRequest) { Text("🎤") } },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Describe what to build, AI writes the ${lang.label} code") },
                shape = RoundedCornerShape(14.dp)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { writeWithAi() },
                    enabled = aiRequest.isNotBlank() && !aiBusy,
                    shape = RoundedCornerShape(12.dp)
                ) { Text("✨ Write code") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { autoBuild() },
                    enabled = aiRequest.isNotBlank() && !aiBusy,
                    shape = RoundedCornerShape(12.dp)
                ) { Text("🚀 Auto-build") }
                if (aiBusy) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { buildVibeApp() },
                    enabled = aiRequest.isNotBlank() && !aiBusy,
                    shape = RoundedCornerShape(12.dp)
                ) { Text("📱 Vibe-to-App") }
                if (agentJob?.isActive == true) {
                    TextButton(onClick = { agentJob?.cancel() }) { Text("Stop auto-build") }
                }
            }
            Text(
                "Auto-build plans, writes, lints, runs, and fixes the code by itself (up to 3 repair rounds). Vibe-to-App makes a tiny offline web tool you can pin as a floating window.",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // editor
            OutlinedTextField(
                value = code,
                onValueChange = { setCode(it) },
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                minLines = 10,
                maxLines = 26,
                shape = RoundedCornerShape(14.dp)
            )

            if (lang != Lang.HTML) {
                OutlinedTextField(
                    value = stdin,
                    onValueChange = { stdin = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Input for the program (optional)") },
                    shape = RoundedCornerShape(14.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { run() }, enabled = !running, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                    Text(if (lang == Lang.HTML) "▶ Preview" else "▶ Run")
                }
                OutlinedButton(onClick = { check() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("🔍 Check") }
                OutlinedButton(onClick = { fixWithAi() }, enabled = !aiBusy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("🤖 Fix") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { copyText(ctx, "Code", code); note = "Copied" }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("Copy") }
                OutlinedButton(onClick = { saveFile() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("Save file") }
                OutlinedButton(onClick = { setCode(lang.template); clearResults() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("Reset") }
            }

            note?.let { Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp) }

            if (lang != Lang.HTML) {
                Text(
                    "C and Python run on a public online compiler, so your code is sent there. Don't paste secrets.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (agentLog.isNotEmpty()) {
                SectionCard("🚀 Auto-build log") {
                    for (line in agentLog) Text(line, fontSize = 13.sp, modifier = Modifier.padding(vertical = 2.dp))
                    if (agentPlan.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Plan", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(agentPlan, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            vibeHtml?.let { html ->
                HtmlPreview(html)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        FloatingService.pinMiniApp(ctx, aiRequest.trim().take(28).ifBlank { "Mini-app" }, html)
                        note = "Pinned as a floating window (allow 'Display over other apps' if asked)."
                    }, shape = RoundedCornerShape(12.dp)) { Text("📌 Pin as floating window") }
                    TextButton(onClick = { vibeHtml = null }) { Text("Close") }
                }
            }

            SectionCard("🧬 Evolve ProtoAI") {
                if (!evolveOpen) {
                    Text(
                        "Change how the floating bubble, sidebar and colours look or behave, live. Shake the phone (if enabled) to open this.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { evolveOpen = true }, shape = RoundedCornerShape(12.dp)) { Text("Open") }
                } else {
                    val speakEvolve = rememberVoiceInput { evolveText = if (evolveText.isBlank()) it else evolveText.trimEnd() + " " + it }
                    OutlinedTextField(
                        value = evolveText,
                        onValueChange = { evolveText = it },
                        trailingIcon = { TextButton(onClick = speakEvolve) { Text("🎤") } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("e.g. make floating buttons larger and purple when I'm coding") },
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { evolve(evolveText); evolveText = "" },
                            enabled = evolveText.isNotBlank() && !evolveBusy,
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Apply") }
                        OutlinedButton(onClick = { evolveNote = if (Evolution.undo(ctx)) "Undone." else "Nothing to undo." }, shape = RoundedCornerShape(12.dp)) { Text("Undo") }
                        OutlinedButton(onClick = { Evolution.reset(ctx); evolveNote = "Back to default." }, shape = RoundedCornerShape(12.dp)) { Text("Reset") }
                        if (evolveBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    evolveNote?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Changes hot-reload the floating bubble and sidebar at once. It only adjusts safe settings (sizes, colours, prompt style), it never runs new code.",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // issues
            issues?.let { list ->
                SectionCard(if (list.isEmpty()) "Check" else "Problems found (${list.size})") {
                    if (list.isEmpty()) {
                        Text("No obvious problems found ✓  (this quick check can't catch everything)", color = Good, fontSize = 14.sp)
                    } else {
                        for (i in list) {
                            val color = when (i.level) {
                                Linter.Level.ERROR -> Color(0xFFD9534F)
                                Linter.Level.WARN -> Color(0xFFD98E04)
                                Linter.Level.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Row(Modifier.padding(vertical = 3.dp)) {
                                Text("Line ${i.line}", color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.width(64.dp))
                                Text(i.message, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            if (running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Running on the online compiler…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            outputError?.let {
                SectionCard("Couldn't run", tint = Color(0xFFFFEDEB)) {
                    Text(it, fontSize = 13.sp, color = Color(0xFF5A1A14))
                }
            }

            output?.let { o ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Terminal).padding(16.dp)) {
                    Text(
                        (if (o.ok) "✓ " else "✗ ") + o.status + (o.time?.let { "  ·  ${it}s" } ?: "") + "  ·  " + o.backend,
                        color = if (o.ok) Good else Color(0xFFFF8A80), fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                    val body = buildString {
                        if (o.compile.isNotBlank()) append(o.compile.trimEnd()).append("\n")
                        if (o.stdout.isNotEmpty()) append(o.stdout.trimEnd()).append("\n")
                        if (o.stderr.isNotBlank()) append(o.stderr.trimEnd()).append("\n")
                    }.trimEnd()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (body.isEmpty()) "(no output)" else body,
                        color = TerminalText, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp
                    )
                }
            }

            preview?.let { html -> HtmlPreview(html) }

            aiReply?.let { reply ->
                val marker = "Fixed code:"
                val at = reply.indexOf(marker)
                val explanation = (if (at >= 0) reply.substring(0, at) else reply).replace("Problem:", "").trim()
                SectionCard("🤖 AI suggestion") {
                    Text(Prompts.tidy(explanation), fontSize = 14.sp, lineHeight = 21.sp)
                    if (at >= 0) {
                        val fixed = Prompts.stripFences(reply.substring(at + marker.length))
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { setCode(fixed + "\n"); aiReply = null; clearResults(); note = "Fix applied. Tap Run." }, shape = RoundedCornerShape(12.dp)) {
                                Text("Apply fix")
                            }
                            TextButton(onClick = { aiReply = null }) { Text("Dismiss") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HtmlPreview(html: String) {
    SectionCard("Preview") {
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = WebViewClient()
                }
            },
            update = { wv ->
                if (wv.tag != html) {
                    wv.tag = html
                    wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
        )
    }
}
