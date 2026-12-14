package com.taqi.hawall

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.max

/**
 * Listens to the ambient light sensor (low rate) and keeps [AppState.lux] current.
 * Calls [onSignificantChange] only when the light changes noticeably, at most every
 * [MIN_INTERVAL_MS], so HA isn't flooded by flicker. Normal heartbeats carry the latest value anyway.
 */
class LightMonitor(context: Context, private val onSignificantChange: () -> Unit) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
    private var lastSentLux = -1f
    private var lastSentAt = 0L

    fun start() {
        sensor ?: return
        // ~1 Hz, batched up to 5 s so the CPU can stay asleep between readings.
        sm.registerListener(this, sensor, 1_000_000, 5_000_000)
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        val lux = event.values.firstOrNull() ?: return
        AppState.lux = lux
        val now = SystemClock.elapsedRealtime()
        // "Noticeable" = more than 30 % and more than 5 lx away from the last value sent.
        val diff = abs(lux - lastSentLux)
        val significant = lastSentLux < 0 || (diff > 5f && diff > 0.3f * max(lastSentLux, 1f))
        if (significant && now - lastSentAt >= MIN_INTERVAL_MS) {
            lastSentLux = lux
            lastSentAt = now
            onSignificantChange()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val MIN_INTERVAL_MS = 30_000L
    }
}
