package com.screenai.assistant.overlay

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.screenai.assistant.Channels
import com.screenai.assistant.CrashLogger
import com.screenai.assistant.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Grabs ONE frame, then stops the projection, frees every buffer and stops itself. */
class ScreenCaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val thread = HandlerThread("screenai-capture").also { it.start() }
    private val handler = Handler(thread.looper)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null) {
            CaptureBus.emit(CaptureBus.Result.Failure("Capture could not start."))
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            Channels.ensure(this)
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            CaptureBus.emit(CaptureBus.Result.Failure("Android blocked screen capture: ${t.message}"))
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch { capture(resultCode, data) }
        return START_NOT_STICKY
    }

    private suspend fun capture(resultCode: Int, data: Intent) {
        var projection: MediaProjection? = null
        var reader: ImageReader? = null
        var display: VirtualDisplay? = null
        try {
            delay(450) // let the consent dialog and the bubble disappear from the frame
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("Screen capture was not granted.")
            projection = p

            val (w, h, dpi) = captureSize()
            val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader = r
            // Android 14+ requires a callback to be registered before the display is created.
            p.registerCallback(object : MediaProjection.Callback() {}, handler)

            val frame = CompletableDeferred<Bitmap>()
            r.setOnImageAvailableListener({ ir ->
                if (!frame.isCompleted) {
                    var image: Image? = null
                    try {
                        image = ir.acquireLatestImage()
                        if (image != null) frame.complete(toBitmap(image, w, h))
                    } catch (t: Throwable) {
                        frame.completeExceptionally(t)
                    } finally {
                        image?.close()
                    }
                }
            }, handler)

            display = p.createVirtualDisplay(
                "screenai-capture", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, handler
            )

            val bitmap = withTimeout(6_000) { frame.await() }
            CaptureBus.emit(CaptureBus.Result.Success(bitmap))
        } catch (e: TimeoutCancellationException) {
            CaptureBus.emit(CaptureBus.Result.Failure("The screen didn't produce a picture. Try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            CaptureBus.emit(CaptureBus.Result.Failure(t.message ?: "Screen capture failed."))
        } finally {
            runCatching { display?.release() }
            runCatching { reader?.setOnImageAvailableListener(null, null) }
            runCatching { reader?.close() }
            runCatching { projection?.stop() }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }

    /** Capture directly at <= 1280 px on the longest edge so a full-size frame is never held. */
    private fun captureSize(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val width: Int
        val height: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            width = b.width()
            height = b.height()
        } else {
            val m = resources.displayMetrics
            width = m.widthPixels
            height = m.heightPixels
        }
        val scale = min(1f, 1280f / max(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(2)
        val h = (height * scale).roundToInt().coerceAtLeast(2)
        return Triple(w, h, resources.displayMetrics.densityDpi)
    }

    private fun toBitmap(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * width
        val padded = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
        padded.recycle()
        return cropped
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, Channels.OVERLAY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Reading your screen once…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        scope.cancel()
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val NOTIF_ID = 2002
    }
}
