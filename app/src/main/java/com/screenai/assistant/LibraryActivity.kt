package com.screenai.assistant

import android.os.Bundle
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.docs.Library
import com.screenai.assistant.knowledge.KnowledgeBase
import java.text.DateFormat
import java.util.Date

class LibraryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { LibraryScreen(onBack = { finish() }) } }
    }

    override fun onStop() {
        Speaker.stop()
        super.onStop()
    }
}

@Composable
private fun LibraryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(Library.load(ctx)) }
    var openId by remember { mutableStateOf<Long?>(null) }
    var query by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(Violet, VioletLight)))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("←", color = Color.White, fontSize = 22.sp) }
            Text("Library", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (items.isNotEmpty()) {
                TextButton(onClick = { Library.clear(ctx); items = emptyList() }) { Text("Clear all", color = Color.White) }
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { favoritesOnly = false }) { Text(if (!favoritesOnly) "● All" else "All") }
            TextButton(onClick = { favoritesOnly = true }) { Text(if (favoritesOnly) "★ Favorites" else "Favorites") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip
                val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(ctx).toString() else ""
                if (text.isBlank()) Toast.makeText(ctx, "Clipboard is empty", Toast.LENGTH_SHORT).show() else {
                    Library.add(ctx, "Clipboard", text)
                    items = Library.load(ctx)
                    Toast.makeText(ctx, "Clipboard saved to Library", Toast.LENGTH_SHORT).show()
                }
            }) { Text("＋ Clipboard") }
        }

        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Nothing here yet.\nAnswers you get from the bubble or the camera are kept on this phone only, so you can copy them or turn them into a PDF or Word file later.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp
                )
            }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                label = { Text("Search") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )
            val shown = items.filter { entry ->
                (!favoritesOnly || entry.favorite) && (query.isBlank() || entry.title.contains(query, ignoreCase = true) || entry.text.contains(query, ignoreCase = true) || entry.kind.contains(query, ignoreCase = true))
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (shown.isEmpty()) item {
                    Text("No matching entries. Save a clipboard item or remove the search/filter.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                items(shown, key = { it.id }) { e ->
                    val open = openId == e.id
                    Card(
                        Modifier.fillMaxWidth().clickable { openId = if (open) null else e.id },
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(e.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                TextButton(onClick = { Library.toggleFavorite(ctx, e.id); items = Library.load(ctx) }) { Text(if (e.favorite) "★" else "☆", fontSize = 20.sp) }
                            }
                            Text(
                                e.kind + "  ·  " + fmt.format(Date(e.time)),
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                Prompts.tidy(e.text),
                                fontSize = 14.sp, lineHeight = 20.sp,
                                maxLines = if (open) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (open) {
                                Spacer(Modifier.height(12.dp))
                                ResultActions(text = e.text)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = {
                                        try {
                                            KnowledgeBase.add(ctx, e.title, e.text, "#Library")
                                            Toast.makeText(ctx, "Saved to Personal Brain", Toast.LENGTH_SHORT).show()
                                        } catch (t: Throwable) { Toast.makeText(ctx, t.message ?: "Couldn't save", Toast.LENGTH_LONG).show() }
                                    }) { Text("Save to Brain") }
                                    Spacer(Modifier.weight(1f))
                                    TextButton(onClick = {
                                        Library.delete(ctx, e.id)
                                        items = Library.load(ctx)
                                        openId = null
                                    }) { Text("Delete", color = Color(0xFFD9534F)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
