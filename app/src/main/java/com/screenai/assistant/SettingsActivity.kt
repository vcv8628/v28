package com.screenai.assistant

import android.os.Bundle
import android.app.Activity
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenAITheme { SettingsScreen(onBack = { finish() }) } }
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var hasKey by remember { mutableStateOf(Prefs.apiKey(context).isNotBlank()) }
    var keyInput by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(Prefs.model(context)) }
    var history by remember { mutableStateOf(Prefs.history(context)) }
    var autoSave by remember { mutableStateOf(Prefs.autoSavePhotos(context)) }
    var compilerUrl by remember { mutableStateOf(Prefs.compilerUrl(context)) }
    var compilerToken by remember { mutableStateOf(Prefs.compilerToken(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var themeId by remember { mutableStateOf(Prefs.themeId(context)) }
    var themeMode by remember { mutableStateOf(Prefs.themeMode(context)) }
    var glass by remember { mutableStateOf(Prefs.overlayGlass(context)) }
    var alpha by remember { mutableStateOf(Prefs.overlayAlpha(context)) }
    var idle by remember { mutableStateOf(Prefs.idleSeconds(context)) }
    var voiceLang by remember { mutableStateOf(Prefs.voiceLang(context)) }
    var agentMaxSteps by remember { mutableStateOf(Prefs.agentMaxSteps(context)) }
    var agentVolumeStop by remember { mutableStateOf(Prefs.agentVolumeStop(context)) }
    var googleWebClientId by remember { mutableStateOf(Prefs.googleWebClientId(context)) }
    var promptTitle by remember { mutableStateOf("") }
    var promptBody by remember { mutableStateOf("") }
    var promptVersion by remember { mutableStateOf(0) }
    val customPrompts = remember(promptVersion) { Prefs.customPromptTemplates(context) }

    var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val tabNames = listOf("General", "Permissions", "Local AI", "Floating UI", "Agents & Voice", "Advanced")
    val guide = rememberPermissionGuide()

    fun applyTheme() {
        Themes.load(context)
        (context as? Activity)?.recreate()
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader("Settings", onBack)
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            message?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                LaunchedEffect(it) {
                    kotlinx.coroutines.delay(3500)
                    message = null
                }
            }

            GrantAllBar(guide) { tab = 1 }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tabNames.forEachIndexed { i, n -> OptionChip(n, tab == i) { tab = i } }
            }
            if (tab == 1) PermissionChecklist(guide)
            if (tab == 0) {
                SectionCard("Gemini API key") {
                    Text(
                        if (hasKey) "A key is saved ✓" else "No key yet. Get one free at aistudio.google.com/apikey",
                        fontSize = 13.sp,
                        color = if (hasKey) Good else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (hasKey) "Replace key" else "API key") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(14.dp)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                val k = keyInput.trim()
                                if (k.isNotEmpty()) {
                                    Prefs.setApiKey(context, k)
                                    hasKey = Prefs.apiKey(context).isNotBlank()
                                    keyInput = ""
                                    message = "Key saved"
                                }
                            },
                            enabled = keyInput.isNotBlank(),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Save") }
                    }
                }

            }
            if (tab == 0) {
                SectionCard("Appearance") {
                    Text("Colour theme", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        for (p in Themes.all) {
                            val sel = p.id == themeId
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(Color(p.a), Color(p.b))))
                                    .border(if (sel) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    .clickable {
                                        themeId = p.id
                                        Prefs.setThemeId(context, p.id)
                                        applyTheme()
                                    }
                            )
                        }
                    }
                    Text("Mode", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((id, label) in listOf("auto" to "Auto", "light" to "Light", "dark" to "Dark")) {
                            OptionChip(label, themeMode == id) {
                                themeMode = id
                                Prefs.setThemeMode(context, id)
                                applyTheme()
                            }
                        }
                    }
                }

            }
            if (tab == 3) {
                SectionCard("Floating assistant") {
                    Text("Panel style", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OptionChip("Solid", !glass) { glass = false; Prefs.setOverlayGlass(context, false) }
                        OptionChip("Glass (see-through)", glass) { glass = true; Prefs.setOverlayGlass(context, true) }
                    }
                    if (glass) {
                        Spacer(Modifier.height(10.dp))
                        Text("Opacity: $alpha%", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(
                            value = alpha.toFloat(),
                            onValueChange = { alpha = it.toInt() },
                            onValueChangeFinished = { Prefs.setOverlayAlpha(context, alpha) },
                            valueRange = 35f..95f
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(84.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Brush.linearGradient(listOf(Color(0xFFFFB75E), Color(0xFFED8F03), Color(0xFF5B4BDB))))
                                .padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF1F1B2E).copy(alpha = alpha / 100f))
                                    .padding(12.dp)
                            ) { Text("Preview of a floating panel", color = Color.White, fontSize = 14.sp) }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Slide the button to the screen edge when idle", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((sec, label) in listOf(0 to "Never", 3 to "3 s", 5 to "5 s", 10 to "10 s")) {
                            OptionChip(label, idle == sec) { idle = sec; Prefs.setIdleSeconds(context, sec) }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = voiceLang,
                        onValueChange = { voiceLang = it; Prefs.setVoiceLang(context, it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Voice language (optional, e.g. en-IN, hi-IN)") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                }

            }
            if (tab == 0) {
                SectionCard("Custom prompt templates") {
                    Text("Create reusable prompts that appear in Chat and Assist.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = promptTitle, onValueChange = { promptTitle = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Template name") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(value = promptBody, onValueChange = { promptBody = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Prompt instructions") }, minLines = 3, shape = RoundedCornerShape(12.dp))
                    Button(onClick = {
                        Prefs.addCustomPromptTemplate(context, promptTitle, promptBody)
                        promptTitle = ""; promptBody = ""; promptVersion++
                        message = "Prompt template saved"
                    }, enabled = promptTitle.isNotBlank() && promptBody.isNotBlank(), modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Save prompt template") }
                    for ((title, body) in customPrompts) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(title, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text(body, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            }
                            TextButton(onClick = { Prefs.removeCustomPromptTemplate(context, title, body); promptVersion++ }) { Text("Remove") }
                        }
                    }
                }

            }
            if (tab == 4) {
                SectionCard("Autonomous agent") {
                    Text("Maximum steps: $agentMaxSteps", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Choose how many actions Gemini may take in one run. You can stop or pause the agent at any time.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Slider(
                        value = agentMaxSteps.toFloat(),
                        onValueChange = { agentMaxSteps = it.toInt().coerceIn(10, 50) },
                        onValueChangeFinished = { Prefs.setAgentMaxSteps(context, agentMaxSteps) },
                        valueRange = 10f..50f,
                        steps = 39
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("10 steps", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("50 steps", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = { Prefs.setAgentMaxSteps(context, agentMaxSteps); message = "Agent limit saved" }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Save agent limit") }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Volume Down emergency stop", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("Press Volume Down while the agent is running to stop it immediately.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = agentVolumeStop, onCheckedChange = { agentVolumeStop = it; Prefs.setAgentVolumeStop(context, it) })
                    }
                }

            }
            if (tab == 0) {
                SectionCard("AI model") {
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Gemini model") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Row {
                        TextButton(onClick = { model = Prefs.DEFAULT_MODEL }) { Text("Reset") }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = {
                            Prefs.setModel(context, model.trim())
                            model = Prefs.model(context)
                            message = "Model saved"
                        }, shape = RoundedCornerShape(12.dp)) { Text("Save") }
                    }
                }

            }
            if (tab == 4) {
                SectionHeader("Scheduler", "Unattended 7-step lifecycle")
                SectionCard("XOS 14 shortcuts") {
                    Text("Quick links to the Android and Transsion screens that decide whether alarms and the agent can run in the background.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TonalButton("Battery / auto-start", onClick = { openPowerSettings(context) }, color = Cyber.Amber)
                        TonalButton("App info", onClick = { openAppSettings(context) })
                        TonalButton("Accessibility", onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
                    }
                }
                androidx.compose.runtime.key(com.screenai.assistant.sched.ScheduledAgentManager.changed.collectAsState().value) { ScheduledAgentCard() }
            }
            if (tab == 3) {
                SectionHeader("Floating assistant", "Edge spine, command deck and bubble")
                FloatingStudioCard()
            }
            if (tab == 2) {
                StorageCard()
            }
            if (tab == 2) {
                SectionHeader("Brains", "Local models and voice")
                LocalModelsCard()
            }
            if (tab == 4) {
                HandsFreeCard()

            }
            if (tab == 5) {
                SectionCard("Camera storage") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Save every photo to gallery", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text("Copies each Look photo into Pictures/ProtoAI. You can also save manually from the result screen.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = autoSave, onCheckedChange = { autoSave = it; Prefs.setAutoSavePhotos(context, it) })
                    }
                }

                val gv by com.screenai.assistant.google.GoogleAuth.changed.collectAsState()
                val gEmail = remember(gv) { com.screenai.assistant.google.GoogleAuth.email(context) }
                SectionCard("Google account (send email directly)") {
                    Text(
                        if (gEmail.isEmpty()) "Not connected. Without it, Assist opens your Gmail app and you tap Send."
                        else "Connected: $gEmail. Assist can send email for you, with attachments.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { com.screenai.assistant.google.GoogleAuth.connect(context) }, shape = RoundedCornerShape(12.dp)) {
                            Text(if (gEmail.isEmpty()) "Connect Google" else "Reconnect")
                        }
                        if (gEmail.isNotEmpty()) OutlinedButton(onClick = { com.screenai.assistant.google.GoogleAuth.disconnect(context) }, shape = RoundedCornerShape(12.dp)) { Text("Disconnect") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "To fix UNREGISTERED_ON_API_CONSOLE or DEVELOPER_ERROR, enable the Gmail API, configure the OAuth consent screen, add your account as a test user, and register an OAuth client of type Android with this exact package and signing certificate:",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Package: ${context.packageName}\nSHA-1: ${com.screenai.assistant.google.GoogleAuth.signingSha1(context)}",
                        fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = googleWebClientId,
                        onValueChange = { googleWebClientId = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Optional Web OAuth Client ID") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Text(
                        "This is only used when requesting a server authorization code. It cannot replace the Android OAuth client above, and an Android client ID should not be pasted here.",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = {
                        Prefs.setGoogleWebClientId(context, googleWebClientId)
                        message = "OAuth client setting saved. Reconnect Google to apply it."
                    }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Save OAuth client ID") }
                }

                SectionCard("Privacy") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Keep answer history", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text("Stored only on this phone (Library).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = history, onCheckedChange = { history = it; Prefs.setHistory(context, it) })
                    }
                }

                SectionCard("Online compiler (advanced)") {
                    Text(
                        "C and Python run on a public online compiler (Judge0). The code you run is sent there, so don't paste secrets. " +
                            "HTML runs on your phone.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = compilerUrl,
                        onValueChange = { compilerUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Server address") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = compilerToken,
                        onValueChange = { compilerToken = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Access token (only if your server needs one)") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Row {
                        TextButton(onClick = { compilerUrl = Prefs.DEFAULT_COMPILER; compilerToken = "" }) { Text("Reset") }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = {
                            Prefs.setCompilerUrl(context, compilerUrl)
                            Prefs.setCompilerToken(context, compilerToken)
                            message = "Compiler settings saved"
                        }, shape = RoundedCornerShape(12.dp)) { Text("Save") }
                    }
                }

                SectionCard("Help") {
                    Text(
                        "• Floating button missing: turn on \"Display over other apps\" for this app.\n" +
                            "• Xiaomi, Oppo, Vivo, Samsung: also allow \"Display pop-up windows\" and set battery to \"No restrictions\".\n" +
                            "• Model errors: keep the model as gemini-3.5-flash-lite, or check the name in AI Studio.\n" +
                            "• Files you save go to Downloads/ScreenAI.",
                        fontSize = 13.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { openAppSettings(context) }, shape = RoundedCornerShape(12.dp)) { Text("Open app settings") }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
