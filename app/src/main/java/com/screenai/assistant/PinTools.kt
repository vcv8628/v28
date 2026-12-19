package com.screenai.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.knowledge.KnowledgeBase
import com.screenai.assistant.pin.Pinboard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Small JPEG used as the visual anchor of an object pin. */
internal fun anchorThumb(photo: ByteArray): ByteArray? {
    val bmp = BitmapFactory.decodeByteArray(photo, 0, photo.size) ?: return null
    val longest = maxOf(bmp.width, bmp.height)
    val scale = if (longest > 320) 320f / longest else 1f
    val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.JPEG, 72, out)
    return out.toByteArray()
}

/** Feature #9 tools shown under a camera photo in Look: pin a note to the object, or find the notes pinned to what the camera sees. */
@Composable
internal fun PinTools(photo: ByteArray?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var alsoBrain by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var matches by remember { mutableStateOf<List<Pinboard.Match>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    val speak = rememberVoiceInput { note = if (note.isBlank()) it else note.trimEnd() + " " + it }

    SectionCard("📌 Spatial pinboard") {
        if (photo == null) {
            Text("Take a photo of an object (a router, a fuse box, a bike lock) to pin a note to it.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@SectionCard
        }
        OutlinedTextField(
            value = title, onValueChange = { title = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Name (optional), e.g. Living-room router") }, shape = RoundedCornerShape(12.dp)
        )
        OutlinedTextField(
            value = note, onValueChange = { note = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("Note to pin (e.g. Wi-Fi password…)") }, minLines = 2, shape = RoundedCornerShape(12.dp),
            trailingIcon = { OutlinedButton(onClick = speak, shape = RoundedCornerShape(10.dp)) { Text("🎤") } }
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = alsoBrain, onCheckedChange = { alsoBrain = it })
            Text("Let Personal Brain recall this note", fontSize = 12.sp, modifier = Modifier.weight(1f))
        }
        Text("Notes are stored encrypted on this phone. If you let Brain recall it, a copy goes into the (unencrypted) Brain notes.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    busy = true
                    status = "Remembering what this looks like…"
                    scope.launch {
                        val thumb = withContext(Dispatchers.Default) { anchorThumb(photo) }
                        val desc = Pinboard.describeObject(ctx, photo)
                        busy = false
                        desc.onSuccess { label ->
                            val name = title.ifBlank { label.take(40) }
                            Pinboard.add(
                                ctx,
                                Pinboard.Pin(System.currentTimeMillis(), Pinboard.OBJECT, name, "", "", mutableListOf(), note.trim(), label, thumb)
                            )
                            if (alsoBrain && note.isNotBlank()) withContext(Dispatchers.IO) {
                                runCatching { KnowledgeBase.add(ctx, "Pin: $name", "$label. Note: ${note.trim()}", "pinboard") }
                            }
                            status = "Pinned ✓  \"$name\""
                            note = ""
                            title = ""
                        }.onFailure { status = it.friendly() }
                    }
                },
                enabled = !busy && note.isNotBlank(), modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
            ) { Text("📌 Pin note") }
            OutlinedButton(
                onClick = {
                    busy = true
                    status = "Looking for your pinned notes…"
                    scope.launch {
                        val pins = Pinboard.all(ctx)
                        val r = Pinboard.matchObjects(ctx, photo, pins)
                        busy = false
                        searched = true
                        r.onSuccess { matches = it; status = if (it.isEmpty()) "No pinned objects found in this photo." else "Found ${it.size} pinned note(s)." }
                            .onFailure { status = it.friendly() }
                    }
                },
                enabled = !busy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
            ) { Text("🔎 Find notes") }
        }
        status?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp)) }

        if (searched && matches.isNotEmpty()) {
            val bmp = remember(photo) { BitmapFactory.decodeByteArray(photo, 0, photo.size) }
            if (bmp != null) {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    val w = maxWidth
                    val h = w * (bmp.height.toFloat() / bmp.width.toFloat())
                    Box(Modifier.fillMaxWidth().height(h)) {
                        Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                        for (m in matches) {
                            Text(
                                (m.pin.title + "\n" + m.pin.note).trim(),
                                color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .offset(x = (w * m.x - 60.dp).coerceAtLeast(0.dp), y = (h * m.y - 20.dp).coerceAtLeast(0.dp))
                                    .widthIn(max = 130.dp)
                                    .background(Color(0xFFFFF176), RoundedCornerShape(6.dp))
                                    .padding(6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
