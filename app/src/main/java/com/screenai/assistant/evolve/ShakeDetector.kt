package com.screenai.assistant.evolve

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/** Three firm shakes inside ~1.2 seconds fire [onShake] once (then a 3 s cool-down). Uses the accelerometer, no permission needed. */
class ShakeDetector(private val onShake: () -> Unit) : SensorEventListener {
    private var manager: SensorManager? = null
    private var hits = 0
    private var firstHitAt = 0L
    private var lastHitAt = 0L
    private var coolDownUntil = 0L

    fun start(context: Context): Boolean {
        val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        manager = sm
        return sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        manager?.unregisterListener(this)
        manager = null
        hits = 0
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.values.size < 3) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        if (g < 2.6f) return
        val now = SystemClock.elapsedRealtime()
        if (now < coolDownUntil) return
        if (now - lastHitAt < 200) return
        lastHitAt = now
        if (hits == 0 || now - firstHitAt > 1200) {
            hits = 1
            firstHitAt = now
            return
        }
        hits++
        if (hits >= 3) {
            hits = 0
            coolDownUntil = now + 3000
            onShake()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
