package com.screenai.assistant.control

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.screenai.assistant.ai.AiRouter
import com.screenai.assistant.ai.ImageOptimizer
import com.screenai.assistant.ai.JsonUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Helpers for the 4-tier action healer used by the agent loop:
 *  Tier 1 exact text / contentDescription, Tier 2 resource-id and clickable-parent / centre-tap fallback,
 *  Tier 3 the messaging "Send guarantee", Tier 4 vision coordinate recovery.
 */

private val MESSAGING_PKG = Regex("(?i)(whatsapp|telegram|messag|signal|instagram|snapchat|viber|discord|slack|teams|\\.sms|\\.mms|wechat|line|hike|truecaller|chat)")
private val NOT_SEND_ID = Regex("(?i)(voice|attach|record|mic|camera|audio|emoji|sticker|gif)")

fun isMessagingPackage(pkg: String): Boolean = MESSAGING_PKG.containsMatchIn(pkg)

private fun AccessibilityNodeInfo.allNodes(out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
    if (out.size > 600 || depth > 40) return
    out.add(this)
    for (i in 0 until childCount) {
        val c = getChild(i) ?: continue
        c.allNodes(out, depth + 1)
    }
}

private fun ControlService.treeNodes(): List<AccessibilityNodeInfo> {
    val list = ArrayList<AccessibilityNodeInfo>()
    try {
        rootInActiveWindow?.allNodes(list)
    } catch (t: Throwable) {
        // a window that vanished mid-walk simply yields fewer nodes
    }
    return list
}

/** Tier 2: when ACTION_CLICK fails everywhere up the parent chain, tap the centre of the node's bounds. */
suspend fun ControlService.tapNodeCenter(node: AccessibilityNodeInfo): Boolean {
    return try {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) false else tapAt(r.exactCenterX(), r.exactCenterY())
    } catch (t: Throwable) {
        false
    }
}

/** Tier 1 then Tier 2: the Send button by its text / description, then by a view id containing "send". */
fun ControlService.findSendButton(): AccessibilityNodeInfo? {
    val nodes = treeNodes()
    // Tier 1: exact label
    nodes.firstOrNull { n ->
        n.isVisibleToUser &&
            (n.text?.toString()?.trim().equals("send", true) || n.contentDescription?.toString()?.trim().equals("send", true))
    }?.let { return it }
    // Tier 2: resource id (WhatsApp "send", Telegram "send_button"/"chat_send", SMS "send_message_button_icon" ...)
    return nodes.firstOrNull { n ->
        val id = n.viewIdResourceName.orEmpty().substringAfterLast('/')
        n.isVisibleToUser && id.contains("send", true) && !NOT_SEND_ID.containsMatchIn(id)
    }
}

/** True while an editable field still holds (the start of) the text that was typed. */
fun ControlService.inputStillHas(text: String): Boolean {
    val probe = text.trim().take(18)
    if (probe.isBlank()) return false
    return treeNodes().any { n ->
        n.isEditable && !n.isPassword && (n.text?.toString().orEmpty().contains(probe))
    }
}

/** True when a visible Send control exists (used to recognise a chat composer in unknown apps). */
fun ControlService.hasSendControl(): Boolean = findSendButton() != null

/** Compressed screenshot of the current screen, or null when the platform can't provide one. */
suspend fun ControlService.captureCompressedScreen(): ImageOptimizer.Optimized? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    val done = CompletableDeferred<Bitmap?>()
    try {
        takeScreenshot(
            android.view.Display.DEFAULT_DISPLAY,
            java.util.concurrent.Executors.newSingleThreadExecutor(),
            object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        result.hardwareBuffer.close()
                        done.complete(soft)
                    } catch (t: Throwable) {
                        done.complete(null)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    done.complete(null)
                }
            }
        )
    } catch (t: Throwable) {
        return null
    }
    val bmp = withTimeoutOrNull(4000L) { done.await() } ?: return null
    return try { ImageOptimizer.optimizeForAgent(bmp) } catch (t: Throwable) { null }
}

/** Result of a vision recovery: a screen coordinate plus what the model says it is tapping. */
class VisionTap(val x: Float, val y: Float, val label: String)

/**
 * Tier 4: send a compressed screenshot plus the UI tree to Gemini Vision and ask for `tap_xy` (0–1000 normalised).
 * Only used when the request lands on the cloud model; a local text-only model can't look at pictures.
 */
suspend fun ControlService.visionRecover(goal: String, uiTree: String, lastFailure: String): VisionTap? {
    if (AiRouter.route(this, AiRouter.Origin.CONTROL) !is AiRouter.Route.Cloud) return null
    val shot = captureCompressedScreen() ?: return null
    val dm = resources.displayMetrics
    val prompt = "Goal: $goal\nThe last action did not work: $lastFailure\n" +
        "UI tree (may be incomplete):\n${uiTree.take(2500)}\n\n" +
        "Look at the screenshot. Find the single control to tap next (a popup button, a custom widget, a send icon). " +
        "Reply ONLY with JSON: {\"tap_xy\":[x,y],\"label\":\"what it is\"} where x and y are 0-1000 across the screenshot (0,0 top-left). " +
        "If nothing sensible can be tapped reply {\"tap_xy\":null,\"label\":\"\"}."
    val reply = AiRouter.client(this, AiRouter.Origin.CONTROL).generate(
        prompt = prompt,
        system = "You are the vision recovery module of a phone agent. Answer with strict JSON only.",
        image = shot.bytes,
        mimeType = shot.mimeType,
        maxOutputTokens = 120,
        needsScreen = true,
        jsonReply = true,
        readTimeoutMs = 20_000
    ).getOrNull() ?: return null
    val obj = JsonUtil.obj(reply) ?: return null
    val arr = obj.optJSONArray("tap_xy") ?: return null
    if (arr.length() < 2) return null
    val nx = arr.optDouble(0, -1.0)
    val ny = arr.optDouble(1, -1.0)
    if (nx !in 0.0..1000.0 || ny !in 0.0..1000.0) return null
    return VisionTap((nx / 1000.0 * dm.widthPixels).toFloat(), (ny / 1000.0 * dm.heightPixels).toFloat(), obj.optString("label"))
}

/** Small pause helper so callers read naturally. */
suspend fun settle(ms: Long = 900L) = delay(ms)
