package com.screenai.assistant.local

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import com.screenai.assistant.Prefs

/**
 * The external .gguf slots. Files stay where the user keeps them; only the URI is stored.
 * [noThink] = a Qwen 3.5 style model: its prompt gets an empty think block so it answers at once instead of reasoning on the CPU.
 */
enum class Slot(
    val key: String, val title: String, val expected: String, val ramMb: Int,
    val short: String, val spoken: String, val repo: String, val noThink: Boolean = false
) {
    QWEN35("qwen35", "Smart (Qwen 3.5 2B, newest Qwen)", "Qwen3.5-2B-Q4_K_M.gguf", 1900, "Qwen 3.5 2B", "Qwen 3.5, 2 billion parameters", "unsloth/Qwen3.5-2B-GGUF", true),
    LFM26("lfm26", "LFM2.5 2.6B (Liquid, quick on CPU)", "LFM2.5-2.6B-Q4_K_M.gguf", 2000, "LFM2.5 2.6B", "Liquid L F M 2.5, 2.6 billion parameters", "LiquidAI/LFM2.5-2.6B-GGUF"),
    LFM12("lfm12", "LFM2.5 1.2B Instruct (very fast, ~731 MB)", "LFM2.5-1.2B-Instruct-Q4_K_M.gguf", 1000, "LFM2.5 1.2B", "Liquid L F M 2.5, 1.2 billion parameters", "LiquidAI/LFM2.5-1.2B-Instruct-GGUF"),
    QWEN35_LITE("qwen35lite", "Qwen 3.5 0.8B (ultra-light)", "Qwen3.5-0.8B-Q4_K_M.gguf", 800, "Qwen 3.5 0.8B", "Qwen 3.5, 0.8 billion parameters", "unsloth/Qwen3.5-0.8B-GGUF", true),
    GENERAL("general", "General (default offline chat and control)", "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf", 1300, "Qwen 2.5 1.5B", "Qwen 2.5, 1.5 billion parameters", "Qwen/Qwen2.5-1.5B-Instruct-GGUF"),
    CODER("coder", "Coder (offline coding)", "Qwen2.5-Coder-1.5B-Instruct-Q4_K_M.gguf", 1300, "Qwen Coder 1.5B", "Qwen 2.5 Coder, 1.5 billion parameters", "Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF"),
    FAST("fast", "Fast (ultra-light, low RAM)", "gemma-3-1b-it-Q4_K_M.gguf", 1000, "Gemma 3 1B", "Gemma 3, 1 billion parameters", "ggml-org/gemma-3-1b-it-GGUF")
}

object LocalModels {
    fun uri(context: Context, slot: Slot): Uri? =
        Prefs.localUri(context, slot.key).takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun isConfigured(context: Context, slot: Slot): Boolean = uri(context, slot) != null

    fun anyConfigured(context: Context): Boolean = Slot.values().any { isConfigured(context, it) }

    fun set(context: Context, slot: Slot, uri: Uri?) {
        Prefs.setLocalUri(context, slot.key, uri?.toString().orEmpty())
    }

    const val MODELS_DIR = "protoAI/models"

    fun modelsDir(): File = File(Environment.getExternalStorageDirectory(), MODELS_DIR)

    /** Best guess of the real file behind [uri]: file:// paths, "primary:..." document ids, or the same file name inside /protoAI/models. */
    fun resolvePath(context: Context, uri: Uri): File? {
        if (uri.scheme == "file") return uri.path?.let { File(it) }
        try {
            if (uri.authority == "com.android.externalstorage.documents") {
                val id = DocumentsContract.getDocumentId(uri)
                val vol = id.substringBefore(':')
                val rel = id.substringAfter(':', "")
                if (rel.isNotEmpty()) {
                    return if (vol.equals("primary", true)) File(Environment.getExternalStorageDirectory(), rel) else File("/storage/$vol/$rel")
                }
            }
        } catch (t: Throwable) {
        }
        val name = displayName(context, uri)
        val guess = File(modelsDir(), name)
        return if (guess.exists()) guess else null
    }

    /** Reads the first 4 bytes of a file: "GGUF" means it is a real model (not a Git-LFS pointer or an HTML error page). */
    fun magicOf(file: File): String = try {
        file.inputStream().use { s ->
            val b = ByteArray(4)
            val n = s.read(b)
            if (n == 4) String(b, Charsets.ISO_8859_1) else ""
        }
    } catch (t: Throwable) {
        ""
    }

    private fun has(n: String, vararg k: String) = k.any { n.contains(it) }
    private fun isQwen35(n: String) = has(n, "qwen3.5", "qwen3_5", "qwen35", "qwen-3.5")

    /** Finds the models inside /storage/emulated/0/protoAI/models and binds them by file path. Returns a status line. */
    fun scanModelsFolder(context: Context): String {
        val dir = modelsDir()
        val files = dir.listFiles()
        if (files == null) {
            return if (dir.exists()) "Can't list ${dir.path}. Allow \"All files access\" for ProtoAI first." else "Folder not found: ${dir.path}"
        }
        val ggufs = files.filter { it.isFile && it.name.endsWith(".gguf", true) }
        if (ggufs.isEmpty()) return "No .gguf files in ${dir.path}"
        val found = ArrayList<String>()
        fun bind(slot: Slot, f: File?) {
            if (f != null) {
                set(context, slot, Uri.fromFile(f))
                found.add("${slot.key}: ${f.name}")
            }
        }
        fun pick(test: (String) -> Boolean) = ggufs.firstOrNull { test(it.name.lowercase()) }
        // Qwen 3.5: the 2B and 0.8B sizes are supported (the 4B is not offered any more)
        bind(Slot.QWEN35, pick { isQwen35(it) && has(it, "2b", "2_0b") && !has(it, "0.8b", "0_8b") })
        bind(Slot.QWEN35_LITE, pick { isQwen35(it) && has(it, "0.8b", "0_8b", "0.6b") })
        bind(Slot.LFM26, pick { has(it, "lfm2.5", "lfm2_5", "lfm25") && has(it, "2.6b", "2_6b") })
        bind(Slot.LFM12, pick { has(it, "lfm2.5", "lfm2_5", "lfm25") && has(it, "1.2b", "1_2b") })
        bind(Slot.CODER, pick { it.contains("coder") })
        bind(Slot.FAST, pick { it.contains("gemma") })
        bind(Slot.GENERAL, pick { it.contains("qwen") && !it.contains("coder") && !isQwen35(it) })
        return if (found.isEmpty()) "Found ${ggufs.size} .gguf file(s) but none named qwen 3.5 (2B / 0.8B), lfm2.5 (2.6B / 1.2B), qwen 2.5, coder or gemma." else "Bound " + found.joinToString(", ")
    }

    fun displayName(context: Context, uri: Uri): String = if (uri.scheme == "file") uri.lastPathSegment.orEmpty() else try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
    } catch (t: Throwable) {
        uri.lastPathSegment.orEmpty().substringAfterLast('/')
    }

    fun sizeBytes(context: Context, uri: Uri): Long = if (uri.scheme == "file") (uri.path?.let { File(it).length() } ?: -1L) else try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    } catch (t: Throwable) {
        -1L
    }

    /** True if the saved permission still lets us open the file. */
    fun readable(context: Context, slot: Slot): Boolean {
        val u = uri(context, slot) ?: return false
        if (u.scheme == "file") return u.path?.let { File(it).canRead() } ?: false
        resolvePath(context, u)?.let { if (it.canRead()) return true }
        return try {
            context.contentResolver.openFileDescriptor(u, "r")?.use { true } ?: false
        } catch (t: Throwable) {
            false
        }
    }
}
