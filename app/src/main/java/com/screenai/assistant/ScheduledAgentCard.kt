package com.screenai.assistant

import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.screenai.assistant.sched.RunLog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.core.content.ContextCompat
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.sched.ScheduledAgentManager
import com.screenai.assistant.control.calibratePinKeypad
import com.screenai.assistant.sched.ScheduledRunService
import kotlinx.coroutines.launch

/** Settings > "Scheduled agent": a saved prompt that runs in another app at an exact time or every N hours, with the phone otherwise idle. */
@Composable
internal fun ScheduledAgentCard() {
    val ctx = LocalContext.current
    val initial = remember { ScheduledAgentManager.load(ctx) }
    var enabled by remember { mutableStateOf(initial.enabled) }
    var prompt by remember { mutableStateOf(initial.prompt) }
    var pkg by remember { mutableStateOf(initial.pkg) }
    var kind by remember { mutableStateOf(initial.kind) }
    var pinText by remember { mutableStateOf("") }
    var pinInfo by remember { mutableStateOf(if (com.screenai.assistant.security.PinStore.hasPin(ctx)) "A PIN or password is saved (encrypted on this phone)." else "Nothing saved. Only a Swipe lock screen can be unlocked.") }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var mode by remember { mutableStateOf(initial.mode) }
    var hour by remember { mutableStateOf(initial.hour) }
    var minute by remember { mutableStateOf(initial.minute) }
    var interval by remember { mutableStateOf(initial.intervalHours) }
    var maxWait by remember { mutableStateOf(initial.maxWaitMin) }
    var unlock by remember { mutableStateOf(initial.unlock) }
    var toggleData by remember { mutableStateOf(initial.toggleData) }
    var lockAtEnd by remember { mutableStateOf(initial.lockAtEnd) }
    var loadAi by remember { mutableStateOf(initial.loadAi) }
    var closeApp by remember { mutableStateOf(initial.closeApp) }
    var clearAll by remember { mutableStateOf(Prefs.getText(ctx, "sched_clearall", "0") == "1") }
    var sim by remember { mutableStateOf(Prefs.simPref(ctx)) }
    var logOpen by remember { mutableStateOf(false) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var info by remember { mutableStateOf(ScheduledAgentManager.nextText(ctx)) }
    var last by remember { mutableStateOf(ScheduledAgentManager.lastReport(ctx)) }
    var tick by remember { mutableStateOf(0) }

    fun commit(message: String? = null) {
        ScheduledAgentManager.save(
            ctx,
            ScheduledAgentManager.Config(enabled, prompt.trim(), pkg.trim(), kind, mode, hour, minute, interval, maxWait, unlock, toggleData, lockAtEnd, loadAi, closeApp)
        )
        val ok = ScheduledAgentManager.schedule(ctx)
        info = when {
            enabled && !ok && !ScheduledAgentManager.canScheduleExact(ctx) -> "Not scheduled: allow \"Alarms & reminders\" for ProtoAI first (button below)."
            else -> ScheduledAgentManager.nextText(ctx)
        }
        if (message != null) info = message + "\n" + info
        tick++
    }

    val exactOk = remember(tick) { ScheduledAgentManager.canScheduleExact(ctx) }
    val accessOk = ControlService.instance != null
    val overlayOk = remember(tick) { Settings.canDrawOverlays(ctx) }
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    val batteryOk = remember(tick) { pm.isIgnoringBatteryOptimizations(ctx.packageName) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(15_000)
        }
    }
    val nextAt = remember(tick, nowMs) { Prefs.getText(ctx, "sched_next", "0").toLongOrNull() ?: 0L }
    val countdown = if (!enabled || nextAt <= 0L) "Not scheduled" else {
        val mins = ((nextAt - nowMs) / 60_000L).coerceAtLeast(0)
        if (mins >= 60) "Next run in ${mins / 60} h ${mins % 60} min" else "Next run in $mins min"
    }

    SectionCard("Scheduled agent (unattended)") {
        StatusChip(countdown, if (enabled) Cyber.Emerald else Cyber.TextLo)
        Spacer(Modifier.height(10.dp))
        // the 7-step lifecycle as a pill flow
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            val flow = listOf("Wake", "Unlock", "Data ON", "Gemini", "Close App", "Data OFF", "Lock")
            flow.forEachIndexed { i, label ->
                Text(
                    "${i + 1} $label", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Cyber.Cyan,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Cyber.Cyan.copy(alpha = 0.10f)).padding(horizontal = 9.dp, vertical = 5.dp)
                )
                if (i < flow.size - 1) Text(" › ", color = Cyber.TextLo, fontSize = 12.sp)
            }
        }
        Text(
            "At the exact time the phone wakes, unlocks (swipe, PIN or password), turns mobile data on only if Wi-Fi isn't working, connects to Cloud Gemini, runs your task (120 s data guard), closes the app, turns data off and locks. Between runs nothing is running. No root, ADB or Shizuku.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)
        )
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Enable schedule", fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it; commit() })
        }
        OutlinedTextField(
            value = prompt, onValueChange = { prompt = it },
            label = { Text(if (kind == "agent") "Instruction (e.g. Open Claude and ask ...)" else "Text to type and send") },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp), minLines = 2, shape = RoundedCornerShape(12.dp)
        )
        OutlinedTextField(
            value = pkg, onValueChange = { pkg = it }, label = { Text("Target app package (optional)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp), shape = RoundedCornerShape(12.dp)
        )
        Text("What the schedule does", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OptionChip("Run an instruction (any task)", kind == "agent") { kind = "agent"; commit() }
            OptionChip("Type into the app", kind == "type") { kind = "type"; commit() }
        }
        Text("When", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OptionChip("Daily at a time", mode == "daily") { mode = "daily"; commit() }
            OptionChip("Weekdays", mode == "weekdays") { mode = "weekdays"; commit() }
            OptionChip("Once", mode == "once") { mode = "once"; commit() }
            OptionChip("Every N hours", mode == "interval") { mode = "interval"; commit() }
        }
        if (mode != "interval") {
            OutlinedButton(onClick = {
                TimePickerDialog(ctx, { _, h, m -> hour = h; minute = m; commit() }, hour, minute, android.text.format.DateFormat.is24HourFormat(ctx)).show()
            }, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 6.dp)) {
                Text("Time: %02d:%02d  (tap to change)".format(hour, minute))
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (h in listOf(1, 2, 4, 6, 8, 12, 24)) OptionChip("${h}h", interval == h) { interval = h; commit() }
            }
        }
        Text("Wait for the answer up to", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (m in listOf(2, 5, 10, 20)) OptionChip("$m min", maxWait == m) { maxWait = m; commit() }
        }
        @Composable
        fun toggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(checked = value, onCheckedChange = onChange)
            }
        }
        toggle("Swipe to unlock first", unlock) { unlock = it; commit() }
        toggle("Turn mobile data on, then off again", toggleData) { toggleData = it; commit() }
        toggle("Load the local AI (fallback helper)", loadAi) { loadAi = it; commit() }
        toggle("Lock the phone when finished", lockAtEnd) { lockAtEnd = it; commit() }
        toggle("Close App After Task", closeApp) { closeApp = it; commit() }
        if (closeApp) toggle("Use \"Clear all\" in Recents (instead of swiping)", clearAll) { clearAll = it; Prefs.putText(ctx, "sched_clearall", if (it) "1" else "0") }
        Text("SIM for the mobile data prompt", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OptionChip("SIM 1", sim == 1) { sim = 1; Prefs.setSimPref(ctx, 1) }
            OptionChip("SIM 2", sim == 2) { sim = 2; Prefs.setSimPref(ctx, 2) }
        }

        Text(info, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))

        Text("Lock screen PIN or password (for unattended unlock)", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        OutlinedTextField(
            value = pinText, onValueChange = { v -> pinText = v.take(32) }, label = { Text("PIN (digits) or password (4 to 32 characters)") }, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp), shape = RoundedCornerShape(12.dp)
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = {
                pinInfo = if (com.screenai.assistant.security.PinStore.savePin(ctx, pinText)) { pinText = ""; "Saved (encrypted)." } else "Enter 4 to 32 characters."
            }, shape = RoundedCornerShape(12.dp)) { Text("Save") }
            OutlinedButton(onClick = {
                val svc = ControlService.instance
                val pin = com.screenai.assistant.security.PinStore.loadPin(ctx)
                if (svc == null) pinInfo = "Turn on ProtoAI control (Accessibility) first."
                else if (pin == null) pinInfo = "Save your PIN first (calibration is for numeric PINs)."
                else {
                    pinInfo = "Locking the phone and testing in a moment…"
                    scope.launch { pinInfo = svc.calibratePinKeypad(pin) }
                }
            }, shape = RoundedCornerShape(12.dp)) { Text("Calibrate & test") }
            OutlinedButton(onClick = { com.screenai.assistant.security.PinStore.clear(ctx); pinInfo = "Credential forgotten." }, shape = RoundedCornerShape(12.dp)) { Text("Forget") }
        }
        Text(pinInfo, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        Text("The test locks the phone, wakes it, reads where the keypad keys are, and unlocks once. A wrong PIN is tried only once per run.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text("One-time Android 14 settings", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        @Composable
        fun setup(ok: Boolean, title: String, button: String, onClick: () -> Unit) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (ok) "✓ " else "✗ ") + title, fontSize = 12.sp, modifier = Modifier.weight(1f))
                if (!ok) OutlinedButton(onClick = onClick, shape = RoundedCornerShape(12.dp)) { Text(button) }
            }
        }
        setup(exactOk, "Alarms & reminders allowed", "Allow") {
            try { ctx.startActivity(ScheduledAgentManager.exactAlarmSettingsIntent(ctx)) } catch (t: Throwable) { }
        }
        setup(accessOk, "Accessibility: ProtoAI control is on", "Open") { ControlService.openSettings(ctx) }
        setup(overlayOk, "Display over other apps allowed", "Allow") {
            try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { }
        }
        setup(batteryOk, "Battery: Unrestricted", "Open") {
            try {
                ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (t: Throwable) { }
        }
        Text("Also set Lock screen type to \"Swipe\" in Android Settings. Tap ✗ rows after changing a setting and reopen this screen to refresh.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))

        Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                commit()
                if (prompt.isBlank()) {
                    info = "Write a prompt first."
                } else {
                    try {
                        ContextCompat.startForegroundService(ctx, Intent(ctx, ScheduledRunService::class.java))
                        info = "Test run started. Your screen will be driven in a moment."
                    } catch (t: Throwable) {
                        info = "Couldn't start: ${t.message}"
                    }
                }
            }, shape = RoundedCornerShape(12.dp)) { Text("Test Full 7-Step Lifecycle Now") }
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { last = ScheduledAgentManager.lastReport(ctx); info = ScheduledAgentManager.nextText(ctx) }, shape = RoundedCornerShape(12.dp)) { Text("Refresh") }
        }
        Text("Last run: $last", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))

        // expandable "Last Run Log" drawer
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(Cyber.SlateHigh).clickable { logOpen = !logOpen }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Last Run Log", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Cyber.TextHi, modifier = Modifier.weight(1f))
            Text(if (logOpen) "▴" else "▾", color = Cyber.TextLo)
        }
        if (logOpen) {
            val entries = remember(tick, logOpen, last) { RunLog.all(ctx) }
            if (entries.isEmpty()) {
                Text("No runs logged yet.", fontSize = 12.sp, color = Cyber.TextLo, modifier = Modifier.padding(top = 6.dp))
            }
            for (e in entries.take(8)) {
                val c = when (e.status) { "SUCCESS" -> Cyber.Emerald; "TIMEOUT" -> Cyber.Amber; else -> Cyber.Crimson }
                Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Cyber.Obsidian).padding(10.dp)) {
                    StatusChip(e.status, c)
                    Text(RunLog.describe(e), fontSize = 11.sp, color = Cyber.TextLo, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (entries.isNotEmpty()) TonalButton("Clear log", onClick = { RunLog.clear(ctx); tick++ }, modifier = Modifier.padding(top = 8.dp), color = Cyber.Crimson)
        }
    }
}
