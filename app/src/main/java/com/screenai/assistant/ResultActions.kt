package com.screenai.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.docs.DocExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class FormatOption(val emoji: String, val label: String, val hint: String, val format: DocExporter.Format)

private val FORMAT_OPTIONS = listOf(
    FormatOption("📄", "PDF document", "Pages, ready to print or share", DocExporter.Format.PDF),
    FormatOption("📝", "Word document", ".docx you can keep editing", DocExporter.Format.DOCX),
    FormatOption("📊", "PowerPoint", "Slides built from headings and bullets", DocExporter.Format.PPTX),
    FormatOption("🌐", "Web page", "A styled .html file", DocExporter.Format.HTML),
    FormatOption("🗒️", "Markdown", "Plain notes (.md)", DocExporter.Format.MD),
    FormatOption("📃", "Text file", "Simple .txt", DocExporter.Format.TXT),
    FormatOption("🗜️", "ZIP bundle", "PDF + Word + PowerPoint + HTML + Markdown", DocExporter.Format.ZIP)
)

/** One place to turn any text into a file: PDF, Word, PowerPoint, HTML, Markdown, Text or a ZIP of all of them. */
@Composable
internal fun CreateDialog(text: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<DocExporter.Saved?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun export(format: DocExporter.Format) {
        if (busy) return
        busy = true
        saved = null
        note = "Creating ${format.ext.uppercase()}…"
        scope.launch {
            try {
                val s = withContext(Dispatchers.IO) { DocExporter.export(ctx, text, format) }
                com.screenai.assistant.docs.Library.add(ctx, "Generated ${format.ext.uppercase()}", text)
                saved = s
                note = "Saved to ${s.where}"
            } catch (t: Throwable) {
                note = "Couldn't create it: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Create a file") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (o in FORMAT_OPTIONS) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = !busy) { export(o.format) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(o.emoji, fontSize = 22.sp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(o.label, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(o.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                note?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
                saved?.let { s ->
                    Row {
                        TextButton(onClick = { DocExporter.open(ctx, s) }) { Text("Open") }
                        TextButton(onClick = { DocExporter.share(ctx, s) }) { Text("Share") }
                    }
                }
            }
        }
    )
}

/** Copy / Listen / Create-a-file buttons for any answer text. */
@Composable
internal fun ResultActions(text: String) {
    val ctx = LocalContext.current
    var speaking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { Speaker.stop() } }
    LaunchedEffect(text) {
        note = null
        speaking = false
        Speaker.stop()
    }

    val shape = RoundedCornerShape(12.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { copyText(ctx, "ProtoAI", Prompts.tidy(text)); note = "Copied" },
                modifier = Modifier.weight(1f), shape = shape
            ) { Text("Copy") }
            OutlinedButton(
                onClick = {
                    if (speaking) {
                        Speaker.stop(); speaking = false
                    } else {
                        Speaker.speak(ctx, Prompts.tidy(text)); speaking = true
                    }
                },
                modifier = Modifier.weight(1f), shape = shape
            ) { Text(if (speaking) "⏹ Stop" else "🔊 Listen") }
        }
        Button(onClick = { showCreate = true }, modifier = Modifier.fillMaxWidth(), shape = shape) { Text("📦  Create a file…") }
        note?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (showCreate) CreateDialog(text) { showCreate = false }
}
