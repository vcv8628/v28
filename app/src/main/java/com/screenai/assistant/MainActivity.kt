package com.screenai.assistant

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.screenai.assistant.overlay.FloatingService

internal val Violet: Color get() = Themes.accent(Themes.current.a)
internal val VioletLight: Color get() = Themes.accent(Themes.current.b)
internal val Good = Color(0xFF2FBF71)

@Composable
internal fun ScreenAITheme(content: @Composable () -> Unit) {
    // Light / Dark / Auto from Settings: Auto follows the phone's dark mode
    val light = Themes.resolveLight(androidx.compose.foundation.isSystemInDarkTheme())
    Themes.isLight = light
    val scheme = if (light) lightScheme(Violet, VioletLight) else darkScheme(Violet, VioletLight)
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.SideEffect {
            try {
                val w = (view.context as? android.app.Activity)?.window
                if (w != null) {
                    w.statusBarColor = scheme.background.toArgb()
                    w.navigationBarColor = scheme.background.toArgb()
                    val c = androidx.core.view.WindowCompat.getInsetsController(w, view)
                    c.isAppearanceLightStatusBars = light
                    c.isAppearanceLightNavigationBars = light
                }
            } catch (t: Throwable) {
                // cosmetic only
            }
        }
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

class MainActivity : ComponentActivity() {
    private var shownTheme = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shownTheme = Themes.version
        when (intent?.getStringExtra("shortcut_target")) {
            "agent_voice" -> {
                startActivity(Intent(this, VoiceActivity::class.java).putExtra(VoiceActivity.EXTRA_PURPOSE, "agent"))
                finish()
                return
            }
            "knowledge" -> {
                startActivity(Intent(this, KnowledgeActivity::class.java))
                finish()
                return
            }
            "assist" -> {
                startActivity(Intent(this, AssistActivity::class.java))
                finish()
                return
            }
        }
        setContent { ScreenAITheme { HomeScreen() } }
    }

    override fun onResume() {
        super.onResume()
        if (shownTheme != Themes.version) recreate()
    }
}

internal fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun openOverlaySettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
    try {
        context.startActivity(intent)
    } catch (e: Exception) {
        openAppSettings(context)
    }
}

internal fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    try {
        context.startActivity(intent)
    } catch (e: Exception) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

internal fun notificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@Composable
private fun HomeScreen() {
    val context = LocalContext.current
    val running by FloatingService.running.collectAsState()
    val accOn by com.screenai.assistant.control.ControlService.enabled.collectAsState()

    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var notifOk by remember { mutableStateOf(notificationsGranted(context)) }
    var crash by remember { mutableStateOf(CrashLogger.read(context)) }
    var hasKey by remember { mutableStateOf(Prefs.apiKey(context).isNotBlank()) }
    var keyInput by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var readinessOpen by remember { mutableStateOf(false) }
    var freeRam by remember { mutableStateOf(com.screenai.assistant.local.LocalEngine.gb(com.screenai.assistant.local.LocalEngine.availMemBytes(context))) }
    var brain by remember { mutableStateOf(brainLabel(context)) }
    var alarmsOk by remember { mutableStateOf(com.screenai.assistant.sched.ScheduledAgentManager.canScheduleExact(context)) }
    var credOk by remember { mutableStateOf(com.screenai.assistant.security.PinStore.hasPin(context)) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayOk = Settings.canDrawOverlays(context)
                notifOk = notificationsGranted(context)
                hasKey = Prefs.apiKey(context).isNotBlank()
                alarmsOk = com.screenai.assistant.sched.ScheduledAgentManager.canScheduleExact(context)
                credOk = com.screenai.assistant.security.PinStore.hasPin(context)
                brain = brainLabel(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // live free-RAM badge
    LaunchedEffect(Unit) {
        while (true) {
            freeRam = com.screenai.assistant.local.LocalEngine.gb(com.screenai.assistant.local.LocalEngine.availMemBytes(context))
            brain = brainLabel(context)
            kotlinx.coroutines.delay(3000)
        }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifOk = notificationsGranted(context)
    }

    val ready = overlayOk && hasKey
    fun open(c: Class<*>) = context.startActivity(Intent(context, c))

    Column(
        Modifier
            .fillMaxSize()
            .background(Cyber.Obsidian)
            .verticalScroll(rememberScrollState())
    ) {
        // ------------------------------------------------------------------ top status bar
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(if (Themes.isLight) Color(0xFFD9F3F8) else Color(0xFF0F2B33), Cyber.Obsidian)))
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✦", fontSize = 26.sp, color = Cyber.Cyan)
                Spacer(Modifier.width(8.dp))
                Text("ProtoAI", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Cyber.TextHi, modifier = Modifier.weight(1f))
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (accOn && overlayOk) Cyber.Emerald else if (accOn || overlayOk) Cyber.Amber else Cyber.Crimson))
            }
            Spacer(Modifier.height(4.dp))
            Text("Solve, scan, write and control your phone with AI.", fontSize = 13.sp, color = Cyber.TextLo)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(brain, if (brain.startsWith("Cloud")) Cyber.Cyan else Cyber.Emerald)
                StatusChip("$freeRam Free", Cyber.Amber)
                StatusChip(if (accOn) "Control on" else "Control off", if (accOn) Cyber.Emerald else Cyber.Crimson)
                StatusChip(if (running) "Floating button on" else "Floating button off", if (running) Cyber.Emerald else Cyber.TextLo)
            }
        }

        Column(
            Modifier.padding(16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            crash?.let { report ->
                SectionCard("Last crash report", tint = Cyber.Crimson) {
                    Text("The app hit an error last time. Copy this and send it to get a fix.", fontSize = 13.sp, color = Cyber.TextHi)
                    Spacer(Modifier.height(8.dp))
                    Text(report.take(900), fontSize = 11.sp, color = Cyber.TextLo)
                    Row {
                        TextButton(onClick = { copyText(context, "Crash", report); message = "Crash report copied" }) { Text("Copy") }
                        TextButton(onClick = { CrashLogger.clear(context); crash = null }) { Text("Clear") }
                    }
                }
            }

            // ---------------------------------------------------- setup / start
            if (!ready) {
                SectionCard("Finish setup") {
                    if (!hasKey) {
                        Text("1.  Gemini API key", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Free from aistudio.google.com/apikey", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = keyInput,
                            onValueChange = { keyInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Paste key") },
                            singleLine = true,
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            shape = RoundedCornerShape(14.dp)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                            Spacer(Modifier.weight(1f))
                            PrimaryButton("Save", onClick = {
                                val k = keyInput.trim()
                                if (k.isNotEmpty()) {
                                    Prefs.setApiKey(context, k)
                                    hasKey = Prefs.apiKey(context).isNotBlank()
                                    keyInput = ""
                                    message = "Key saved"
                                }
                            }, enabled = keyInput.isNotBlank())
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (!overlayOk) {
                        Text("${if (hasKey) "1" else "2"}.  Display over other apps", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Lets the ✦ button float above other apps.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        PrimaryButton("Allow", onClick = { openOverlaySettings(context) })
                    }
                }
            }

            PrimaryButton(
                if (running) "Turn off floating button" else "Turn on floating button",
                onClick = {
                    if (running) {
                        FloatingService.stop(context)
                    } else if (!overlayOk) {
                        message = "Allow \"Display over other apps\" first"
                        openOverlaySettings(context)
                    } else {
                        if (!hasKey) message = "No API key yet. The button will ask you to add one."
                        FloatingService.start(context)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                color = if (running) Cyber.Crimson else Cyber.Cyan
            )

            message?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                LaunchedEffect(it) {
                    kotlinx.coroutines.delay(4000)
                    message = null
                }
            }

            // ------------------------------------------------------------ hero quick-launch grid
            SectionHeader("Quick launch")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroTile("🤖", "Agent Control", "Operate other apps", Modifier.weight(1f)) { open(AgentActivity::class.java) }
                HeroTile("💬", "AI Chat", "Voice, files, follow-ups", Modifier.weight(1f)) { open(ChatActivity::class.java) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroTile("📷", "Live Vision", "Camera and multi-page scan", Modifier.weight(1f)) { open(LookActivity::class.java) }
                HeroTile("💻", "Code Lab", "Run C, Python, HTML", Modifier.weight(1f)) { open(CodeLabActivity::class.java) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroTile("🧠", "Knowledge & Pinboard", "Notes that follow apps", Modifier.weight(1f)) { open(KnowledgeActivity::class.java) }
                HeroTile("⏪", "Timeline Logs", "Rewind what you saw", Modifier.weight(1f)) { open(TimelineActivity::class.java) }
            }

            // ------------------------------------------------------------ XOS 14 readiness (collapsible)
            val items: List<Triple<String, Boolean, () -> Unit>> = listOf(
                Triple("Accessibility (agent control)", accOn, { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }),
                Triple("Display over other apps", overlayOk, { openOverlaySettings(context) }),
                Triple("Exact alarms (scheduler)", alarmsOk, { context.startActivity(com.screenai.assistant.sched.ScheduledAgentManager.exactAlarmSettingsIntent(context)) }),
                Triple("Lock PIN / password saved", credOk, { open(SettingsActivity::class.java) })
            )
            val okCount = items.count { it.second }
            Column(Modifier.fillMaxWidth().glassCard()) {
                Row(
                    Modifier.fillMaxWidth().clickable { readinessOpen = !readinessOpen }.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("XOS 14 readiness", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Cyber.TextHi)
                        Text("$okCount of ${items.size} checks passed", fontSize = 12.sp, color = Cyber.TextLo)
                    }
                    StatusChip(if (okCount == items.size) "READY" else "NEEDS ATTENTION", if (okCount == items.size) Cyber.Emerald else Cyber.Amber)
                    Text(if (readinessOpen) "  ▴" else "  ▾", color = Cyber.TextLo, fontSize = 16.sp)
                }
                if (readinessOpen) {
                    Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((label, ok, fix) in items) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(9.dp).clip(CircleShape).background(if (ok) Cyber.Emerald else Cyber.Crimson))
                                Spacer(Modifier.width(10.dp))
                                Text(label, fontSize = 13.5.sp, color = Cyber.TextHi, modifier = Modifier.weight(1f))
                                if (!ok) TonalButton("Fix", onClick = fix)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).clip(CircleShape).background(Cyber.Amber))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Power Marathon / Phone Master auto-start", fontSize = 13.5.sp, color = Cyber.TextHi)
                                Text("Android can't tell me this one. Allow ProtoAI to auto-start and run in the background so alarms fire.", fontSize = 11.sp, color = Cyber.TextLo)
                            }
                            TonalButton("Open", onClick = { openPowerSettings(context) }, color = Cyber.Amber)
                        }
                        if (Build.VERSION.SDK_INT >= 33 && !notifOk) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(9.dp).clip(CircleShape).background(Cyber.Crimson))
                                Spacer(Modifier.width(10.dp))
                                Text("Notifications", fontSize = 13.5.sp, color = Cyber.TextHi, modifier = Modifier.weight(1f))
                                TonalButton("Fix", onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) })
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------------------ more tools
            SectionHeader("More tools")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroTile("📚", "Library", "Saved answers", Modifier.weight(1f), compact = true) { open(LibraryActivity::class.java) }
                HeroTile("⚡", "Assist", "Email, alarms, events", Modifier.weight(1f), compact = true) { open(AssistActivity::class.java) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroTile("🎧", "Live", "Hands-free voice", Modifier.weight(1f), compact = true) { open(LiveActivity::class.java) }
                HeroTile("📌", "Pinboard", "Notes per app", Modifier.weight(1f), compact = true) { open(PinboardActivity::class.java) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroTile("⚙️", "Settings", "Key, models, scheduler", Modifier.weight(1f), compact = true) { open(SettingsActivity::class.java) }
                Spacer(Modifier.weight(1f))
            }

            SectionCard("How it works") {
                Text(
                    "1.  Turn on the floating button, then open any app.\n" +
                        "2.  Tap ✦ and pick Solve, Summarize, Translate, Ask, Debug code, Document or Look.\n" +
                        "3.  Android asks \"Start recording or casting?\" once per tap. Tap Start now: one screenshot is taken, then capture stops.\n" +
                        "4.  Copy, listen, or save the answer as PDF, Word or HTML.",
                    fontSize = 13.5.sp, lineHeight = 21.sp, color = Cyber.TextHi
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

internal fun brainLabel(context: Context): String =
    when (val r = com.screenai.assistant.ai.AiRouter.route(context, com.screenai.assistant.ai.AiRouter.Origin.GENERAL)) {
        is com.screenai.assistant.ai.AiRouter.Route.Cloud -> "Cloud Gemini"
        is com.screenai.assistant.ai.AiRouter.Route.Local -> "Local " + r.slot.short
    }

/** Opens the phone's auto-start / battery screen. Transsion's own Phone Master screens vary, so it falls back to standard Android ones. */
internal fun openPowerSettings(context: Context) {
    val tries = listOf(
        Intent().setClassName("com.transsion.phonemaster", "com.cyin.himgr.autostart.ui.AutoStartActivity"),
        context.packageManager.getLaunchIntentForPackage("com.transsion.phonemaster"),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    )
    for (i in tries) {
        if (i == null) continue
        try {
            context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (t: Throwable) {
        }
    }
}

@Composable
private fun HeroTile(emoji: String, title: String, desc: String, modifier: Modifier, compact: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = if (compact) 92.dp else 118.dp)
            .glassCard()
            .clickable { onClick() }
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(emoji, fontSize = if (compact) 20.sp else 26.sp)
            Spacer(Modifier.height(if (compact) 2.dp else 6.dp))
            Text(title, fontWeight = FontWeight.Bold, fontSize = if (compact) 14.sp else 16.sp, color = Cyber.TextHi, maxLines = 2)
            Text(desc, fontSize = 11.5.sp, color = Cyber.TextLo, maxLines = 2)
        }
    }
}
