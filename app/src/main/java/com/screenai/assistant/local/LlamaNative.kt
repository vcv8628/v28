package com.screenai.assistant.local

/**
 * JNI bridge to llama.cpp (libllama_jni.so, built from app/src/main/cpp, arm64-v8a only).
 * Only [LocalEngine] calls this, and it guarantees that at most ONE handle exists at any time.
 */
object LlamaNative {
    @Volatile
    var available: Boolean = false
        private set

    init {
        available = try {
            System.loadLibrary("llama_jni")
            true
        } catch (t: Throwable) {
            false
        }
    }

    /** Loads a .gguf from [path] (read into RAM, no mmap). Returns 0 on failure; see [lastError]. */
    external fun load(path: String, nCtx: Int, threads: Int, useMmap: Boolean): Long
    external fun lastError(): String
    external fun cancel(handle: Long)
    external fun free(handle: Long)

    /** Applies the model's chat template to (role, content) pairs and returns the reply as UTF-8 bytes. */
    external fun generate(handle: Long, roles: Array<String>, contents: Array<String>, maxNew: Int, temp: Float, jsonStop: Boolean, noThink: Boolean): ByteArray?
}
