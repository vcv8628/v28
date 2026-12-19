package com.screenai.assistant

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.knowledge.KnowledgeBase
import com.screenai.assistant.memory.ScreenMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Feature #1: scrub back through what was on your screen, or ask "what was that blue sneaker I saw 20 minutes ago?". */
class TimelineActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { TimelineScreen(onBack = { finish() }) } }
    }
}

@Composable
private fun TimelineScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val controlOn by ControlService.enabled.collectAsState()
    val control = controlOn || ControlService.isEnabled(ctx)

    var recording by remember { mutableStateOf(Prefs.timelineOn(ctx)) }
    var seconds by remember { mutableStateOf(Prefs.timelineSeconds(ctx)) }
    var keepHours by remember { mutableStateOf(Prefs.timelineKeepHours(ctx)) }
    var snaps by remember { mutableStateOf<List<ScreenMemory.Snap>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<ScreenMemory.Snap>>(emptyList()) }
    var note by remember { mutableStateOf<String?>(null) }
    var pos by remember { mutableStateOf(0f) }
    val speak = rememberVoiceInput { query = if (query.isBlank()) it else query.trimEnd() + " " + it }

    LaunchedEffect(reload) {
        snaps = withContext(Dispatchers.IO) { ScreenMemory.all(ctx) }
        pos = (snaps.size - 1).coerceAtLeast(0).toFloat()
    }

    fun applyRecording(on: Boolean) {
        recording = on
        Prefs.setTimelineOn(ctx, on)
        ControlService.instance?.applyTimelineSetting()
    }

    fun ask() {
        val q = query.trim()
        if (q.isEmpty()) return
        busy = true
        note = null
        scope.launch {
            val r = ScreenMemory.ask(ctx, q)
            busy = false
            r.onSuccess { answer = it.text; results = it.snaps }.onFailure { answer = null; results = emptyList(); note = it.friendly() }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Time-Travel", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Screen memory") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Remember what's on my screen", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text(
                            "Saves the visible text every few seconds, encrypted, on this phone only. Banking and payment apps, password fields and ProtoAI itself are never saved.",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = recording, onCheckedChange = { applyRecording(it) }, enabled = control)
                }
                if (!control) {
                    Text("Needs phone control: Agent screen → switch on ProtoAI in Accessibility settings.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
                    Button(onClick = { ControlService.openSettings(ctx) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), shape = RoundedCornerShape(12.dp)) { Text("Open Accessibility settings") }
                }
                Text("Every:", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (s in listOf(5, 10, 30, 60)) OptionChip("${s}s", seconds == s) {
                        seconds = s; Prefs.setTimelineSeconds(ctx, s); ControlService.instance?.applyTimelineSetting()
                    }
                }
                Text("Keep for:", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((h, l) in listOf(6 to "6 h", 24 to "1 day", 48 to "2 days", 168 to "1 week")) OptionChip(l, keepHours == h) {
                        keepHours = h; Prefs.setTimelineKeepHours(ctx, h)
                    }
                }
                Text("${snaps.size} screens stored.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }

            SectionCard("Ask your past screens") {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("e.g. the blue sneaker I saw on Instagram 20 minutes ago") }, minLines = 2,
                    shape = RoundedCornerShape(14.dp), trailingIcon = { TextButton(onClick = speak) { Text("🎤") } }
                )
                Button(onClick = { ask() }, enabled = query.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)) {
                    Text(if (busy) "Searching…" else "🔎 Find it")
                }
                note?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
                answer?.let { Text(it, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp)) }
            }

            for (s in results) SnapCard(s, onChanged = { reload++; results = results.filter { r -> r.ts != s.ts } })

            if (snaps.size >= 2) {
                SectionCard("Scrub back in time") {
                    val i = pos.toInt().coerceIn(0, snaps.size - 1)
                    Text(ScreenMemory.whenText(snaps[i].ts) + "  ·  " + snaps[i].app, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Slider(value = pos, onValueChange = { pos = it }, valueRange = 0f..(snaps.size - 1).toFloat())
                    Row(Modifier.fillMaxWidth()) {
                        Text("older", fontSize = 11.sp, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("now", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SnapCard(snaps[pos.toInt().coerceIn(0, snaps.size - 1)], onChanged = { reload++ })
            } else if (snaps.size == 1) {
                SnapCard(snaps[0], onChanged = { reload++ })
            }

            OutlinedButton(
                onClick = { ScreenMemory.clearAll(ctx); reload++; results = emptyList(); answer = null },
                enabled = snaps.isNotEmpty(), modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
            ) { Text("Delete all stored screens") }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SnapCard(s: ScreenMemory.Snap, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    SectionCard(ScreenMemory.whenText(s.ts) + "  ·  " + s.app) {
        s.thumb?.let { bytes ->
            val bmp = remember(s.ts) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(12.dp))
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        if (s.caption.isNotBlank()) Text("🖼 " + s.caption, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        if (s.title.isNotBlank()) Text(s.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(s.text.take(500), fontSize = 12.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = {
                val i = ctx.packageManager.getLaunchIntentForPackage(s.pkg)
                if (i != null) ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else note = "Can't open that app."
            }, shape = RoundedCornerShape(12.dp)) { Text("↗ Open app") }
            if (s.urls.isNotEmpty()) OutlinedButton(onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.urls.first())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }, shape = RoundedCornerShape(12.dp)) { Text("🔗 Open link") }
            OutlinedButton(onClick = { copyText(ctx, "Screen", s.text); note = "Copied" }, shape = RoundedCornerShape(12.dp)) { Text("Copy") }
            OutlinedButton(onClick = {
                scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { KnowledgeBase.add(ctx, (s.caption.ifBlank { s.title }).ifBlank { s.app }, s.text.ifBlank { s.caption }, "time-travel") }
                    }
                    note = if (r.isSuccess) "Saved to Personal Brain" else "Couldn't save: ${r.exceptionOrNull()?.message}"
                }
            }, shape = RoundedCornerShape(12.dp)) { Text("🧠 Brain") }
            TextButton(onClick = { ScreenMemory.delete(ctx, s.ts); onChanged() }) { Text("✕ Delete") }
        }
        note?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
    }
}
