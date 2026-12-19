package com.screenai.assistant

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.BatteryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The J.A.R.V.I.S. voice clips from the bundled "openpeon-jarvis" pack (assets/jarvis_voice/sounds, CC-BY-NC-4.0).
 * Each category plays in a shuffled order and never repeats a clip until all of them have been used.
 * [playAndAwait] returns only when the clip has finished, so the microphone is reopened after it, never during it.
 */
object JarvisSoundboard {
    enum class Category(val prefix: String) {
        SESSION_START("session_start"),
        ACKNOWLEDGE("acknowledge"),
        COMPLETE("complete"),
        ERROR("error"),
        INPUT("input"),
        RESOURCE("resource"),
        SPAM("spam")
    }

    private const val DIR = "jarvis_voice/sounds"
    private var app: Context? = null
    private val bags = HashMap<Category, ArrayDeque<String>>()
    private val lastPlayed = HashMap<Category, String>()
    private var files: Map<Category, List<String>>? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var current: MediaPlayer? = null
    private var lastResourceWarning = 0L

    /** True while a clip is playing. The listener stays closed while this is true. */
    @Volatile var isPlaying = false
        private set

    fun init(context: Context) {
        if (app == null) app = context.applicationContext
    }

    /** Reads the clip names from the assets folder, so the pack can have any number of clips per category. */
    private fun library(): Map<Category, List<String>> {
        files?.let { return it }
        val ctx = app ?: return emptyMap()
        val all = try { ctx.assets.list(DIR)?.toList().orEmpty() } catch (t: Throwable) { emptyList() }
        val map = Category.values().associateWith { c ->
            all.filter { it.startsWith(c.prefix + "_") && it.endsWith(".mp3") && it.removePrefix(c.prefix + "_").removeSuffix(".mp3").toIntOrNull() != null }
        }
        files = map
        return map
    }

    private fun next(category: Category): String? {
        val list = library()[category].orEmpty()
        if (list.isEmpty()) return null
        val bag = bags.getOrPut(category) { ArrayDeque() }
        if (bag.isEmpty()) {
            val shuffled = list.shuffled().toMutableList()
            // don't start a new round with the clip that ended the last one
            if (shuffled.size > 1 && shuffled.first() == lastPlayed[category]) shuffled.add(shuffled.removeAt(0))
            bag.addAll(shuffled)
        }
        val pick = bag.removeFirst()
        lastPlayed[category] = pick
        return pick
    }

    fun stop() {
        isPlaying = false
        val p = current
        current = null
        try {
            p?.stop()
        } catch (t: Throwable) {
        }
        try {
            p?.release()
        } catch (t: Throwable) {
        }
    }

    /** Plays one random clip of [category] and suspends until it has finished (or failed, or was cancelled). */
    suspend fun playAndAwait(category: Category) {
        val ctx = app ?: return
        val name = next(category) ?: return
        stop()
        val player = MediaPlayer()
        try {
            val afd = ctx.assets.openFd("$DIR/$name")
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            current = player
            isPlaying = true
            // 25 s is far longer than any clip; it only guards against a player that never reports completion
            withTimeoutOrNull(25_000L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    player.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                    player.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); true }
                    player.setOnPreparedListener { it.start() }
                    cont.invokeOnCancellation { runCatching { player.stop() } }
                    try {
                        player.prepareAsync()
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
        } catch (t: Throwable) {
            // a missing or unreadable clip is simply skipped
        } finally {
            if (current === player) current = null
            isPlaying = false
            try {
                player.release()
            } catch (t: Throwable) {
            }
        }
    }

    private fun fire(category: Category): Job = scope.launch { playAndAwait(category) }

    fun playSessionStart() = fire(Category.SESSION_START)
    fun playAcknowledge() = fire(Category.ACKNOWLEDGE)
    fun playComplete() = fire(Category.COMPLETE)
    fun playError() = fire(Category.ERROR)
    fun playInputNeeded() = fire(Category.INPUT)
    fun playResourceWarning() = fire(Category.RESOURCE)
    fun playSpamWarning() = fire(Category.SPAM)

    /** True when free RAM is under about 900 MB or the battery is under 10% and not charging. Rate-limited to once per 10 minutes. */
    fun resourcesCritical(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastResourceWarning < 10 * 60_000L) return false
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val lowRam = mi.availMem < 900L * 1024 * 1024
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val lowBattery = level >= 0 && scale > 0 && (level * 100 / scale) < 10 && !charging
        val critical = lowRam || lowBattery
        if (critical) lastResourceWarning = now
        return critical
    }
}
