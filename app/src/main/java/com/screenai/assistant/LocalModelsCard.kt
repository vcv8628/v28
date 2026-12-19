package com.screenai.assistant

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.screenai.assistant.ai.AiRouter
import com.screenai.assistant.ai.NetState
import com.screenai.assistant.local.LocalEngine
import com.screenai.assistant.local.LocalModels
import com.screenai.assistant.local.Slot
import kotlinx.coroutines.launch

/** Settings > "Local Offline Models": three external .gguf slots, AI mode, and auto-fallback. Nothing is bundled or copied. */
@Composable
internal fun LocalModelsCard() {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    var mode by remember { mutableStateOf(AiRouter.mode(ctx)) }
    var fallback by remember { mutableStateOf(Prefs.autoFallback(ctx)) }
    var speak by remember { mutableStateOf(Prefs.speakLocal(ctx)) }
    var pickingFor by remember { mutableStateOf<Slot?>(null) }
    var note by remember { mutableStateOf("") }
    val online by NetState.online.collectAsState()
    val loadedNow by LocalEngine.loaded.collectAsState()
    var busySlot by remember { mutableStateOf<Slot?>(null) }
    var lowRam by remember { mutableStateOf<LocalEngine.LowRamException?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val slot = pickingFor
        pickingFor = null
        if (uri != null && slot != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (t: Throwable) {
                // some providers don't offer persistable grants; the model then needs picking again after a reboot
            }
            val name = LocalModels.displayName(ctx, uri)
            LocalModels.set(ctx, slot, uri)
            note = if (name.endsWith(".gguf", ignoreCase = true)) "Saved ${slot.key}: $name" else "Saved, but \"$name\" doesn't end in .gguf. Make sure it is the right file."
            version++
        }
    }

    var ramFree by remember { mutableStateOf(LocalEngine.availMemBytes(ctx)) }
    val ramTotal = remember {
        val mi = android.app.ActivityManager.MemoryInfo()
        (ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        mi.totalMem.coerceAtLeast(1L)
    }
    LaunchedEffect(Unit) {
        while (true) {
            ramFree = LocalEngine.availMemBytes(ctx)
            kotlinx.coroutines.delay(2500)
        }
    }

    val legacyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { version++ }
    val allFiles = remember(version) { hasAllFilesAccess(ctx) }

    SectionCard("Local Offline Models") {
        Text(
            "Optional. Pick .gguf files from your phone's storage. They are read in place (never copied, never bundled in the app) and only ONE is held in RAM at a time.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // live free-RAM bar
        val usedFrac = (1f - ramFree.toFloat() / ramTotal.toFloat()).coerceIn(0.02f, 1f)
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Free RAM", fontSize = 12.sp, color = Cyber.TextLo, modifier = Modifier.weight(1f))
            StatusChip(LocalEngine.gb(ramFree) + " free", if (ramFree < 1_500_000_000L) Cyber.Amber else Cyber.Emerald)
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Cyber.Border)) {
            Box(Modifier.fillMaxWidth(usedFrac).height(8.dp).clip(RoundedCornerShape(4.dp)).background(if (usedFrac > 0.8f) Cyber.Amber else Cyber.Cyan))
        }
        Text(
            if (allFiles) "✓ All-files access granted: models can be opened directly by path." else "All-files access is off. Models chosen with the file picker still work; turn it on for direct path loading.",
            fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            if (!allFiles) OutlinedButton(onClick = {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (t: Throwable) {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } else {
                    legacyPerm.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }, shape = RoundedCornerShape(12.dp)) { Text("Allow all-files access") }
            OutlinedButton(onClick = {
                note = LocalModels.scanModelsFolder(ctx)
                version++
            }, shape = RoundedCornerShape(12.dp)) { Text("Scan /protoAI/models") }
        }
        val loaded = loadedNow
        lowRam?.let { warn ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { lowRam = null },
                title = { Text("Low memory") },
                text = { Text("${warn.message} Loading it anyway can make the phone slow or close other apps.") },
                confirmButton = {
                    TextButton(onClick = {
                        val slot = warn.slot
                        lowRam = null
                        busySlot = slot
                        scope.launch {
                            val r = LocalEngine.ensureLoaded(ctx, slot, force = true)
                            busySlot = null
                            r.onSuccess { note = "Loaded ${it.slot.key}." }
                            r.onFailure { e -> note = e.message ?: "Couldn't load the model."; AiRouter.say(note) }
                            version++
                        }
                    }) { Text("Load Anyway") }
                },
                dismissButton = { TextButton(onClick = { lowRam = null }) { Text("Cancel") } }
            )
        }
        for (slot in Slot.values()) {
            val uri = remember(version) { LocalModels.uri(ctx, slot) }
            val onDisk = remember(version) { uri != null && LocalModels.readable(ctx, slot) }
            Column(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(16.dp)).background(Cyber.SlateHigh).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(slot.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    when {
                        busySlot == slot -> StatusChip("LOADING", Cyber.Amber)
                        loaded == slot -> StatusChip("LOADED IN RAM", Cyber.Emerald)
                        onDisk -> StatusChip("ON DISK", Cyber.Cyan)
                        else -> StatusChip("MISSING", Cyber.Crimson)
                    }
                }
                Text("Expected: ${slot.expected}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "Get it: huggingface.co/${slot.repo}",
                    fontSize = 11.sp, color = Cyber.Cyan,
                    modifier = Modifier.clickable {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/${slot.repo}/tree/main")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                )
                if (uri == null) {
                    Text("Not set", fontSize = 12.sp)
                } else {
                    val name = remember(version) { LocalModels.displayName(ctx, uri) }
                    val size = remember(version) { LocalModels.sizeBytes(ctx, uri) }
                    val ok = remember(version) { LocalModels.readable(ctx, slot) }
                    val ram = when {
                        busySlot == slot -> "⏳ Loading… (this takes a few seconds)"
                        loaded == slot -> "● Loaded in RAM (~" + String.format(java.util.Locale.US, "%.1f", slot.ramMb / 1000.0) + " GB)"
                        ok -> "Unloaded (Ready)"
                        else -> "⚠ Can't open the file. Pick it again."
                    }
                    Text(
                        name + (if (size > 0) "  ·  ${size / (1024 * 1024)} MB" else "") + "\n" + ram,
                        fontSize = 12.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    OutlinedButton(onClick = { pickingFor = slot; picker.launch(arrayOf("*/*")) }, shape = RoundedCornerShape(12.dp)) {
                        Text(if (uri == null) "Choose file" else "Change")
                    }
                    if (uri != null) OutlinedButton(
                        onClick = {
                            if (busySlot == null) {
                                busySlot = slot
                                scope.launch {
                                    // ensureLoaded() releases any other loaded model first (single-model rule)
                                    val r = LocalEngine.ensureLoaded(ctx, slot)
                                    busySlot = null
                                    r.onSuccess { l -> note = if (l.note.isNotBlank()) l.note else "Loaded ${l.slot.key}." }
                                    r.onFailure { e ->
                                        if (e is LocalEngine.LowRamException) lowRam = e
                                        else { note = e.message ?: "Couldn't load the model."; AiRouter.say(note) }
                                    }
                                    version++
                                }
                            }
                        },
                        enabled = busySlot == null && loaded != slot,
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Load") }
                    if (uri != null) OutlinedButton(
                        onClick = {
                            scope.launch {
                                LocalEngine.unload()
                                note = "Unloaded. The memory is free."
                                version++
                            }
                        },
                        enabled = busySlot == null && loaded == slot,
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Unload") }
                    if (uri != null) TextButton(onClick = {
                        scope.launch { if (LocalEngine.loaded.value == slot) LocalEngine.unload() }
                        LocalModels.set(ctx, slot, null)
                        version++
                    }) { Text("Remove") }
                }
            }
        }

        Text("Active mode", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (m in AiRouter.Mode.values()) {
                OptionChip(m.label, mode == m) {
                    mode = m
                    AiRouter.setMode(ctx, m)
                    if (m == AiRouter.Mode.CLOUD_GEMINI) scope.launch { LocalEngine.unload() }
                    version++
                }
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Retry a failed request locally (opt-in)", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("Off by default. The AI never switches by itself. If you turn this on, a request that fails for lack of internet is retried on a local model, once, without changing your selection.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = fallback, onCheckedChange = { fallback = it; Prefs.setAutoFallback(ctx, it) })
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Speak status messages", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("Off by default. Jarvis speaks only his greeting, task results and answers.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = speak, onCheckedChange = { speak = it; Prefs.setSpeakLocal(ctx, it) })
        }
        val status = remember(version, online, mode) { AiRouter.statusText(ctx) }
        Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        if (note.isNotBlank()) Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        Text(
            "Voice: \"switch to local AI\", \"switch to local coder\", \"use Gemma\", \"switch to Gemini\", \"use local model\", \"switch to coder\", \"which AI is active\".",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)
        )
    }
}

private fun hasAllFilesAccess(ctx: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED


/** Settings > "Hands-free voice": the "Hey Jarvis" wake listener and how spoken commands are routed. */
@Composable
internal fun HandsFreeCard() {
    val ctx = LocalContext.current
    var wakeOn by remember { mutableStateOf(Prefs.wakeListening(ctx)) }
    var voiceMode by remember { mutableStateOf(VoiceRouting.mode(ctx)) }
    var granted by remember {
        mutableStateOf(androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        WakeBus.notifyChanged()
    }

    SectionCard("Hands-free voice") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Hands-Free Wake Listening", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text(
                    "Off by default. When on, the microphone listens for \"Jarvis\", \"Hey Jarvis\" or \"Jarvis turn on\" (and \"Proto\" commands) and then starts Jarvis mode. It pauses while the screen is off or anything is speaking. Costs a little battery and shows Android's mic indicator. You can also just tap Jarvis in the floating menu.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = wakeOn, onCheckedChange = {
                wakeOn = it
                Prefs.setWakeListening(ctx, it)
                if (it && !granted) micPerm.launch(android.Manifest.permission.RECORD_AUDIO) else WakeBus.notifyChanged()
            })
        }
        if (wakeOn && !granted) {
            OutlinedButton(onClick = { micPerm.launch(android.Manifest.permission.RECORD_AUDIO) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 6.dp)) {
                Text("Allow microphone")
            }
        }
        var ukInstalled by remember { mutableStateOf(true) }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            while (true) {
                ukInstalled = Speaker.hasUkVoice(ctx)
                kotlinx.coroutines.delay(2500L)
            }
        }
        if (!ukInstalled) {
            Text("No British (en-GB) voice is installed yet, so Jarvis sounds generic.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            OutlinedButton(onClick = {
                try {
                    ctx.startActivity(android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (t: Throwable) {
                    try { ctx.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { }
                }
            }, shape = RoundedCornerShape(12.dp)) { Text("Download UK Voice") }
        }
        var clips by remember { mutableStateOf(Prefs.getText(ctx, "jarvis_clips", "0") == "1") }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Use the bundled Jarvis voice clips", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("Off by default: Jarvis speaks everything live in a British voice. On = recorded clips for start, done and error.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = clips, onCheckedChange = { clips = it; Prefs.putText(ctx, "jarvis_clips", if (it) "1" else "0") })
        }
        Text("Jarvis & Agent Automation", fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(top = 14.dp))
        AutoSwitch("Auto-approve Messages & Chats", "On: \"Send\" in a chat app is tapped directly. Off: the agent asks first.", Prefs.autoApproveMessages(ctx)) { Prefs.setAutoApproveMessages(ctx, it) }
        AutoSwitch("Auto-approve Payments & Purchases", "Pay, Pay again, Send money, UPI, ₹, $, Buy now, Place order. Off: the agent stops and asks. Scheduled runs refuse these unless this is on. Banking apps stay blocked either way.", Prefs.autoApprovePayments(ctx)) { Prefs.setAutoApprovePayments(ctx, it) }
        AutoSwitch("Auto-approve Deletions & Uninstalls", "Delete, Remove, Uninstall, Clear all. Off: the agent stops and asks.", Prefs.autoApproveDeletions(ctx)) { Prefs.setAutoApproveDeletions(ctx, it) }
        AutoSwitch("Auto-approve System Settings Changes", "Reset, erase, disable, permission changes inside Settings. Off: the agent stops and asks.", Prefs.autoApproveSystem(ctx)) { Prefs.setAutoApproveSystem(ctx, it) }
        AutoSwitch("Hands-Free Voice-Only Permission Prompt", "On: when the agent pauses, Jarvis asks aloud and listens for yes / no. The Approve / Cancel buttons always work too.", Prefs.voicePermission(ctx)) { Prefs.setVoicePermission(ctx, it) }
        AutoSwitch("Smart Turbo Mode (Adaptive Fast Polling)", "On: the agent moves on as soon as the screen settles (150 ms checks) instead of a fixed 1.3 s pause.", Prefs.turbo(ctx)) { Prefs.setTurbo(ctx, it) }
        AutoSwitch("Auto-Close App in Recents After Task", "Scheduled runs swipe the app out of Recents when they finish.", Prefs.autoCloseRecents(ctx)) { Prefs.setAutoCloseRecents(ctx, it) }
        AutoSwitch("Auto-Cut Mobile Data & Lock After Task", "Scheduled runs turn mobile data off again (if they turned it on) and lock the phone.", Prefs.autoCutDataLock(ctx)) { Prefs.setAutoCutDataLock(ctx, it) }
        var liveSteps by remember { mutableStateOf(Prefs.liveSteps(ctx)) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Show live agent steps popup", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text(
                    "Off by default: while the agent works you only see a compact pulsing pill (Step n/m with a stop button). Tap it to open the live list of steps. It disappears when the task ends. On = the details card is open from the start.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = liveSteps, onCheckedChange = { liveSteps = it; Prefs.setLiveSteps(ctx, it) })
        }
        Text("Jarvis voice clips: J.A.R.V.I.S. pack by FlynnCruse, licensed CC BY-NC 4.0 (non-commercial use).", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        Text("Voice commands go to", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, label) in listOf("auto" to "Auto", "agent" to "Agent (control phone)", "chat" to "Chat (answers)")) {
                OptionChip(label, voiceMode == key) {
                    voiceMode = key
                    Prefs.putText(ctx, "voice_mode", key)
                }
            }
        }
        Text(
            "Auto sends \"open\", \"tap\", \"turn on\", \"scroll\"… to the Agent and \"what\", \"explain\", \"summarize\"… to chat. You can also say \"switch to agent mode\" or \"switch to chat mode\".",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun AutoSwitch(title: String, desc: String, initial: Boolean, onChange: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(initial) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(desc, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = { on = it; onChange(it) })
    }
}
