package com.screenai.assistant

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.pin.Pinboard

/** Feature #9: your pinned checklists (shown over a specific app) and object notes (found again through the camera). */
class PinboardActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { PinboardScreen(onBack = { finish() }) } }
    }
}

private fun resolvePackage(ctx: android.content.Context, name: String): Pair<String, String>? {
    val pm = ctx.packageManager
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val hit = pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.second.contains(name, ignoreCase = true) }
        .minByOrNull { Math.abs(it.second.length - name.length) }
    return hit
}

private fun appLabel(ctx: android.content.Context, pkg: String): String = try {
    ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
} catch (e: Exception) {
    pkg
}

@Composable
private fun PinboardScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var version by remember { mutableStateOf(0) }
    val pins = remember(version) { Pinboard.all(ctx) }
    val lastApp by ControlService.lastExternalPkg.collectAsState()
    var appName by remember { mutableStateOf("") }
    var items by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Pinboard", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("📌 Pin a checklist to an app") {
                Text(
                    "The checklist floats over that app, and only while that app is on screen. Needs the floating bubble and phone control to be on.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(value = title, onValueChange = { title = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("Title") }, shape = RoundedCornerShape(12.dp))
                OutlinedTextField(value = appName, onValueChange = { appName = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("App name (e.g. Chrome)") }, shape = RoundedCornerShape(12.dp))
                if (lastApp.isNotBlank()) {
                    TextButton(onClick = { appName = appLabel(ctx, lastApp) }) { Text("Use the last app I was in: ${appLabel(ctx, lastApp)}") }
                }
                OutlinedTextField(value = keyword, onValueChange = { keyword = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Only when the screen shows… (optional)") }, shape = RoundedCornerShape(12.dp))
                OutlinedTextField(value = items, onValueChange = { items = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 3, label = { Text("Checklist items, one per line") }, shape = RoundedCornerShape(12.dp))
                Button(
                    onClick = {
                        val hit = resolvePackage(ctx, appName.trim())
                        val list = Pinboard.parseItems(items)
                        if (hit == null) note = "I couldn't find an app called \"${appName.trim()}\"."
                        else if (list.isEmpty()) note = "Add at least one checklist item."
                        else {
                            Pinboard.add(ctx, Pinboard.Pin(System.currentTimeMillis(), Pinboard.SCREEN, title.ifBlank { "Checklist" }, hit.first, keyword.trim(), list, "", "", null))
                            title = ""; items = ""; keyword = ""; appName = ""
                            note = "Pinned to ${hit.second} ✓"
                            version++
                        }
                    },
                    enabled = appName.isNotBlank() && items.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)
                ) { Text("Pin it") }
                note?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp)) }
            }

            if (pins.isEmpty()) {
                Text("Nothing pinned yet. Object notes are added from Look (camera) after you take a photo.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (p in pins) {
                SectionCard((if (p.kind == Pinboard.SCREEN) "📋 " else "📷 ") + p.title) {
                    if (p.kind == Pinboard.SCREEN) {
                        Text("Shows over: ${appLabel(ctx, p.pkg)}" + (if (p.keyword.isNotBlank()) "  ·  when \"${p.keyword}\" is on screen" else ""), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        p.items.forEachIndexed { idx, item ->
                            var done by remember(p.id, idx, version) { mutableStateOf(item.done) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = done, onCheckedChange = { done = it; Pinboard.setDone(ctx, p.id, idx, it) })
                                Text(item.text, fontSize = 14.sp)
                            }
                        }
                        OutlinedButton(onClick = { Pinboard.clearChecks(ctx, p.id); version++ }, modifier = Modifier.padding(top = 4.dp), shape = RoundedCornerShape(12.dp)) { Text("Untick all") }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            p.thumb?.let { b ->
                                val bmp = remember(p.id) { BitmapFactory.decodeByteArray(b, 0, b.size) }
                                if (bmp != null) Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)))
                            }
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(p.note, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                Text(p.label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    TextButton(onClick = { Pinboard.delete(ctx, p.id); version++ }) { Text("✕ Delete pin") }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
