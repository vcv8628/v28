package com.screenai.assistant.overlay

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.screenai.assistant.CrashLogger

/** Invisible activity: asks Android for a one-time screen-capture OK, then hands it to ScreenCaptureService. */
class CaptureActivity : ComponentActivity() {

    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        try {
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                val intent = Intent(this, ScreenCaptureService::class.java)
                    .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    .putExtra(ScreenCaptureService.EXTRA_DATA, data)
                ContextCompat.startForegroundService(this, intent)
            } else {
                CaptureBus.emit(CaptureBus.Result.Failure("Screen capture was cancelled."))
            }
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            CaptureBus.emit(CaptureBus.Result.Failure("Couldn't start capture: ${t.message}"))
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            launcher.launch(mpm.createScreenCaptureIntent())
        } catch (t: Throwable) {
            CrashLogger.write(this, t)
            CaptureBus.emit(CaptureBus.Result.Failure("Screen capture isn't available: ${t.message}"))
            finish()
        }
    }
}
