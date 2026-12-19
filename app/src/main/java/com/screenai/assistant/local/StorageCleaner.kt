package com.screenai.assistant.local

import android.content.Context
import java.io.File

/**
 * Models are opened in place (mmap) from /storage/emulated/0/protoAI/models, so no .gguf should ever live in the app's private
 * storage. This removes leftover copies from older versions (and the staged-copy fallback) from filesDir and cacheDir.
 */
object StorageCleaner {
    private fun walk(dir: File?, out: MutableList<File>, depth: Int = 0) {
        if (dir == null || depth > 3) return
        val list = try { dir.listFiles() } catch (t: Throwable) { null } ?: return
        for (f in list) {
            if (f.isDirectory) walk(f, out, depth + 1)
            else if (f.name.endsWith(".gguf", true) || f.name.endsWith(".gguf.part", true) || f.name.endsWith(".gguf.src", true)) out.add(f)
        }
    }

    private fun leftovers(c: Context): List<File> {
        val out = ArrayList<File>()
        walk(c.filesDir, out)
        walk(c.cacheDir, out)
        return out
    }

    /** Bytes currently used by leftover model copies. */
    fun cachedBytes(c: Context): Long = leftovers(c).sumOf { runCatching { it.length() }.getOrDefault(0L) }

    /** Deletes the leftovers and returns the number of bytes freed. */
    fun purge(c: Context): Long {
        var freed = 0L
        for (f in leftovers(c)) {
            val n = runCatching { f.length() }.getOrDefault(0L)
            if (runCatching { f.delete() }.getOrDefault(false)) freed += n
        }
        return freed
    }
}
