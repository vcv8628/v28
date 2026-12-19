package com.screenai.assistant.sched

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager

/**
 * Wakes the screen and gets out of the way. It is portrait-only (so a sideways phone never rotates the lock screen), turns the
 * screen on over the keyguard, holds a 5-second wake lock, and finishes itself after 400 ms so it never covers the PIN pad.
 * On a swipe-only lock screen it also asks Android to dismiss the keyguard; with a PIN it does not (that would just show the
 * PIN pad underneath this window, and ControlService types the PIN itself right after).
 */
class WakeActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "ProtoAI:wakeactivity")
                .apply { acquire(5000L) }
        } catch (t: Throwable) {
        }
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked && !km.isDeviceSecure && Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, null)
        }
        handler.postDelayed({ if (!isFinishing) finish() }, 400L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (t: Throwable) {
        }
        wakeLock = null
        super.onDestroy()
    }
}
