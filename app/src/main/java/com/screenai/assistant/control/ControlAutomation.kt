package com.screenai.assistant.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.screenai.assistant.ai.NetState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Unattended-automation helpers for [ControlService]: swipe gestures, swipe-unlock, the Quick Settings mobile-data toggle,
 * typing a prompt into another app, waiting for its answer to finish, and dismissing it from Recents.
 * Everything uses only the AccessibilityService API (no root, ADB or Shizuku) and reads the accessibility tree, never screenshots.
 */

private fun AccessibilityNodeInfo.labelText(): String =
    listOfNotNull(text?.toString(), contentDescription?.toString()).joinToString(" | ")

private fun flatten(roots: List<AccessibilityNodeInfo>, limit: Int = 700): List<AccessibilityNodeInfo> {
    val out = ArrayList<AccessibilityNodeInfo>()
    fun walk(n: AccessibilityNodeInfo, depth: Int) {
        if (out.size >= limit || depth > 45) return
        if (n.isPassword) return
        out.add(n)
        for (i in 0 until n.childCount) {
            val c = try { n.getChild(i) } catch (t: Throwable) { null } ?: continue
            walk(c, depth + 1)
        }
    }
    for (r in roots) walk(r, 0)
    return out
}

/** Roots of every window we can see (the Quick Settings shade is its own window), plus the active window. */
private fun ControlService.allRoots(): List<AccessibilityNodeInfo> {
    val list = ArrayList<AccessibilityNodeInfo>()
    try {
        for (w in windows) w.root?.let { list.add(it) }
    } catch (t: Throwable) {
        // windows can be unavailable until the service flag is active
    }
    rootInActiveWindow?.let { list.add(it) }
    return list
}

private fun ControlService.click(node: AccessibilityNodeInfo): Boolean = clickNode(node)

/** Smooth swipe with dispatchGesture. Returns true when Android reports the gesture completed. */
suspend fun ControlService.swipe(x1: Float, y1: Float, x2: Float, y2: Float, durMs: Long = 350L): Boolean {
    val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
    val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0L, durMs)).build()
    val done = CompletableDeferred<Boolean>()
    val accepted = try {
        dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(false) }
        }, null)
    } catch (t: Throwable) { false }
    if (!accepted) return false
    return withTimeoutOrNull(durMs + 2500L) { done.await() } ?: false
}

/** True when the lock screen is showing. */
fun ControlService.isLocked(): Boolean =
    (getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

/**
 * Swipes the lock screen up. Works for a "Swipe" lock screen (no PIN). With a PIN/pattern/fingerprint lock the swipe only
 * reaches the PIN screen and this returns false: Android doesn't let any app type a PIN for you.
 */
suspend fun ControlService.unlockIfNeeded(): Boolean {
    if (!isLocked()) return true
    val m = resources.displayMetrics
    val cx = m.widthPixels / 2f
    delay(500L) // let WakeActivity finish first so nothing covers the lock screen
    // with a stored PIN only one swipe is made (more swipes would land on the keypad)
    val tries = if (com.screenai.assistant.security.PinStore.hasPin(this)) 1 else 3
    for (attempt in 0 until tries) {
        swipe(cx, m.heightPixels * 0.82f, cx, m.heightPixels * 0.22f, 200L)
        delay(600L)
        if (!isLocked()) return true
    }
    if (!isLocked()) return true
    // a PIN-protected lock screen: one blind attempt with the stored PIN
    val pin = com.screenai.assistant.security.PinStore.loadPin(this)
    return if (pin != null) unlockWithPin(pin) else false
}

private val TILE_RX = Regex("(?i)\\b(mobile data|cellular data|internet)\\b")
private val MOBILE_RX = Regex("(?i)\\b(mobile data|cellular data)\\b")
private val WIFI_RX = Regex("(?i)wi-?fi")
/** XOS 14 shows the data pill under the carrier name or a network type instead of "Mobile data". */
private val DATA_LABEL_RX = Regex("(?i)\\b(mobile data|cellular data|data connection|5g|4g|lte|jio|airtel|vi|bsnl)\\b")
private val NOT_DATA_TILE_RX = Regex("(?i)(bluetooth|airplane|flight|flashlight|torch|do not disturb|dnd|hotspot|location|rotation|battery|sound|silent|vibrat|nfc|screen record|cast|dark|auto)")

private fun ControlService.operatorName(): String = try {
    (getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager).simOperatorName.orEmpty().trim().lowercase()
} catch (t: Throwable) { "" }

private fun ControlService.isDataLabel(label: String, op: String): Boolean =
    DATA_LABEL_RX.containsMatchIn(label) || (op.length >= 2 && label.lowercase().contains(op))

/** True when the Quick Settings shade is on screen (some systemui node carries a tile label). */
private fun ControlService.shadeOpen(): Boolean = flatten(allRoots()).any { n ->
    n.packageName?.toString()?.contains("systemui", true) == true &&
        Regex("(?i)\\b(wi-?fi|bluetooth|mobile data|internet|flashlight|airplane)\\b").containsMatchIn(n.labelText())
}

/**
 * Opens the notification shade from the TOP-RIGHT status bar (x 85 %, y 10 px -> 45 %), never from mid-screen, so the
 * XOS launcher's App Drawer Search can't be triggered. Falls back to the QUICK_SETTINGS global action, and only pulls
 * the shade down further once it is actually open.
 */
internal suspend fun ControlService.openShade(): Boolean {
    performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
    delay(400L)
    val m = resources.displayMetrics
    swipe(m.widthPixels * 0.85f, 10f, m.widthPixels * 0.85f, m.heightPixels * 0.45f, 250L)
    delay(600L)
    if (!shadeOpen()) {
        performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
        delay(800L)
    }
    val open = shadeOpen()
    if (open) {
        // expand to the full tile grid (only now that the shade is open)
        swipe(m.widthPixels * 0.85f, m.heightPixels * 0.20f, m.widthPixels * 0.85f, m.heightPixels * 0.75f, 300L)
        delay(500L)
    }
    return open
}

private fun tileIsOn(n: AccessibilityNodeInfo): Boolean {
    if (n.isChecked || n.isSelected) return true
    val sd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) n.stateDescription?.toString()?.lowercase().orEmpty() else ""
    if (sd.isNotBlank()) {
        if (Regex("\\boff\\b|disabled|no internet").containsMatchIn(sd)) return false
        if (Regex("\\bon\\b|enabled|connected").containsMatchIn(sd)) return true
    }
    val t = n.labelText().lowercase()
    if (Regex("\\boff\\b|no internet|disabled").containsMatchIn(t)) return false
    return Regex("\\bon\\b").containsMatchIn(t)
}

/** True when a cellular network that can carry internet exists. When mobile data is OFF there is none, so this is a reliable "off" check. */
private fun ControlService.cellularUp(): Boolean {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    return cm.allNetworks.any { n ->
        val c = cm.getNetworkCapabilities(n)
        c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

private suspend fun ControlService.waitCellular(up: Boolean, ms: Long): Boolean =
    withTimeoutOrNull(ms) {
        while (cellularUp() != up) delay(300L)
        true
    } ?: false

/**
 * Turns mobile data ON or OFF using only the Quick Settings shade (no root, ADB or Shizuku), then checks the result with
 * ConnectivityManager and retries once if it didn't take. Handles the Android 14 "Internet" dialog, dual-SIM layouts
 * (several switches: it never touches the Wi-Fi one, switches every mobile-data switch off, or the first one on), and the
 * "Turn off mobile data?" confirmation. When enabling it also waits up to 10 s for validated internet ([NetState]).
 */
suspend fun ControlService.setMobileDataNative(enable: Boolean): Boolean {
    // already in the wanted state: nothing to open, nothing to break
    if (NetState.isMobileDataEnabled(this) == enable) {
        if (enable) withTimeoutOrNull(10_000L) { while (!NetState.online.value) delay(300L); true }
        return true
    }
    var ok = false
    for (attempt in 0 until 2) {
        val flipped = quickSettingsToggle(enable)
        if (flipped >= 0) {
            delay(1500L)
            val st = NetState.isMobileDataEnabled(this)
            ok = if (st != null) {
                st == enable && (!enable || waitCellular(true, 10_000L) || NetState.online.value)
            } else if (enable) {
                // with Wi-Fi connected some phones drop the cellular network, so a validated connection also counts
                waitCellular(true, 10_000L) || NetState.online.value
            } else {
                waitCellular(false, 8_000L)
            }
        }
        if (ok) break
        delay(800L)
    }
    if (ok && enable) {
        withTimeoutOrNull(10_000L) {
            while (!NetState.online.value) delay(300L)
            true
        }
    }
    return ok
}

/** One pass through Quick Settings. Returns 1 when it flipped something, 0 when the state was already right, -1 when it found nothing to flip. */
private suspend fun ControlService.quickSettingsToggle(enable: Boolean): Int {
    openShade()
    var result = -1
    try {
        var tile: AccessibilityNodeInfo? = null
        val m = resources.displayMetrics
        val op = operatorName()
        for (i in 0 until 8) {
            val nodes = flatten(allRoots()).filter { it.packageName?.toString()?.contains("systemui", true) == true }
            val matches = nodes.filter {
                !it.isEditable && (TILE_RX.containsMatchIn(it.labelText()) || isDataLabel(it.labelText(), op)) &&
                    !(WIFI_RX.containsMatchIn(it.labelText()) && !MOBILE_RX.containsMatchIn(it.labelText())) &&
                    !NOT_DATA_TILE_RX.containsMatchIn(it.labelText())
            }
            tile = matches.firstOrNull { MOBILE_RX.containsMatchIn(it.labelText()) && (it.isClickable || it.isCheckable) }
                ?: matches.firstOrNull { isDataLabel(it.labelText(), op) && (it.isClickable || it.isCheckable) }
                ?: matches.firstOrNull { it.isClickable }
                ?: matches.firstOrNull()
            if (tile == null && i >= 3) tile = pillNextToWifi(nodes)
            if (tile != null) break
            when (i) {
                1 -> swipe(m.widthPixels / 2f, m.heightPixels * 0.05f, m.widthPixels / 2f, m.heightPixels * 0.65f, 350L) // expand the shade fully
                3 -> swipe(m.widthPixels * 0.85f, m.heightPixels * 0.30f, m.widthPixels * 0.15f, m.heightPixels * 0.30f, 300L) // next tile page
                5 -> swipe(m.widthPixels * 0.15f, m.heightPixels * 0.30f, m.widthPixels * 0.85f, m.heightPixels * 0.30f, 300L) // previous page
            }
            delay(450L)
        }
        if (tile != null) {
            val label = tile.labelText()
            val internetTile = label.contains("internet", true) && !MOBILE_RX.containsMatchIn(label)
            if (!internetTile) {
                // dedicated tile / carrier-name pill: toggle only when its state differs from the wanted one
                val current = NetState.isMobileDataEnabled(this) ?: tileIsOn(tile)
                if (current == enable) {
                    result = 0
                } else if (click(tile) || tapNodeCenter(tile)) {
                    delay(700L)
                    handleSimPrompt()
                    handleDataConfirm()
                    var now = NetState.isMobileDataEnabled(this)
                    if (now != null && now != enable) {
                        // the pill opened a dialog instead of toggling: flip the switch in it
                        val r = flipMobileDataSwitchInDialog(enable)
                        handleDataConfirm()
                        now = NetState.isMobileDataEnabled(this)
                        result = if (r >= 0 || now == enable) 1 else -1
                    } else {
                        result = 1
                    }
                }
            } else if (click(tile)) {
                // Android 14 "Internet" tile: opens a bottom sheet with the Mobile data switch(es)
                delay(700L)
                handleSimPrompt()
                result = flipMobileDataSwitchInDialog(enable)
                delay(300L)
                flatten(allRoots()).firstOrNull { n ->
                    (n.isClickable || n.parent?.isClickable == true) && Regex("(?i)^(done|ok)(\\s*\\|.*)?$").containsMatchIn(n.labelText().trim())
                }?.let { click(it) }
            }
        }
    } finally {
        delay(300L)
        performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        delay(350L)
        performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
    }
    return result
}

/** Position fallback: the clickable systemui tile on the Wi-Fi tile's row, to its right (XOS puts the data pill there). */
private fun pillNextToWifi(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
    val wifi = nodes.firstOrNull { WIFI_RX.containsMatchIn(it.labelText()) && (it.isClickable || it.isCheckable) } ?: return null
    val wb = Rect()
    wifi.getBoundsInScreen(wb)
    return nodes.filter { n ->
        if (n === wifi || !(n.isClickable || n.isCheckable) || NOT_DATA_TILE_RX.containsMatchIn(n.labelText()) || WIFI_RX.containsMatchIn(n.labelText())) return@filter false
        val b = Rect()
        n.getBoundsInScreen(b)
        b.centerX() > wb.centerX() && kotlin.math.abs(b.centerY() - wb.centerY()) < wb.height() * 0.6f && b.width() > 40
    }.minByOrNull { val b = Rect(); it.getBoundsInScreen(b); b.centerX() }
}

/** Dual-SIM phones can ask which SIM ("SIM 1" / "SIM 2") the data switch is for. Picks the one saved in Prefs. */
private suspend fun ControlService.handleSimPrompt() {
    val pref = com.screenai.assistant.Prefs.simPref(this)
    val nodes = flatten(allRoots())
    val sims = nodes.filter { Regex("(?i)^\\s*sim\\s*[12]\\b").containsMatchIn(it.labelText()) }
    if (sims.isEmpty()) return
    val pick = sims.firstOrNull { Regex("(?i)\\bsim\\s*$pref\\b").containsMatchIn(it.labelText()) && (it.isClickable || it.parent?.isClickable == true) } ?: return
    click(pick)
    delay(500L)
}

/** Android sometimes asks "Turn off mobile data?" when you switch it off. Confirms it. */
private suspend fun ControlService.handleDataConfirm() {
    delay(400L)
    flatten(allRoots()).firstOrNull { n ->
        (n.isClickable || n.parent?.isClickable == true) && Regex("(?i)^(turn off|turn off data|turn off mobile data|ok|yes|disable|confirm)$").containsMatchIn((n.text?.toString() ?: "").trim())
    }?.let { click(it) }
}

private fun nearestLabel(sw: AccessibilityNodeInfo, nodes: List<AccessibilityNodeInfo>): String {
    val r = Rect()
    sw.getBoundsInScreen(r)
    val cy = r.centerY()
    var best = ""
    var bestD = Int.MAX_VALUE
    for (n in nodes) {
        if (n === sw || n.isCheckable) continue
        val t = n.labelText()
        if (t.isBlank()) continue
        val b = Rect()
        n.getBoundsInScreen(b)
        val d = Math.abs(b.centerY() - cy)
        if (d < bestD) { bestD = d; best = t }
    }
    return if (bestD <= 120) best else ""
}

/** Returns 1 when it flipped a switch, 0 when they were already right, -1 when no mobile-data switch was found. */
private suspend fun ControlService.flipMobileDataSwitchInDialog(enable: Boolean): Int {
    for (attempt in 0 until 5) {
        val nodes = flatten(allRoots())
        val switches = nodes.filter { it.isCheckable || it.className?.toString()?.contains("Switch", true) == true }
        // everything that is not the Wi-Fi switch is a mobile-data / SIM switch (dual-SIM phones can show more than one)
        val mobile = switches.filter { sw ->
            val label = sw.labelText() + " " + nearestLabel(sw, nodes)
            !WIFI_RX.containsMatchIn(label)
        }
        if (mobile.isNotEmpty()) {
            var flipped = false
            if (enable) {
                if (mobile.none { it.isChecked }) {
                    val pick = mobile.firstOrNull { MOBILE_RX.containsMatchIn(it.labelText() + " " + nearestLabel(it, nodes)) } ?: mobile.first()
                    if (click(pick)) { flipped = true; delay(600L) }
                }
            } else {
                for (sw in mobile) {
                    if (sw.isChecked && click(sw)) {
                        flipped = true
                        delay(600L)
                        handleDataConfirm()
                    }
                }
            }
            return if (flipped) 1 else 0
        }
        delay(500L)
    }
    return -1
}

/**
 * Types [text] into [field]. Emoji / non-ASCII text, or a field that refuses ACTION_SET_TEXT, goes through the clipboard
 * (ClipData "proto_input" + focus + click + ACTION_PASTE); the user's previous clip is put back afterwards.
 */
fun ControlService.typeText(field: AccessibilityNodeInfo, text: String): Boolean {
    val needsPaste = text.any { it.code > 127 || Character.isSurrogate(it) }
    if (!needsPaste) {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
    }
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val old = try { cm.primaryClip } catch (t: Throwable) { null }
    return try {
        cm.setPrimaryClip(ClipData.newPlainText("proto_input", text))
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val clear = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clear)
        field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    } catch (t: Throwable) {
        false
    } finally {
        if (old != null) runCatching { cm.setPrimaryClip(old) }
    }
}

// ------------------------------------------------------------------------------------------------ lock screen PIN
/** A single tap at a screen position. */
suspend fun ControlService.tapAt(x: Float, y: Float): Boolean {
    if (dodgePill(x, y)) delay(170L) // let the 150 ms hop finish so the pill never covers the target
    val p = Path().apply { moveTo(x, y) }
    val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0L, 60L)).build()
    val done = CompletableDeferred<Boolean>()
    val ok = try {
        dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(false) }
        }, null)
    } catch (t: Throwable) { false }
    if (!ok) return false
    return withTimeoutOrNull(2000L) { done.await() } ?: false
}

private class KeyNode(val node: AccessibilityNodeInfo?, val x: Float, val y: Float)

/** Finds the on-screen PIN keys in the lock screen's accessibility tree ("0".."9" and Enter), with their centres in pixels. */
private fun ControlService.readKeypad(): Map<String, KeyNode> {
    val out = HashMap<String, KeyNode>()
    val nodes = flatten(allRoots()).filter { it.packageName?.toString()?.contains("systemui", true) == true || it.packageName?.toString()?.contains("keyguard", true) == true }
    for (n in nodes) {
        val t = n.labelText().trim()
        val digit = Regex("^(\\d)(\\s.*|\\s*\\|.*)?$").find(t)?.groupValues?.get(1)
        val id = n.viewIdResourceName.orEmpty().lowercase()
        val b = Rect()
        n.getBoundsInScreen(b)
        if (b.width() <= 0 || b.height() <= 0) continue
        if (digit != null && (n.isClickable || n.parent?.isClickable == true || id.contains("key")) && !out.containsKey(digit)) {
            out[digit] = KeyNode(n, b.centerX().toFloat(), b.centerY().toFloat())
        } else if (!out.containsKey("enter") && (id.contains("key_enter") || id.contains("enter") || Regex("(?i)^(enter|ok|confirm|done)(\\s*\\|.*)?$").containsMatchIn(t)) && (n.isClickable || n.parent?.isClickable == true)) {
            out["enter"] = KeyNode(n, b.centerX().toFloat(), b.centerY().toFloat())
        }
    }
    return out
}

private fun ControlService.defaultPad(): Map<String, Pair<Float, Float>> {
    val cols = floatArrayOf(0.2f, 0.5f, 0.8f)
    val rows = floatArrayOf(0.56f, 0.66f, 0.76f)
    val pad = HashMap<String, Pair<Float, Float>>()
    for (d in 1..9) pad[d.toString()] = cols[(d - 1) % 3] to rows[(d - 1) / 3]
    pad["0"] = 0.5f to 0.86f
    pad["enter"] = 0.8f to 0.86f
    return pad
}

/** Finds the lock screen's password field. flatten() skips password nodes on purpose, so this walks the tree itself. */
private fun ControlService.findLockField(): AccessibilityNodeInfo? {
    var seen = 0
    fun walk(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (seen++ > 600 || depth > 40) return null
        val pkg = n.packageName?.toString().orEmpty()
        if (n.isEditable && (pkg.contains("systemui", true) || pkg.contains("keyguard", true))) return n
        for (i in 0 until n.childCount) {
            val c = try { n.getChild(i) } catch (t: Throwable) { null } ?: continue
            walk(c, depth + 1)?.let { return it }
        }
        return null
    }
    for (r in allRoots()) walk(r, 0)?.let { return it }
    return null
}

/** Alphanumeric lock password: ACTION_SET_TEXT into the focused field, then the keyboard's Enter / Done. One attempt. */
private suspend fun ControlService.typePasswordOnLock(secret: String): Boolean {
    var field: AccessibilityNodeInfo? = null
    for (i in 0 until 6) {
        field = findLockField()
        if (field != null) break
        delay(300L)
    }
    val f = field ?: return false
    f.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    f.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    delay(250L)
    val ok = typeText(f, secret)
    if (!ok) return false
    delay(250L)
    var pressed = false
    if (Build.VERSION.SDK_INT >= 30) {
        pressed = f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }
    if (!pressed) {
        val btn = flatten(allRoots()).firstOrNull { n ->
            (n.isClickable || n.parent?.isClickable == true) && Regex("(?i)^(enter|ok|done|go|next|unlock)(\\s*\\|.*)?$").containsMatchIn(n.labelText().trim())
        }
        if (btn != null) pressed = click(btn)
    }
    if (!pressed) {
        // last resort: the bottom-right keyboard key on a typical layout
        val m = resources.displayMetrics
        tapAt(m.widthPixels * 0.92f, m.heightPixels * 0.94f)
    }
    delay(1300L)
    return !isLocked()
}

/**
 * Types the PIN on the lock screen with taps. It tries, in order: the keys found in the accessibility tree, the positions learned
 * by "Calibrate", and a typical keypad layout. It makes ONE attempt only, so a wrong PIN can't lock you out by retrying.
 */
suspend fun ControlService.unlockWithPin(pin: String): Boolean {
    if (!isLocked()) return true
    val m = resources.displayMetrics
    val w = m.widthPixels.toFloat()
    val h = m.heightPixels.toFloat()
    swipe(w / 2f, h * 0.82f, w / 2f, h * 0.22f, 200L) // bring up the PIN pad
    delay(600L)
    if (!isLocked()) return true
    if (!com.screenai.assistant.security.PinStore.isNumeric(pin)) return typePasswordOnLock(pin)
    val live = readKeypad()
    val learned = com.screenai.assistant.security.PinStore.loadPad(this)
    val fallback = if (learned.isNotEmpty()) learned else defaultPad()
    for (ch in pin) {
        val key = ch.toString()
        val k = live[key]
        if (k != null) {
            val clicked = k.node?.let { click(it) } ?: false
            if (!clicked) tapAt(k.x, k.y)
        } else {
            val f = fallback[key] ?: return false
            tapAt(f.first * w, f.second * h)
        }
        delay(160L)
    }
    delay(250L)
    val enter = live["enter"]
    if (enter != null) {
        if (!(enter.node?.let { click(it) } ?: false)) tapAt(enter.x, enter.y)
    } else if (live.size < 10) {
        fallback["enter"]?.let { tapAt(it.first * w, it.second * h) }
    }
    delay(1300L)
    return !isLocked()
}

/**
 * Settings > "Calibrate & test": locks the phone, wakes it, opens the PIN screen, records where the keys are (saved as screen
 * fractions), then unlocks with [pin] to prove it works. Returns a sentence describing the result.
 */
suspend fun ControlService.calibratePinKeypad(pin: String): String {
    performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    delay(2500L)
    @Suppress("DEPRECATION")
    val wl = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(
        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "ProtoAI:calibrate"
    )
    wl.acquire(30_000L)
    try {
        try {
            startActivity(Intent(this, com.screenai.assistant.sched.WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
        }
        delay(900L) // WakeActivity closes itself after 400 ms
        if (!isLocked()) return "The phone didn't lock (no PIN lock screen is set, or locking is blocked)."
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        swipe(w / 2f, h * 0.82f, w / 2f, h * 0.22f, 200L)
        delay(600L)
        val keys = readKeypad()
        val saved = keys.mapValues { (it.value.x / w) to (it.value.y / h) }
        val digits = (0..9).count { keys.containsKey(it.toString()) }
        if (digits >= 10) com.screenai.assistant.security.PinStore.savePad(this, saved)
        val ok = unlockWithPin(pin)
        return when {
            ok && digits >= 10 -> "Calibrated and unlocked. The keypad was read directly from the lock screen."
            ok -> "Unlocked using a standard keypad layout. The phone's keypad wasn't readable, so this may not work on every run."
            else -> "Couldn't unlock. Check the PIN (one attempt was made, so nothing is locked out)." +
                (if (digits < 10) " The keypad wasn't readable through accessibility on this ROM." else "")
        }
    } finally {
        if (wl.isHeld) wl.release()
    }
}

/** Launches [pkg], types [prompt] into its input box and presses Send, using the accessibility tree. Returns true if Send was pressed. */
suspend fun ControlService.sendPromptToApp(pkg: String, prompt: String): Boolean {
    if (ControlService.isBlockedPackage(pkg)) return false
    val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return false
    startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    var inApp = false
    for (i in 0 until 20) {
        delay(500L)
        if (rootInActiveWindow?.packageName?.toString() == pkg) { inApp = true; break }
    }
    if (!inApp) return false
    delay(1500L)

    var input: AccessibilityNodeInfo? = null
    for (attempt in 0 until 10) {
        val nodes = flatten(listOfNotNull(rootInActiveWindow))
        input = nodes.firstOrNull { it.isEditable && !it.isPassword && it.isVisibleToUser }
        if (input == null && attempt == 3) {
            // some apps show a tappable "Message..." area that turns into the real field after a tap
            nodes.firstOrNull { it.isClickable && Regex("(?i)(message|ask|reply|chat|type|write)").containsMatchIn(it.labelText()) && it.labelText().length < 60 }
                ?.let { click(it) }
        }
        if (input != null) break
        delay(700L)
    }
    val field = input ?: return false
    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    if (!typeText(field, prompt)) return false
    delay(700L)

    for (attempt in 0 until 6) {
        val nodes = flatten(listOfNotNull(rootInActiveWindow))
        val send = nodes.firstOrNull { n ->
            val t = n.labelText().trim()
            n.isVisibleToUser && (n.isClickable || n.parent?.isClickable == true) &&
                Regex("(?i)^(send|send message|submit|send prompt)(\\s*\\|.*)?$").containsMatchIn(t)
        } ?: nodes.firstOrNull { n ->
            val d = n.contentDescription?.toString().orEmpty()
            n.isVisibleToUser && n.isClickable && d.contains("send", true) && !Regex("(?i)feedback|later|to |schedule").containsMatchIn(d)
        }
        if (send != null && click(send)) return true
        delay(600L)
    }
    if (Build.VERSION.SDK_INT >= 30) {
        return field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }
    return false
}

private fun isStopButton(n: AccessibilityNodeInfo): Boolean {
    val rx = Regex("(?i)^stop( generating| response| streaming| generation| answering)?$")
    return rx.containsMatchIn(n.text?.toString()?.trim().orEmpty()) || rx.containsMatchIn(n.contentDescription?.toString()?.trim().orEmpty())
}

/**
 * Polls the accessibility tree every 2 s. Done when no "Stop"/"Stop generating" button is on screen AND the visible text has not
 * changed for 2 consecutive checks. Returns "done" or "timeout".
 */
suspend fun ControlService.waitForResponseComplete(maxMs: Long): String {
    val start = System.currentTimeMillis()
    var stable = 0
    var last = 0
    var sawStop = false
    delay(3000L)
    while (System.currentTimeMillis() - start < maxMs) {
        val nodes = flatten(listOfNotNull(rootInActiveWindow))
        val stop = nodes.any { isStopButton(it) }
        if (stop) sawStop = true
        val sig = nodes.filter { !it.isEditable && !it.isClickable }.mapNotNull { it.text?.toString() }.joinToString("\n").hashCode()
        if (!stop && sig == last) stable++ else stable = 0
        last = sig
        // if the Stop button was never seen (very fast answer) require a longer quiet period before calling it finished
        if (!stop && stable >= 2 && (sawStop || System.currentTimeMillis() - start > 12_000L)) return "done"
        delay(2000L)
    }
    return "timeout"
}

/** Opens Recents, swipes the target app's card up to dismiss it, then goes Home. Best-effort: card layouts differ per phone. */
suspend fun ControlService.dismissFromRecents(pkg: String): Boolean {
    val label = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (t: Throwable) {
        pkg
    }
    val m = resources.displayMetrics
    val w = m.widthPixels.toFloat()
    val h = m.heightPixels.toFloat()
    performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
    delay(900L)
    val node = flatten(allRoots()).firstOrNull { label.isNotBlank() && it.labelText().contains(label, true) && it.packageName?.toString() != packageName }
    var ok = false
    if (node != null) {
        val b = Rect()
        node.getBoundsInScreen(b)
        val x = b.centerX().toFloat().coerceIn(2f, w - 2f)
        val y0 = (b.centerY() + h * 0.25f).coerceIn(h * 0.35f, h * 0.85f)
        ok = swipe(x, y0, x, h * 0.03f, 300L)
    } else {
        ok = swipe(w / 2f, h * 0.55f, w / 2f, h * 0.03f, 300L)
    }
    delay(600L)
    performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
    return ok
}

// ------------------------------------------------------------------------------------------------ closing apps (step 5)
/** Frees AccessibilityNodeInfo objects. Android 13+ does this itself (recycle() is a no-op there); older versions need it. */
@Suppress("DEPRECATION")
private fun recycleAll(list: List<AccessibilityNodeInfo>) {
    for (n in list) try { n.recycle() } catch (t: Throwable) { }
}

/**
 * Step 5: really closes the apps the scheduled task opened.
 * RECENTS straight from the foreground app (750 ms for the XOS card animation), then
 *  - "Clear all" ON: tap a clickable node labelled Clear / Close all / Clean / Dismiss, else XOS's bottom-centre clear button (x 50%, y 88%);
 *  - "Clear all" OFF: fling the centred card up (x 50%, y 60% -> 8%, 180 ms), wait 500 ms, check that the card is gone and fling once more if not;
 * then HOME again (400 ms). Best effort: card layouts differ between XOS versions.
 */
suspend fun ControlService.closeAppsViaRecents(pkgs: Collection<String>, useClearAll: Boolean): Boolean {
    val m = resources.displayMetrics
    val w = m.widthPixels.toFloat()
    val h = m.heightPixels.toFloat()
    val labels = pkgs.mapNotNull { p ->
        try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString().lowercase().takeIf { it.length >= 3 } } catch (t: Throwable) { null }
    }
    fun cardVisible(): Boolean = labels.isNotEmpty() && flatten(allRoots()).any { n ->
        val t = n.labelText().lowercase()
        n.packageName?.toString() != packageName && labels.any { t.contains(it) }
    }
    // the app is still in the foreground here on purpose: RECENTS then centres ITS card (no HOME first)
    performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
    delay(750L)
    var done = false
    try {
        if (useClearAll) {
            val nodes = flatten(allRoots())
            val btn = nodes.firstOrNull { n ->
                (n.isClickable || n.parent?.isClickable == true) &&
                    (Regex("(?i)(clear|close all|clean|dismiss)").containsMatchIn(n.labelText()) ||
                        n.viewIdResourceName.orEmpty().contains("clear_all", true) || n.viewIdResourceName.orEmpty().contains("clean", true))
            }
            done = if (btn != null) click(btn) else tapAt(w * 0.5f, h * 0.88f)
            recycleAll(nodes)
            delay(500L)
        } else {
            done = swipe(w * 0.5f, h * 0.60f, w * 0.5f, h * 0.08f, 180L)
            delay(500L)
            if (cardVisible()) {
                done = swipe(w * 0.5f, h * 0.60f, w * 0.5f, h * 0.08f, 180L) || done
                delay(500L)
            }
        }
    } catch (t: Throwable) {
        // a failed gesture must never stop the rest of the shutdown
    }
    performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
    delay(400L)
    return done
}

// ------------------------------------------------------------------------------------------------ local-AI fallback for the data tile
/**
 * Used only when the Quick Settings tile could not be found by text. Opens Quick Settings, gives the compact screen to the loaded
 * local model with a strict JSON prompt, and taps the element it picks. At most 3 steps. The caller checks the real result.
 */
suspend fun ControlService.toggleDataWithLocalAi(enable: Boolean): Boolean {
    if (!com.screenai.assistant.local.LocalEngine.isLoaded()) {
        // the small General model (Qwen 2.5 1.5B) is the healer when it is configured
        val slot = if (com.screenai.assistant.local.LocalModels.isConfigured(this, com.screenai.assistant.local.Slot.GENERAL)) com.screenai.assistant.local.Slot.GENERAL
        else com.screenai.assistant.ai.AiRouter.localSlotFor(this, com.screenai.assistant.ai.AiRouter.mode(this), com.screenai.assistant.ai.AiRouter.Origin.CONTROL)
        if (com.screenai.assistant.local.LocalEngine.ensureLoaded(this, slot).isFailure) return false
    }
    openShade()
    val want = if (enable) "ON" else "OFF"
    val system = "You control an Android Quick Settings panel. Goal: turn Mobile data $want. " +
        "Reply with ONE JSON object only: {\"tap\":N} where N is the index of the Mobile data / Cellular data / Internet tile, " +
        "or {\"tap\":-1} if the goal is already reached or no such tile is visible. No other text."
    try {
        for (step in 0 until 3) {
            val read = readScreen(120) ?: break
            val reply = com.screenai.assistant.local.LocalEngine.generate(
                listOf("system" to system, "user" to read.compact()), 24, 0.1f, true
            ).getOrNull() ?: break
            val idx = Regex("-?\\d+").find(reply)?.value?.toIntOrNull() ?: break
            if (idx < 0) break
            val node = read.nodes.firstOrNull { it.index == idx } ?: break
            val b = node.bounds
            tapAt(b.centerX().toFloat(), b.centerY().toFloat())
            delay(900L)
            handleSimPrompt()
            handleDataConfirm()
            if (com.screenai.assistant.ai.NetState.isMobileDataEnabled(this) == enable) break
        }
    } finally {
        delay(300L)
        performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
    }
    delay(1200L)
    return com.screenai.assistant.ai.NetState.isMobileDataEnabled(this)?.let { it == enable } ?: false
}
