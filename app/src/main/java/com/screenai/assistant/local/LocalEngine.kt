package com.screenai.assistant.local

import android.app.ActivityManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Holds AT MOST ONE local model in native memory.
 *  - Switching slots (or going back to the cloud) calls [unload] first, which frees the llama.cpp context and closes the file descriptor.
 *  - Before every load the free RAM is checked with ActivityManager.MemoryInfo:
 *      Qwen 3.5 2B / LFM2.5 models: they need roughly their size + 0.5 GB free, else [LowRamException] so the UI can offer "Load Anyway";
 *      1.5B models: availMem > 2.1 GB loads them; 1.5 to 2.1 GB falls back to the 1B Fast slot; below 1.5 GB aborts.
 *  - The .gguf is opened in place from /storage/emulated/0/protoAI/models with use_mmap = true (zero copy); only a content:// file, or a
 *    refused read, falls back to a private copy in filesDir/active_model.gguf.
 *  - This object lives for the whole process, so the model stays in RAM while you move between Settings, Chat and the overlay.
 */
object LocalEngine {
    private const val GB = 1024L * 1024L * 1024L
    private const val BIG_NEEDS = (2.1 * GB).toLong()
    private const val MIN_NEEDS = (1.5 * GB).toLong()
    private const val N_CTX = 2048
    /** 4 threads: the 2 efficiency cores of the Dimensity 6080 would only make the fast cores wait for them. */
    private const val THREADS = 4
    /** Hard ceiling for one local answer (the callers ask for less); keeps replies quick on a phone CPU. */
    private const val MAX_NEW_CAP = 512
    private const val ACTIVE_FILE = "active_model.gguf"
    private const val ACTIVE_MARK = "active_model.src"

    /** Free RAM is below what the model needs; the caller may retry with force = true after asking the owner. */
    class LowRamException(val slot: Slot, val avail: Long, val needed: Long) :
        IllegalStateException("Only ${String.format(java.util.Locale.US, "%.1f", avail / GB.toDouble())} GB of RAM is free and this model wants about ${String.format(java.util.Locale.US, "%.1f", needed / GB.toDouble())} GB.")

    class Loaded(val slot: Slot, val note: String)

    private val mutex = Mutex()
    private val _loaded = kotlinx.coroutines.flow.MutableStateFlow<Slot?>(null)
    /** Observable "which model is in RAM" for the Settings screen and the sidebar. */
    val loaded: kotlinx.coroutines.flow.StateFlow<Slot?> = _loaded
    @Volatile var loadedSlot: Slot? = null
        private set(value) { field = value; _loaded.value = value }
    private var handle = 0L
    /** Strong reference so the descriptor stays open until unload(). */
    private var heldPfd: ParcelFileDescriptor? = null
    private const val TAG = "ProtoAI_LocalLLM"
    private var downgradedAt = 0L

    fun isLoaded(): Boolean = loadedSlot != null

    /** First 4 bytes of the file behind [pfd], read at offset 0 without moving the shared file position. */
    private fun magicOfFd(pfd: ParcelFileDescriptor): String = try {
        val b = ByteArray(4)
        val n = Os.pread(pfd.fileDescriptor, b, 0, 4, 0L)
        if (n == 4) String(b, Charsets.ISO_8859_1) else ""
    } catch (t: Throwable) {
        ""
    }

    fun availMemBytes(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem
    }

    fun gb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f GB", bytes / GB.toDouble())

    private fun unloadLocked() {
        val h = handle
        if (h != 0L) {
            try {
                LlamaNative.cancel(h)
                LlamaNative.free(h)
            } catch (t: Throwable) {
            }
        }
        handle = 0L
        try {
            heldPfd?.close()
        } catch (t: Throwable) {
        }
        heldPfd = null
        loadedSlot = null
        System.gc() // hand the freed native memory back before anything new is loaded
    }

    /**
     * Copies [src] (a file or a content Uri) to filesDir/active_model.gguf. Any cached file of a different model is deleted first;
     * an identical earlier copy (same name, size, date) is reused so a reload doesn't re-copy gigabytes.
     */
    private fun stageModel(context: Context, uri: android.net.Uri, problems: MutableList<String>): File? {
        try {
            val src = LocalModels.resolvePath(context, uri)?.takeIf { it.exists() && it.canRead() }
            val name = LocalModels.displayName(context, uri)
            val size = if (src != null) src.length() else LocalModels.sizeBytes(context, uri)
            val mark = "$name|$size|${src?.lastModified() ?: 0L}"
            val dest = File(context.filesDir, ACTIVE_FILE)
            val markFile = File(context.filesDir, ACTIVE_MARK)
            if (dest.exists() && markFile.exists() && markFile.readText() == mark && dest.length() == size && size > 0 && LocalModels.magicOf(dest) == "GGUF") {
                Log.i(TAG, "reusing staged copy of $name")
                return dest
            }
            dest.delete()
            markFile.delete()
            if (size > 0 && context.filesDir.usableSpace < size + 256L * 1024 * 1024) {
                problems.add("not enough storage to stage ${size / (1024 * 1024)} MB (free ${context.filesDir.usableSpace / (1024 * 1024)} MB)")
                return null
            }
            val input = if (src != null) src.inputStream() else context.contentResolver.openInputStream(uri)
            if (input == null) {
                problems.add("can't open the model file to copy it")
                return null
            }
            input.use { ins -> dest.outputStream().use { out -> ins.copyTo(out, 1 shl 20) } }
            if (LocalModels.magicOf(dest) != "GGUF") {
                dest.delete()
                problems.add("$name is not a GGUF file (it doesn't start with \"GGUF\"); re-download it")
                return null
            }
            if (size > 0 && dest.length() != size) {
                dest.delete()
                problems.add("the copy of $name is incomplete (${dest.length()} of $size bytes)")
                return null
            }
            markFile.writeText(mark)
            Log.i(TAG, "staged $name -> ${dest.path} (${dest.length()} bytes)")
            return dest
        } catch (t: Throwable) {
            problems.add("copy failed: ${t.message}")
            runCatching { File(context.filesDir, ACTIVE_FILE).delete(); File(context.filesDir, ACTIVE_MARK).delete() }
            return null
        }
    }

    /** Frees the native model and returns its RAM to Android. Safe to call at any time. */
    suspend fun unload() {
        mutex.withLock { withContext(Dispatchers.IO) { unloadLocked() } }
    }

    fun cancelGeneration() {
        val h = handle
        if (h != 0L) runCatching { LlamaNative.cancel(h) }
    }

    /** Makes sure [wanted] (or the low-RAM substitute) is the one loaded model. Failure messages are user-readable. */
    suspend fun ensureLoaded(context: Context, wanted: Slot, force: Boolean = false): Result<Loaded> = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (!LlamaNative.available) {
                    return@withContext Result.failure(IllegalStateException("The local AI engine isn't part of this build (libllama_jni.so is missing, or this isn't an arm64 phone)."))
                }
                var target = wanted
                if (!LocalModels.isConfigured(context, target)) {
                    return@withContext Result.failure(IllegalStateException("No file chosen for the ${target.key} model. Pick it in Settings > Local Offline Models."))
                }
                val current = loadedSlot
                if (current == target) return@withContext Result.success(Loaded(target, ""))
                // after a low-RAM downgrade keep the 1B model for a minute instead of thrashing load/unload
                if (!force && current == Slot.FAST && (target == Slot.GENERAL || target == Slot.CODER) && System.currentTimeMillis() - downgradedAt < 60_000) {
                    return@withContext Result.success(Loaded(Slot.FAST, "Low RAM: using the fast 1B model."))
                }
                // STRICT SINGLE-MODEL RULE: release the old model before measuring RAM or loading anything else.
                unloadLocked()

                var note = ""
                val avail = availMemBytes(context)
                if (force) {
                    // the owner already said "Load Anyway"
                } else if (target != Slot.GENERAL && target != Slot.CODER) {
                    // Qwen 3.5 / LFM2.5 / Gemma: needs about its own size plus 0.5 GB of free RAM
                    val need = (target.ramMb + 500L) * 1024L * 1024L
                    if (avail < need) return@withContext Result.failure(LowRamException(target, avail, need))
                } else {
                    if (avail > BIG_NEEDS) {
                        // enough room for the 1.5B model
                    } else if (avail >= MIN_NEEDS) {
                        if (LocalModels.isConfigured(context, Slot.FAST)) {
                            target = Slot.FAST
                            downgradedAt = System.currentTimeMillis()
                            note = "Only ${gb(avail)} of RAM is free, so I switched to the lightweight Gemma 1B model."
                        } else {
                            return@withContext Result.failure(IllegalStateException("Only ${gb(avail)} of RAM is free, which is too little for the 1.5B model, and no Fast (Gemma 1B) file is set. Close some apps or pick a Fast model in Settings."))
                        }
                    } else {
                        return@withContext Result.failure(IllegalStateException("Not enough free RAM for a local model (${gb(avail)} free, need 1.5 GB). Close some apps, or say 'go global' to use Gemini."))
                    }
                }

                val uri = LocalModels.uri(context, target)
                    ?: return@withContext Result.failure(IllegalStateException("No file chosen for the ${target.key} model."))
                val problems = ArrayList<String>()
                var h = 0L

                // Tier 1: zero-copy. Open the file IN PLACE and let the kernel page the read-only weights from flash (use_mmap = true),
                // so a 2.8 GB model costs almost no heap. Needs a real path the app may read (All-files access).
                val file = LocalModels.resolvePath(context, uri)
                var needCopy = false
                if (file != null && file.exists() && file.canRead()) {
                    Log.i(TAG, "tier1 in place: ${file.path}")
                    val magic = LocalModels.magicOf(file)
                    if (magic != "GGUF") {
                        problems.add("${file.name} is not a GGUF file (starts with \"${magic.filter { it.isLetterOrDigit() }}\"); re-download it")
                    } else {
                        h = LlamaNative.load(file.path, N_CTX, THREADS, true)
                        if (h == 0L) {
                            val e1 = LlamaNative.lastError()
                            problems.add("mmap load failed: $e1")
                            // same path, plain reads instead of mmap (some storage layers refuse mmap of big files); no copying yet
                            h = LlamaNative.load(file.path, N_CTX, THREADS, false)
                            if (h == 0L) {
                                val e2 = LlamaNative.lastError()
                                problems.add("plain load failed: $e2")
                                needCopy = Regex("(?i)mmap|read|permission|denied|open|i/o|no such").containsMatchIn(e1 + " " + e2) &&
                                    !Regex("(?i)unknown model architecture|unsupported|invalid magic").containsMatchIn(e1 + " " + e2)
                            }
                        }
                    }
                } else {
                    problems.add(if (file == null) "couldn't work out the real file path" else "path ${file.path} isn't readable (allow All files access in Settings)")
                    needCopy = true
                }

                // Tier 2: private copy (filesDir/active_model.gguf). Only for content:// files with no usable path, or when the in-place read was refused.
                if (h == 0L && needCopy) {
                    val staged = stageModel(context, uri, problems)
                    if (staged != null) {
                        h = LlamaNative.load(staged.path, N_CTX, THREADS, false)
                        if (h == 0L) problems.add("copy load failed: ${LlamaNative.lastError()}")
                    }
                }

                // Tier 3: an open ParcelFileDescriptor. A strong reference is kept until unload() so the GC can't close it.
                if (h == 0L && needCopy && (problems.none { it.contains("not a GGUF") })) {
                    val pfd = try {
                        context.contentResolver.openFileDescriptor(uri, "r")
                    } catch (t: Throwable) {
                        problems.add("can't open the file descriptor: ${t.message}")
                        null
                    }
                    if (pfd != null) {
                        val magic = magicOfFd(pfd)
                        Log.i(TAG, "tier3 fd=${pfd.fd} size=${pfd.statSize} magic=$magic")
                        if (magic.isNotEmpty() && magic != "GGUF") {
                            runCatching { pfd.close() }
                            problems.add("the file is not a GGUF model (starts with \"${magic.filter { it.isLetterOrDigit() }}\")")
                        } else {
                            h = LlamaNative.load("/proc/self/fd/${pfd.fd}", N_CTX, THREADS, false)
                            if (h == 0L) {
                                problems.add("file descriptor failed: ${LlamaNative.lastError()}")
                                runCatching { pfd.close() }
                            } else {
                                heldPfd = pfd
                            }
                        }
                    }
                }
                
                if (h == 0L) {
                    val msg = "Couldn't load the ${target.key} model: " + problems.joinToString("; ")
                    Log.e(TAG, msg)
                    return@withContext Result.failure(IllegalStateException(msg.take(600)))
                }
                handle = h
                loadedSlot = target
                Result.success(Loaded(target, note))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                unloadLocked()
                Result.failure(t)
            }
        }
    }

    /** Runs one generation on the already loaded model (call [ensureLoaded] first). */
    suspend fun generate(messages: List<Pair<String, String>>, maxNew: Int, temp: Float, jsonStop: Boolean = false): Result<String> = mutex.withLock {
        withContext(Dispatchers.Default) {
            try {
                val h = handle
                if (h == 0L) return@withContext Result.failure(IllegalStateException("No local model is loaded."))
                val smart = loadedSlot?.noThink == true
                val msgs = if (smart && jsonStop && messages.isNotEmpty() && messages.last().first == "user") {
                    // JSON screen-control / routing: tell Qwen 3.5 not to think
                    messages.dropLast(1) + (messages.last().first to (messages.last().second + "\n/no_think"))
                } else messages
                val bytes = LlamaNative.generate(
                    h,
                    msgs.map { it.first }.toTypedArray(),
                    msgs.map { it.second }.toTypedArray(),
                    maxNew.coerceIn(16, MAX_NEW_CAP),
                    temp,
                    jsonStop,
                    smart
                ) ?: return@withContext Result.failure(IllegalStateException("The local model returned nothing."))
                Result.success(stripThink(String(bytes, Charsets.UTF_8)))
            } catch (e: CancellationException) {
                cancelGeneration()
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    private val THINK_BLOCK = Regex("(?s)<think>.*?</think>")

    /** Removes <think>...</think> blocks (and a dangling opener) so they are never shown, spoken or parsed as JSON. */
    fun stripThink(raw: String): String {
        var t = THINK_BLOCK.replace(raw, "")
        val open = t.indexOf("<think>")
        if (open >= 0) t = t.substring(0, open)
        return t.replace("</think>", "").trim()
    }
}
