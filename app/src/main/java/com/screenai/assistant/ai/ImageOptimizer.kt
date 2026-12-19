package com.screenai.assistant.ai

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Longest edge <= 1280 px, JPEG at 75%, and the source bitmap is freed right away. */
object ImageOptimizer {
    private const val MAX_EDGE = 1280
    private const val QUALITY = 75

    class Optimized(val bytes: ByteArray, val mimeType: String)

    /** Agent vision recovery: longest edge 720 px at JPEG 65 (about 45 KB) so the answer comes back in about a second. */
    fun optimizeForAgent(source: Bitmap): Optimized = optimize(source, 720, 65)

    fun optimize(source: Bitmap, maxEdge: Int = MAX_EDGE, quality: Int = QUALITY): Optimized {
        val longest = max(source.width, source.height)
        val scaled = if (longest > maxEdge) {
            val s = maxEdge.toFloat() / longest
            Bitmap.createScaledBitmap(
                source,
                (source.width * s).roundToInt().coerceAtLeast(1),
                (source.height * s).roundToInt().coerceAtLeast(1),
                true
            )
        } else source
        try {
            val out = ByteArrayOutputStream(256 * 1024)
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return Optimized(out.toByteArray(), "image/jpeg")
        } finally {
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
            if (!source.isRecycled) source.recycle()
        }
    }
}
