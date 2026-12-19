package com.screenai.assistant.control

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.delay

/**
 * 0-second path: common phone commands run straight from Kotlin with no LLM and no planning.
 * [tryRun] returns the sentence to show when it handled the command, or null to let the normal agent loop take over.
 */
object FastPath {
    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    private val OFF = Regex("\\b(off|disable|stop|deactivate)\\b")
    private val ON = Regex("\\b(on|enable|start|activate)\\b")

    /**
     * Turns mobile data ON or OFF (the scheduler's steps 3 and 6). Skips the work when the real setting already matches, runs the
     * Quick Settings routine (two attempts, SIM prompt and "Turn off mobile data?" confirmation included), and when the tile
     * can't be found hands the compact screen to the loaded local model as a visual fallback. Returns true when the result is verified.
     */
    suspend fun setMobileData(svc: ControlService, enable: Boolean): Boolean {
        if (com.screenai.assistant.ai.NetState.isMobileDataEnabled(svc) == enable) return true
        if (svc.setMobileDataNative(enable)) return true
        return try { svc.toggleDataWithLocalAi(enable) } catch (t: kotlinx.coroutines.CancellationException) { throw t } catch (t: Throwable) { false }
    }

    suspend fun tryRun(svc: ControlService, goalRaw: String): String? {
        val g = norm(goalRaw).removePrefix("please ").removePrefix("proto ").trim()
        if (g.isEmpty() || g.split(' ').size > 9) return null
        val desired: Boolean? = if (OFF.containsMatchIn(g)) false else if (ON.containsMatchIn(g)) true else null
        fun has(vararg p: String) = p.any { g.contains(it) }

        // ---- system buttons
        when {
            g == "back" || g == "go back" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); return "Went back." }
            g == "home" || g == "go home" || g == "go to home" || g == "go to home screen" || g == "home screen" -> {
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); return "Went home."
            }
            has("quick settings") -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS); return "Opened quick settings." }
            has("notification") && (g.startsWith("open") || g.startsWith("show") || g.startsWith("pull")) -> {
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS); return "Opened notifications."
            }
            has("recent apps", "recents", "app switcher") -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS); return "Opened recent apps." }
        }

        // ---- flashlight (CameraManager torch needs no permission)
        if (has("flashlight", "torch", "flash light")) {
            return try {
                val cm = svc.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val id = cm.cameraIdList.firstOrNull {
                    val c = cm.getCameraCharacteristics(it)
                    c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: return "This phone has no flashlight."
                val on = desired ?: true
                cm.setTorchMode(id, on)
                if (on) "Flashlight on." else "Flashlight off."
            } catch (t: Throwable) {
                "Couldn't switch the flashlight: ${t.message}"
            }
        }

        // ---- volume
        if (has("volume", "louder", "quieter", "mute", "unmute")) {
            val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            return try {
                when {
                    has("unmute") -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI); "Unmuted." }
                    has("mute") -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); "Muted." }
                    has("max", "full") -> {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI); "Volume at maximum."
                    }
                    has("down", "lower", "decrease", "quieter", "reduce") -> {
                        repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }; "Volume down."
                    }
                    has("up", "raise", "increase", "louder") -> {
                        repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }; "Volume up."
                    }
                    else -> return null
                }
            } catch (t: Throwable) {
                "Couldn't change the volume: ${t.message}"
            }
        }

        // ---- toggles that Android only lets the user flip: open the panel, then tap the switch with Accessibility
        if (has("mobile data", "cellular", "mobile internet") || Regex("\\b(data)\\b").containsMatchIn(g) && !has("data saver", "data usage") ||
            (has("internet") && (desired != null || g.startsWith("toggle")))
        ) {
            // "turn on / off mobile data": straight to the status-bar routine, never the stock Internet bottom sheet
            val want = desired ?: com.screenai.assistant.ai.NetState.isMobileDataEnabled(svc)?.not()
            if (want != null) {
                val ok = try { setMobileData(svc, want) } catch (t: kotlinx.coroutines.CancellationException) { throw t } catch (t: Throwable) { false }
                return if (ok) "Mobile data is ${if (want) "on" else "off"}." else "I couldn't confirm that mobile data switched ${if (want) "on" else "off"}."
            }
            val first = if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS
            val a = openAndToggle(svc, first, Regex("(?i)mobile data|cellular data|mobile network|^data$"), desired, "Mobile data")
            if (a != null) return a
            return openAndToggle(svc, Settings.ACTION_DATA_ROAMING_SETTINGS, Regex("(?i)mobile data|cellular data|^data$"), desired, "Mobile data")
                ?: "I opened the mobile data screen but couldn't find the switch. Tap it yourself."
        }
        if (has("wifi", "wi fi")) {
            val action = if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            return openAndToggle(svc, action, Regex("(?i)^wi-?fi$|use wi-?fi|wi-?fi"), desired, "Wi-Fi")
                ?: "I opened Wi-Fi but couldn't find the switch. Tap it yourself."
        }
        if (has("bluetooth")) {
            return openAndToggle(svc, Settings.ACTION_BLUETOOTH_SETTINGS, Regex("(?i)use bluetooth|^bluetooth$|bluetooth"), desired, "Bluetooth")
                ?: "I opened Bluetooth but couldn't find the switch. Tap it yourself."
        }

        // ---- scroll
        if (g.startsWith("scroll")) {
            val down = !g.contains("up")
            val read = svc.readScreen(120) ?: return null
            val node = read.nodes.firstOrNull { it.scrollable } ?: return "Nothing on this screen scrolls."
            val ok = node.info.performAction(if (down) android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            return if (ok) (if (down) "Scrolled down." else "Scrolled up.") else "Couldn't scroll."
        }

        // ---- open an app: "open whatsapp" (anything longer goes to the agent loop)
        Regex("^(open|launch|start) (the )?(.+?)( app)?$").find(g)?.let { m ->
            val name = m.groupValues[3]
            if (name.split(' ').size <= 3 && !name.contains(" and ") && !name.contains(" then ") && !name.startsWith("settings for")) {
                return if (svc.openApp(name)) "Opened $name." else null
            }
        }

        // ---- tap something by its visible label (anything that sends, pays or deletes goes through the confirming agent loop)
        Regex("^(tap|click|press|select) (on )?(the )?(.+)$").find(g)?.let { m ->
            val label = m.groupValues[4]
            if (Regex("(?i)\\b(send|pay|buy|purchase|order|checkout|transfer|delete|remove|submit|post|reply|share|call|uninstall|unsubscribe)\\b").containsMatchIn(label)) return null
            val read = svc.readScreen(160) ?: return null
            if (ControlService.BLOCKED_PACKAGES.containsMatchIn(read.pkg)) return null
            val hits = read.nodes.filter { it.label.isNotBlank() && !it.editable && norm(it.label).let { l -> l == label || l.contains(label) } }
            val best = hits.minByOrNull { Math.abs(it.label.length - label.length) } ?: return null
            return if (svc.clickNode(best.info)) "Tapped ${best.label.take(30)}." else null
        }
        return null
    }

    /** Opens a settings screen/panel, finds the switch next to [labelRx], and flips it if it isn't already in the [desired] state. */
    private suspend fun openAndToggle(svc: ControlService, action: String, labelRx: Regex, desired: Boolean?, name: String): String? {
        try {
            svc.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            return null
        }
        for (attempt in 0 until 5) {
            delay(if (attempt == 0) 1100L else 600L)
            val read = svc.readScreen(160) ?: continue
            val label = read.nodes.firstOrNull { labelRx.containsMatchIn(it.label.trim()) } ?: continue
            // the switch is the checkable element on the same row (or the labelled element itself)
            val cy = label.bounds.centerY()
            val toggle = read.nodes.filter { (it.checkable || it.cls.contains("Switch", true)) && Math.abs(it.bounds.centerY() - cy) <= 90 }
                .minByOrNull { Math.abs(it.bounds.centerX() - label.bounds.right) }
                ?: (if (label.checkable) label else null)
                ?: (if (label.clickable) label else null)
                ?: continue
            if (desired != null && toggle.checkable && toggle.checked == desired) {
                return "$name is already ${if (desired) "on" else "off"}."
            }
            if (!svc.clickNode(toggle.info)) continue
            delay(500)
            return if (desired == null) "Toggled $name." else "$name ${if (desired) "on" else "off"}."
        }
        return null
    }
}
