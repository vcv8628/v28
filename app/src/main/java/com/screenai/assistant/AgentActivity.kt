package com.screenai.assistant

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.negotiator.Negotiator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

/** Agent: tell ProtoAI what to do in another app. It taps and types for you, with a Stop bar and confirmations. */
class AgentActivity : ComponentActivity() {
    private var goalFromIntent by mutableStateOf("")
    private var autoStartRequested = false
    private var autoStartAttempts = 0
    private var startAtHome = true
    private val autoStartHandler = Handler(Looper.getMainLooper())
    private val autoStartRunnable = object : Runnable {
        override fun run() {
            if (!autoStartRequested) return
            val service = ControlService.instance
            if (service != null) {
                autoStartRequested = false
                service.startAgent(goalFromIntent, startAtHome)
            } else if (ControlService.isEnabled(this@AgentActivity) && autoStartAttempts++ < 12) {
                autoStartHandler.postDelayed(this, 500)
            } else if (autoStartAttempts >= 12) {
                autoStartRequested = false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goalFromIntent = intent?.getStringExtra(EXTRA_GOAL).orEmpty()
        autoStartRequested = intent?.getBooleanExtra(EXTRA_AUTO_START, false) == true
        startAtHome = intent?.getBooleanExtra(EXTRA_START_AT_HOME, true) != false
        setContent { ScreenAITheme { AgentScreen(goalFromIntent, onBack = { finish() }) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        goalFromIntent = intent.getStringExtra(EXTRA_GOAL).orEmpty()
        autoStartRequested = intent.getBooleanExtra(EXTRA_AUTO_START, false)
        startAtHome = intent.getBooleanExtra(EXTRA_START_AT_HOME, true)
        if (autoStartRequested) autoStartAttempts = 0
    }

    override fun onResume() {
        super.onResume()
        if (autoStartRequested) {
            autoStartAttempts = 0
            autoStartHandler.postDelayed(autoStartRunnable, 450)
        }
    }

    override fun onDestroy() {
        autoStartHandler.removeCallbacks(autoStartRunnable)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GOAL = "goal"
        const val EXTRA_AUTO_START = "auto_start_after_permission"
        const val EXTRA_START_AT_HOME = "start_at_home"
    }
}

private val EXAMPLES = listOf(
    "Open WhatsApp and message Mom: I'll be late",
    "Open Chrome and search for weather today",
    "Open Settings and turn on dark mode",
    "Open YouTube and search lo-fi music",
    "Open Clock and set a 5 minute timer"
)

@Composable
private fun AgentScreen(initialGoal: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var goal by remember(initialGoal) { mutableStateOf(initialGoal) }
    var askSend by remember { mutableStateOf(!Prefs.autoApproveMessages(ctx)) }
    var macroName by remember { mutableStateOf("") }
    var macroVersion by remember { mutableStateOf(0) }
    val macros = remember(macroVersion) { Prefs.agentMacros(ctx) }
    val enabled by ControlService.enabled.collectAsState()
    val running by ControlService.running.collectAsState()
    val paused by ControlService.paused.collectAsState()
    val message by ControlService.message.collectAsState()
    val on = enabled || ControlService.isEnabled(ctx)
    val speak = rememberVoiceInput { goal = if (goal.isBlank()) it else goal.trimEnd() + " " + it }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Agent", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard(if (on) "Phone control is ON ✓" else "Step 1: switch on phone control") {
                Text(
                    if (on) "ProtoAI can tap, type and scroll in other apps, only while you've started a task. You can switch it off any time in Accessibility settings."
                    else "ProtoAI needs the Accessibility permission to operate other apps for you. Open settings, find ProtoAI, and switch it on.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!on) {
                    Text(
                        "If the switch is greyed out (Android 13+): Settings > Apps > ProtoAI > ⋮ menu > Allow restricted settings, then try again.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)
                    )
                    Button(onClick = { ControlService.openSettings(ctx) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)) {
                        Text("Open Accessibility settings")
                    }
                }
            }

            SectionCard("Step 2: tell it what to do") {
                OutlinedTextField(
                    value = goal, onValueChange = { goal = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Task") }, minLines = 2, shape = RoundedCornerShape(14.dp),
                    trailingIcon = { TextButton(onClick = speak) { Text("🎤") } }
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (e in EXAMPLES) OptionChip(e.take(26) + "…", false) { goal = e }
                }
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ask me before sending / posting", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Paying, buying and deleting always ask.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = askSend, onCheckedChange = { askSend = it; Prefs.setAutoApproveMessages(ctx, !it) })
                }
                Text("Maximum run length: ${Prefs.agentMaxSteps(ctx)} steps", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = { if (goal.isNotBlank()) ControlService.start(ctx, goal.trim()) },
                        enabled = on && goal.isNotBlank() && !running,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                    ) { Text(if (running) "Running…" else "▶ Start") }
                    OutlinedButton(
                        onClick = { ControlService.instance?.togglePause() },
                        enabled = running,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                    ) { Text(if (paused) "Resume" else "Pause") }
                    OutlinedButton(onClick = { ControlService.instance?.stopAgent() }, enabled = running, shape = RoundedCornerShape(12.dp)) { Text("Stop") }
                }
                if (message.isNotBlank()) Text(message, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                val steps by ControlService.steps.collectAsState()
                if (steps.isNotEmpty()) {
                    SectionHeader("Step timeline", "${steps.size} steps so far", Modifier.padding(top = 10.dp))
                    steps.takeLast(12).forEachIndexed { i, st ->
                        val last = i == steps.takeLast(12).lastIndex
                        val c = if (last && running) Cyber.Cyan else if (st.contains("fail", true) || st.contains("couldn't", true)) Cyber.Crimson else Cyber.Emerald
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.Top) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c))
                                if (!last) Box(Modifier.width(2.dp).height(18.dp).background(Cyber.Border))
                            }
                            Text(st.take(160), fontSize = 12.sp, color = if (last) Cyber.TextHi else Cyber.TextLo, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
            }

            // ---- Feature #8: Negotiator and Form-Filler
            var negVersion by remember { mutableStateOf(0) }
            var negNote by remember { mutableStateOf("") }
            val negFiles = remember(negVersion) { Negotiator.availableFiles(ctx) }
            val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    Negotiator.stage(ctx, uri)
                        .onSuccess { negNote = "Ready to attach: $it"; negVersion++ }
                        .onFailure { negNote = it.message ?: "Couldn't copy that file." }
                }
            }
            SectionCard("🤝 Negotiator and Form-Filler") {
                Text(
                    "Open a support chat or a form in any app, then tap the ProtoAI bubble > More > Negotiate and pick a task. " +
                        "The agent chats or fills fields using your profile and notes from Personal Brain. It asks you before the first message, and always before a final submit, payment or delete. It never types passwords and skips banking apps.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Quick tasks (they start on whatever is on screen):", fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in Negotiator.PRESETS) OptionChip(p.title, false) { goal = p.goal }
                }
                Text(
                    "Tap a chip to put its task in the box above, then switch to the app and start it from the bubble.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)
                )
                Text("Files it may attach (resume, boarding pass, receipt):", fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp))
                if (negFiles.isEmpty()) Text("None yet.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (f in negFiles) Text("• $f", fontSize = 12.sp)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { pickFile.launch(arrayOf("*/*")) }, shape = RoundedCornerShape(12.dp)) { Text("Add a file") }
                    if (negFiles.isNotEmpty()) TextButton(onClick = { Negotiator.clearStaged(ctx); negVersion++; negNote = "Cleared." }) { Text("Clear list") }
                }
                if (negNote.isNotBlank()) Text(negNote, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = { if (goal.isNotBlank()) ControlService.start(ctx, goal.trim(), true, ControlService.MODE_NEGOTIATOR, 50) },
                        enabled = on && goal.isNotBlank() && !running,
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("▶ Run task above as Negotiator") }
                }
            }

            SectionCard("Saved Agent macros") {
                Text("Save a task once and run it again with one tap. The home-screen widget can run your most recently saved macro.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = macroName, onValueChange = { macroName = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Macro name") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                Button(onClick = {
                    if (macroName.isNotBlank() && goal.isNotBlank()) {
                        Prefs.addAgentMacro(ctx, macroName.trim(), goal.trim())
                        macroName = ""
                        macroVersion++
                    }
                }, enabled = macroName.isNotBlank() && goal.isNotBlank(), modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Save current task as macro") }
                if (macros.isEmpty()) Text("No saved macros yet.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for ((name, macroGoal) in macros) {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(macroGoal, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                        }
                        TextButton(onClick = { goal = macroGoal }) { Text("Edit") }
                        TextButton(onClick = {
                            Prefs.setLastAgentMacro(ctx, macroGoal)
                            ControlService.start(ctx, macroGoal)
                        }) { Text("Run") }
                        TextButton(onClick = { Prefs.removeAgentMacro(ctx, name, macroGoal); macroVersion++ }) { Text("✕") }
                    }
                }
            }

            Text(
                "How it works: ProtoAI reads the on-screen text of the current app, asks Gemini for the next tap or text to type, and repeats (max ${Prefs.agentMaxSteps(ctx)} steps). " +
                    "Screen text is sent to Gemini to decide. It never types passwords and refuses payment and banking apps. A bar at the top of the screen shows each step with a Stop button. " +
                    "Apps that draw their own screens (games, some web views) can't be read.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
