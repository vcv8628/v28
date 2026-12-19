package com.screenai.assistant

import com.screenai.assistant.ai.AiRouter

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.knowledge.KnowledgeBase
import com.screenai.assistant.docs.Attachments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI for importing, searching and managing the on-device Personal Brain. */
class KnowledgeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { KnowledgeScreen(onBack = { finish() }) } }
    }
}

@Composable
private fun KnowledgeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var profile by remember { mutableStateOf(Prefs.personalProfile(context)) }
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val documents = remember(refresh) { KnowledgeBase.list(context) }

    fun saveNote() {
        if (note.isBlank() || busy) return
        scope.launch {
            try {
                withContext(Dispatchers.IO) { KnowledgeBase.add(context, title, note, tags) }
                note = ""; title = ""; tags = ""; refresh++
                Toast.makeText(context, "Saved to Personal Brain", Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) { Toast.makeText(context, t.message ?: "Couldn't save note", Toast.LENGTH_LONG).show() }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val attachment = withContext(Dispatchers.IO) { Attachments.read(context, uri) }
                    val extracted = if (attachment.text != null) attachment.text else {
                        val key = AiRouter.keyOrLocal(context)
                        if (key.isBlank()) throw IllegalStateException("Add your Gemini API key in Settings to extract text from PDFs.")
                        if (attachment.mime != "application/pdf" || attachment.bytes == null) throw IllegalStateException("This file has no readable text.")
                        if (attachment.bytes.size > 13_000_000) throw IllegalStateException("PDF is too large for text extraction. Use a PDF under 13 MB.")
                        val response = AiRouter.client(context, AiRouter.Origin.GENERAL).generate(
                            prompt = "Extract the complete readable text from this PDF. Preserve headings, definitions, formulas and paragraph order. Return only the extracted text; do not summarize.",
                            image = attachment.bytes, mimeType = "application/pdf", maxOutputTokens = 8192
                        )
                        response.getOrThrow()
                    }
                    withContext(Dispatchers.IO) { KnowledgeBase.add(context, attachment.name, extracted, tags) }
                    refresh++
                    Toast.makeText(context, "${attachment.name} added to Personal Brain", Toast.LENGTH_LONG).show()
                } catch (t: Throwable) {
                    Toast.makeText(context, t.message ?: "Couldn't import file", Toast.LENGTH_LONG).show()
                } finally { busy = false }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
        ScreenHeader("Personal Brain", onBack)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Add knowledge", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("Import TXT, Markdown, code and PDF files, or paste your own notes. Your saved content is stored locally on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        OutlinedButton(onClick = { picker.launch(arrayOf("application/pdf", "text/*", "text/markdown", "application/octet-stream")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Importing…" else "＋ Import file (PDF / TXT / MD / code)") }
                        OutlinedTextField(value = title, onValueChange = { title = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Note title") }, singleLine = true)
                        OutlinedTextField(value = tags, onValueChange = { tags = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Tags (optional, e.g. #Transformers)") }, singleLine = true)
                        OutlinedTextField(value = note, onValueChange = { note = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Paste notes or facts") }, minLines = 4)
                        Button(onClick = { saveNote() }, enabled = note.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text("Save to Personal Brain") }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Personal AI profile", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("Optional instructions that guide the AI's teaching and response style.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(value = profile, onValueChange = { profile = it }, modifier = Modifier.fillMaxWidth(), minLines = 3, label = { Text("How should your AI teach you?") })
                        Button(onClick = { Prefs.setPersonalProfile(context, profile); Toast.makeText(context, "Profile saved", Toast.LENGTH_SHORT).show() }, modifier = Modifier.fillMaxWidth()) { Text("Save profile") }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Search your Brain", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search a topic or question") }, singleLine = true)
                        Button(onClick = { result = KnowledgeBase.retrieve(context, query, 5).ifBlank { "No matching notes found. Add relevant material first." } }, modifier = Modifier.fillMaxWidth(), enabled = query.isNotBlank()) { Text("Search notes") }
                        if (result.isNotBlank()) Text(result, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { Text("Saved sources (${documents.size})", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
            items(documents, key = { it.id }) { doc ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(doc.title, fontWeight = FontWeight.SemiBold)
                            Text("${doc.chunkCount} searchable sections${if (doc.tags.isBlank()) "" else " • ${doc.tags}"}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { KnowledgeBase.delete(context, doc.id); refresh++ }) { Text("Delete") }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
