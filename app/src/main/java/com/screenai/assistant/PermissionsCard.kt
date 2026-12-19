package com.screenai.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.sched.ScheduledAgentManager

/** One line of the permission checklist. [open] jumps to the screen where it is granted. */
internal class PermItem(val id: String, val label: String, val why: String, val granted: () -> Boolean, val open: () -> Unit)

/**
 * Drives the "Grant All Permissions" flow: first the runtime dialogs (microphone, camera, notifications) in one go, then each
 * special permission's own Android settings screen, one after the other as the user comes back. Nothing here can be granted
 * silently (Android requires the user's tap), and no extra permission is declared for it.
 */
internal class PermissionGuide(private val ctx: Context) {
    var tick by mutableIntStateOf(0)
        private set
    var hint by mutableStateOf("")
        private set
    private var queue: List<String> = emptyList()
    private var awaiting = false
    var launcher: ((Array<String>) -> Unit)? = null

    private fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    private fun start(i: Intent) {
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (t: Throwable) { openAppSettings(ctx) }
    }

    private fun runtimeNeeded(): List<String> {
        val l = ArrayList<String>()
        if (!has(Manifest.permission.RECORD_AUDIO)) l += Manifest.permission.RECORD_AUDIO
        if (!has(Manifest.permission.CAMERA)) l += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) l += Manifest.permission.POST_NOTIFICATIONS
        return l
    }

    fun items(): List<PermItem> {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val list = ArrayList<PermItem>()
        list += PermItem("mic", "Microphone", "Voice commands, Jarvis and wake word", { has(Manifest.permission.RECORD_AUDIO) }) { openAppSettings(ctx) }
        list += PermItem("camera", "Camera", "Look, scanning and live vision", { has(Manifest.permission.CAMERA) }) { openAppSettings(ctx) }
        list += PermItem("notif", "Notifications", "Service status and scheduled-agent results",
            { notificationsGranted(ctx) && NotificationManagerCompat.from(ctx).areNotificationsEnabled() }) {
            start(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
        }
        list += PermItem("overlay", "Display over other apps", "The floating assistant", { Settings.canDrawOverlays(ctx) }) { openOverlaySettings(ctx) }
        list += PermItem("access", "Accessibility service", "Reads the screen and operates other apps for the agent", { ControlService.isEnabled(ctx) }) {
            start(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        list += PermItem("battery", "Battery: no restrictions", "Keeps the assistant and scheduler alive in the background", { pm.isIgnoringBatteryOptimizations(ctx.packageName) }) {
            try { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (t: Throwable) { openPowerSettings(ctx) }
        }
        list += PermItem("alarms", "Alarms & reminders", "Exact time for the scheduled agent", { ScheduledAgentManager.canScheduleExact(ctx) }) {
            start(ScheduledAgentManager.exactAlarmSettingsIntent(ctx))
        }
        list += PermItem("files", "All files access", "Local models in /protoAI/models and saved files",
            { Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager() }) {
            if (Build.VERSION.SDK_INT >= 30) start(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            else openAppSettings(ctx)
        }
        return list
    }

    fun refresh() { tick++ }

    fun grantedCount() = items().count { it.granted() }

    /** The one-tap entry: runtime dialogs first, then each missing special permission in turn. */
    fun grantAll() {
        queue = items().filter { it.id in SPECIAL && !it.granted() }.map { it.id }
        val need = runtimeNeeded()
        if (need.isNotEmpty() && launcher != null) {
            hint = "Allow the pop-ups, then I'll open the other settings one by one."
            launcher?.invoke(need.toTypedArray())
        } else advance()
    }

    fun onRuntimeResult() { refresh(); advance() }

    private fun advance() {
        refresh()
        if (queue.isEmpty()) { hint = if (items().all { it.granted() }) "All permissions are granted ✓" else "Done. Anything still marked Missing can be fixed with its Open button."; return }
        val id = queue.first()
        queue = queue.drop(1)
        val item = items().firstOrNull { it.id == id }
        if (item == null || item.granted()) { advance(); return }
        hint = "Opening “${item.label}”: turn it on, then press back to continue."
        awaiting = true
        item.open()
    }

    fun onResume() {
        refresh()
        if (awaiting) { awaiting = false; advance() }
    }

    companion object { private val SPECIAL = setOf("overlay", "access", "battery", "alarms", "files", "notif") }
}

@Composable
internal fun rememberPermissionGuide(): PermissionGuide {
    val ctx = LocalContext.current
    val g = remember { PermissionGuide(ctx) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { g.onRuntimeResult() }
    g.launcher = { launcher.launch(it) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) g.onResume() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return g
}

/** The prominent button at the very top of Settings. */
@Composable
internal fun GrantAllBar(g: PermissionGuide, onShowChecklist: () -> Unit) {
    val t = g.tick
    val items = g.items()
    val ok = items.count { it.granted() }
    SectionCard("Permissions") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$ok of ${items.size} granted", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Cyber.TextHi)
                Text(if (g.hint.isNotEmpty()) g.hint else if (ok == items.size) "Everything is set." else "One tap walks you through everything that is missing.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusChip(if (ok == items.size) "READY" else "MISSING ${items.size - ok}", if (ok == items.size) Cyber.Emerald else Cyber.Amber)
        }
        Row(Modifier.padding(top = 10.dp)) {
            TonalButton("Grant All Permissions", onClick = { g.grantAll() }, modifier = Modifier.weight(1f), enabled = ok != items.size)
            Spacer(Modifier.width(8.dp))
            TonalButton("Checklist", onClick = onShowChecklist, color = Cyber.TextLo)
        }
        if (t < 0) Text("")
    }
}

/** The full checklist with live Granted / Missing badges and an Open button for each line. */
@Composable
internal fun PermissionChecklist(g: PermissionGuide) {
    val t = g.tick
    val items = g.items()
    SectionCard("Permission checklist") {
        Text("Badges update the moment you come back from an Android settings screen.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(top = 8.dp)) {
            for (it in items) {
                val ok = it.granted()
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(if (ok) Cyber.Emerald else Cyber.Crimson))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(it.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Cyber.TextHi)
                        Text(it.why, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusChip(if (ok) "GRANTED" else "MISSING", if (ok) Cyber.Emerald else Cyber.Crimson)
                    if (!ok) {
                        Spacer(Modifier.width(6.dp))
                        TonalButton("Open", onClick = { it.open() })
                    }
                }
            }
        }
        if (t < 0) Text("")
    }
}
