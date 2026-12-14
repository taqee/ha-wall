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
 * Ambient light sensor, two jobs:
 *  1. Keeps [AppState.lux] current and calls [onSignificantChange] when the light changes noticeably
 *     (>30 % and >5 lx, at most every 30 s), for HA's Light Level sensor.
 *  2. Hand-wave wake ([onWave], optional): a hand passing over the sensor makes the light drop sharply
 *     and come back within ~1 s. Room lights switching off or clouds drop and *stay* low, so they don't
 *     count. Only checked while the screen is off (the backlight can disturb the reading when it's on).
 *
 * The light sensor is "on change": it only reports when the value moves, so a fast rate costs ~nothing.
 */
class LightMonitor(
    context: Context,
    private val waveEnabled: () -> Boolean,
    private val screenOff: () -> Boolean,
    private val onWave: () -> Unit,
    private val onSignificantChange: () -> Unit,
) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
    private var lastSentLux = -1f
    private var lastSentAt = 0L

    // wave detection
    private var baseline = -1f      // "normal" room light
    private var dropAt = 0L         // when the current dip started, 0 = no dip
    private var lastWave = 0L

    fun start() {
        sensor ?: return
        // ~50 ms max rate, no batching, so a 0.3 s hand pass is seen.
        sm.registerListener(this, sensor, 50_000)
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        val lux = event.values.firstOrNull() ?: return
        AppState.lux = lux
        val now = SystemClock.elapsedRealtime()
        detectWave(lux, now)

        val diff = abs(lux - lastSentLux)
        val significant = lastSentLux < 0 || (diff > 5f && diff > 0.3f * max(lastSentLux, 1f))
        if (significant && now - lastSentAt >= REPORT_INTERVAL_MS) {
            lastSentLux = lux
            lastSentAt = now
            onSignificantChange()
        }
    }

    private fun detectWave(lux: Float, now: Long) {
        if (baseline < 0) { baseline = lux; return }
        val inDip = dropAt != 0L
        when {
            // Start of a dip: light fell to under 40 % of normal.
            !inDip && baseline >= MIN_BASELINE_LUX && lux < baseline * DROP_RATIO -> dropAt = now

            // Light came back within the window → that was a hand.
            inDip && lux >= baseline * RECOVER_RATIO -> {
                val dur = now - dropAt
                dropAt = 0L
                if (dur <= WAVE_MAX_MS && now - lastWave > COOLDOWN_MS && waveEnabled() && screenOff()) {
                    lastWave = now
                    onWave()
                }
            }

            // Stayed dark too long → lights were switched off; that's the new normal.
            inDip && now - dropAt > WAVE_MAX_MS -> { dropAt = 0L; baseline = lux }

            // No dip: follow slow changes (sunset), jump straight up when lights come on.
            !inDip -> baseline = if (lux > baseline) lux else baseline * 0.9f + lux * 0.1f
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val REPORT_INTERVAL_MS = 30_000L
        private const val DROP_RATIO = 0.4f
        private const val RECOVER_RATIO = 0.7f
        private const val WAVE_MAX_MS = 1_200L
        private const val COOLDOWN_MS = 3_000L
        /** Below this the room is too dark to see a hand (the camera can't either). */
        private const val MIN_BASELINE_LUX = 3f
    }
}
