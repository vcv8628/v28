package com.screenai.assistant

import com.screenai.assistant.ai.AiRouter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.knowledge.KnowledgeBase
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.docs.LastFile
import com.screenai.assistant.google.GmailApi
import com.screenai.assistant.google.GoogleAuth
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * "Do it for me": describe a small task, AI turns it into phone actions (email with a file, alarm, timer, calendar event,
 * text, call, map, web). Every action opens the matching app and waits for your tap, so nothing is sent without you.
 */
class AssistActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { AssistScreen(onBack = { finish() }) } }
    }
}

private class PlannedAction(val type: String, val json: JSONObject) {
    val icon: String
        get() = when (type) {
            "email" -> "✉️"; "alarm" -> "⏰"; "timer" -> "⏳"; "event" -> "📅"; "sms" -> "💬"
            "call" -> "📞"; "web" -> "🌐"; "maps" -> "📍"; "agent" -> "🤖"; else -> "📝"
        }

    val title: String
        get() = when (type) {
            "email" -> "Email " + json.optString("to").ifBlank { "(choose recipient)" }
            "alarm" -> "Alarm %02d:%02d".format(json.optInt("hour"), json.optInt("minute"))
            "timer" -> "Timer " + (json.optInt("seconds") / 60) + " min " + (json.optInt("seconds") % 60) + " s"
            "event" -> "Calendar: " + json.optString("title")
            "sms" -> "Text " + json.optString("to").ifBlank { "(choose contact)" }
            "call" -> "Call " + json.optString("to")
            "web" -> "Open " + json.optString("url")
            "maps" -> "Map: " + json.optString("query")
            "agent" -> "Control an app"
            else -> "Share a note"
        }

    val detail: String
        get() = when (type) {
            "email" -> json.optString("subject") + "\n" + json.optString("body")
            "sms" -> json.optString("body")
            "event" -> json.optString("start") + "  →  " + json.optString("end") + "\n" + json.optString("location")
            "alarm", "timer" -> json.optString("label")
            "note" -> json.optString("text")
            "agent" -> json.optString("goal")
            else -> ""
        }.trim()
}

private val QUICK = listOf(
    "Remind me in 30 minutes to take my laundry out",
    "Set an alarm for 6:30 tomorrow morning",
    "Add a meeting with the team tomorrow at 4 pm for one hour",
    "Email the attached file to my teacher and say it is my assignment",
    "Set a 10 minute timer for tea",
    "Show cafes near me on the map"
)

private val HELPERS = listOf(
    "🗓 Plan my day" to "Help me plan my day. Ask me what I need to do, then make a simple schedule.",
    "✍️ Polish my message" to "I'll paste a message. Make it clear, polite and short, and give two versions.",
    "🧾 Explain a bill or contract" to "I'll attach or paste a bill or contract. Explain it simply and list anything I should double check.",
    "🛒 Make a list" to "Make a shopping or packing list for this: ",
    "🍳 Meal ideas" to "Suggest three quick meals I can cook with what I have. Ask me the ingredients first.",
    "📚 Quiz me" to "Quiz me on a topic, one question at a time. Ask what topic I want."
)

@Composable
private fun AssistScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf("") }
    var fileUri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf<String?>(null) }
    var fileMime by remember { mutableStateOf("*/*") }
    var summary by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val actions = remember { mutableStateListOf<PlannedAction>() }
    val gv by com.screenai.assistant.google.GoogleAuth.changed.collectAsState()
    val gmail = remember(gv) { GoogleAuth.connected(ctx) }
    var autoSend by remember { mutableStateOf(Prefs.getText(ctx, "assist_auto_send", "0") == "1") }
    var useKnowledge by remember { mutableStateOf(Prefs.useMyKnowledge(ctx)) }
    var routineTick by remember { mutableStateOf(0) }
    val routines = remember(routineTick) { loadRoutines(ctx) }
    var routineName by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf<String?>(null) }

    fun sendEmailNow(a: PlannedAction) {
        val to = a.json.optString("to")
        if (!to.contains("@")) { Toast.makeText(ctx, "Add the recipient's email in the task first.", Toast.LENGTH_LONG).show(); return }
        sending = "Sending to $to…"
        scope.launch {
            val token = GoogleAuth.token(ctx)
            if (token == null) { sending = "Google sign-in is needed. Connect it in Settings."; return@launch }
            val att = if (a.json.optBoolean("attach")) withContext(Dispatchers.IO) { readAttachment(ctx, fileUri) } else null
            GmailApi.send(token, to, a.json.optString("subject"), a.json.optString("body"), att)
                .onSuccess { sending = "Email sent to $to ✓" }
                .onFailure { sending = "Couldn't send: ${it.message}" }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            fileUri = uri
            fileMime = ctx.contentResolver.getType(uri) ?: "*/*"
            fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        }
    }
    val speak = rememberVoiceInput { request = if (request.isBlank()) it else request.trimEnd() + " " + it }

    fun plan() {
        val key = AiRouter.keyOrLocal(ctx)
        if (key.isBlank()) { error = "Add your Gemini key in Settings first."; return }
        if (request.isBlank() || busy) return
        busy = true; error = null; summary = null; actions.clear()
        scope.launch {
            val now = LocalDateTime.now().toString()
            val retrieved = if (useKnowledge) withContext(Dispatchers.IO) { KnowledgeBase.retrieve(ctx, request) } else ""
            val sys = Prompts.withPersonalKnowledge(
                Prompts.assistPlan(now, ZoneId.systemDefault().id, fileUri != null || LastFile.saved != null),
                Prefs.personalProfile(ctx), retrieved
            )
            val offline = AiRouter.willUseLocal(ctx, AiRouter.Origin.GENERAL)
            val screenText = if (offline) com.screenai.assistant.control.ScreenContextCache.get() else ""
            val r = AiRouter.client(ctx, AiRouter.Origin.GENERAL).generate(
                prompt = request,
                system = sys,
                maxOutputTokens = 2048,
                localSystem = Prompts.assistPlanLocal(now, ZoneId.systemDefault().id, fileUri != null || LastFile.saved != null),
                localPrompt = if (screenText.isBlank()) request else "Request: $request\n\nScreen I was looking at:\n$screenText",
                localMaxTokens = 400,
                localTemp = 0.2f,
                jsonReply = true
            )
            busy = false
            r.onSuccess { raw ->
                try {
                    val clean = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    val o = JSONObject(clean)
                    summary = o.optString("summary")
                    val arr = o.optJSONArray("actions")
                    if (arr != null) for (i in 0 until arr.length()) {
                        val a = arr.getJSONObject(i)
                        actions.add(PlannedAction(a.optString("type"), a))
                    }
                    if (actions.isEmpty() && summary.isNullOrBlank()) error = "I couldn't turn that into an action. Try rephrasing."
                    if (autoSend && GoogleAuth.connected(ctx)) {
                        actions.filter { it.type == "email" && it.json.optString("to").contains("@") && (!it.json.optBoolean("attach") || fileUri != null || LastFile.saved != null) }
                            .forEach { sendEmailNow(it) }
                    }
                } catch (e: Exception) {
                    error = "I couldn't understand the plan. Try rephrasing."
                }
            }.onFailure { error = it.friendly() }
        }
    }

    fun doIt(a: PlannedAction) {
        try {
            perform(ctx, a, fileUri, fileMime)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, "No app on this phone can do that.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Couldn't do that: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Assist", onBack) {
            TextButton(onClick = { ctx.startActivity(Intent(ctx, KnowledgeActivity::class.java)) }) { Text("🧠", fontSize = 19.sp) }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard("Do it for me") {
                Text(
                    "Say or type a small task. I'll prepare it and open the right app. You tap Send / Save, so nothing happens without you.",
                    fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = request, onValueChange = { request = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("What should I do?") }, minLines = 2,
                    trailingIcon = { TextButton(onClick = speak) { Text("🎤") } },
                    shape = RoundedCornerShape(14.dp)
                )
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, shape = RoundedCornerShape(12.dp)) { Text("📎 Attach file") }
                    Text(
                        fileName ?: (LastFile.saved?.let { "Last created: " + it.where.substringAfterLast('/') } ?: "No file"),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 1
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Use My Knowledge", modifier = Modifier.weight(1f), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.material3.Switch(checked = useKnowledge, onCheckedChange = { useKnowledge = it; Prefs.setUseMyKnowledge(ctx, it) })
                }
                Button(onClick = { plan() }, enabled = request.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)) {
                    Text(if (busy) "Thinking…" else "Prepare")
                }
                if (gmail) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Send emails automatically", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Only when I typed the recipient's address. Otherwise it waits for your tap.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.Switch(checked = autoSend, onCheckedChange = { autoSend = it; Prefs.putText(ctx, "assist_auto_send", if (it) "1" else "0") })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (q in QUICK) OptionChip(q.take(28) + "…", false) { request = q }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, prompt) in HELPERS) OptionChip(label.take(22), false) { request = prompt }
                    for ((label, prompt) in Prefs.customPromptTemplates(ctx)) OptionChip(label.take(22), false) { request = prompt }
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            summary?.takeIf { it.isNotBlank() }?.let { text ->
                Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { Speaker.speak(ctx, text) }) { Text("🔊 Read aloud") }
                    TextButton(onClick = { Speaker.stop() }) { Text("Stop") }
                }
            }

            for (a in actions) {
                SectionCard(null) {
                    Text(a.icon + "  " + a.title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    if (a.detail.isNotEmpty()) Text(a.detail, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (a.type == "email" && a.json.optBoolean("attach") && fileUri == null && LastFile.saved == null)
                        Text("No file attached. Attach one above and tap Prepare again.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    if (a.type == "email" && gmail && a.json.optString("to").contains("@")) {
                        Button(onClick = { sendEmailNow(a) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)) { Text("📤 Send now with Gmail") }
                        OutlinedButton(onClick = { doIt(a) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Open in my email app instead") }
                    } else {
                        Button(onClick = { doIt(a) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)) { Text(if (a.type == "agent") "🤖 Start" else "Do it") }
                    }
                }
            }

            sending?.let { Text(it, fontSize = 13.sp, fontWeight = FontWeight.Medium) }

            if (actions.isNotEmpty()) {
                SectionCard("Save as a routine") {
                    OutlinedTextField(value = routineName, onValueChange = { routineName = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Routine name, e.g. Good night") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                    Button(
                        onClick = {
                            if (routineName.isNotBlank()) {
                                val arr = JSONArray(); actions.forEach { arr.put(it.json) }
                                saveRoutine(ctx, routineName.trim(), arr.toString())
                                routineName = ""; routineTick++
                            }
                        },
                        enabled = routineName.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)
                    ) { Text("Save") }
                }
            }

            if (routines.isNotEmpty()) {
                SectionCard("Your routines") {
                    for ((name, json) in routines) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("⚡ $name", fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                actions.clear(); summary = "Routine: $name"; error = null
                                try {
                                    val arr = JSONArray(json)
                                    for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); actions.add(PlannedAction(o.optString("type"), o)) }
                                } catch (_: Exception) { error = "That routine is damaged." }
                            }) { Text("Load") }
                            TextButton(onClick = { deleteRoutine(ctx, name); routineTick++ }) { Text("Delete") }
                        }
                    }
                }
            }

            SectionCard("Daily helpers") {
                Text("Opens Chat with a ready prompt.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                for ((label, prompt) in HELPERS) {
                    Text(
                        label, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable {
                            ctx.startActivity(
                                Intent(ctx, ChatActivity::class.java).setAction(Intent.ACTION_SEND)
                                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, prompt)
                            )
                        }.padding(vertical = 10.dp)
                    )
                }
            }
            Text(
                "Email and text go through your own Gmail / Messages app, using whichever Google account is signed in there.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun perform(ctx: Context, a: PlannedAction, picked: Uri?, pickedMime: String) {
    val j = a.json
    fun go(i: Intent) = ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    when (a.type) {
        "email" -> {
            val to = j.optString("to")
            val attach = j.optBoolean("attach")
            val uri: Uri?
            val mime: String
            if (attach && picked != null) { uri = picked; mime = pickedMime }
            else if (attach && LastFile.saved != null) { uri = LastFile.saved!!.uri; mime = LastFile.saved!!.mime }
            else { uri = null; mime = "message/rfc822" }
            val i = Intent(if (uri != null) Intent.ACTION_SEND else Intent.ACTION_SENDTO)
            if (uri != null) {
                i.type = mime
                i.putExtra(Intent.EXTRA_STREAM, uri)
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                i.data = Uri.parse("mailto:")
            }
            if (to.isNotBlank()) i.putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            i.putExtra(Intent.EXTRA_SUBJECT, j.optString("subject"))
            i.putExtra(Intent.EXTRA_TEXT, j.optString("body"))
            go(if (uri != null) Intent.createChooser(i, "Send with…") else i)
        }
        "alarm" -> go(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, j.optInt("hour"))
                .putExtra(AlarmClock.EXTRA_MINUTES, j.optInt("minute"))
                .putExtra(AlarmClock.EXTRA_MESSAGE, j.optString("label"))
        )
        "timer" -> go(
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, j.optInt("seconds").coerceIn(1, 86399))
                .putExtra(AlarmClock.EXTRA_MESSAGE, j.optString("label"))
        )
        "event" -> {
            val zone = ZoneId.systemDefault()
            val start = LocalDateTime.parse(j.optString("start")).atZone(zone).toInstant().toEpochMilli()
            val end = j.optString("end").takeIf { it.isNotBlank() }
                ?.let { LocalDateTime.parse(it).atZone(zone).toInstant().toEpochMilli() } ?: (start + 3_600_000)
            go(
                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, j.optString("title"))
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, j.optString("location"))
                    .putExtra(CalendarContract.Events.DESCRIPTION, j.optString("notes"))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            )
        }
        "sms" -> go(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(j.optString("to")))).putExtra("sms_body", j.optString("body")))
        "call" -> go(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(j.optString("to")))))
        "web" -> {
            val u = j.optString("url")
            if (u.startsWith("https://") || u.startsWith("http://")) go(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
            else Toast.makeText(ctx, "That link doesn't look valid.", Toast.LENGTH_SHORT).show()
        }
        "maps" -> go(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(j.optString("query")))))
        "agent" -> com.screenai.assistant.control.ControlService.start(ctx, j.optString("goal"))
        else -> go(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, j.optString("text")), "Share note"))
    }
}

private fun loadRoutines(ctx: Context): List<Pair<String, String>> {
    return try {
        val o = JSONObject(Prefs.getText(ctx, "routines", "{}"))
        o.keys().asSequence().map { it to o.getString(it) }.toList()
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveRoutine(ctx: Context, name: String, json: String) {
    val o = try { JSONObject(Prefs.getText(ctx, "routines", "{}")) } catch (_: Exception) { JSONObject() }
    o.put(name, json)
    Prefs.putText(ctx, "routines", o.toString())
}

private fun deleteRoutine(ctx: Context, name: String) {
    val o = try { JSONObject(Prefs.getText(ctx, "routines", "{}")) } catch (_: Exception) { JSONObject() }
    o.remove(name)
    Prefs.putText(ctx, "routines", o.toString())
}

/** Reads the picked file (or the last file ProtoAI created) for emailing. */
private fun readAttachment(ctx: Context, picked: Uri?): GmailApi.Attachment? {
    val uri = picked ?: LastFile.saved?.uri ?: return null
    val mime = if (picked != null) (ctx.contentResolver.getType(picked) ?: "application/octet-stream") else (LastFile.saved?.mime ?: "application/octet-stream")
    var name = "attachment"
    try {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
    } catch (_: Exception) {
    }
    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    return GmailApi.Attachment(name, mime, bytes)
}
