package com.safestep.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Watches how much light there is, and says when it is dark enough that the
 * phone light would help.
 *
 * Only a change is reported, never a stream of readings: dark enough for four
 * seconds means "dark", and bright for twelve seconds means "bright" again.
 * The gap between those two is deliberate — a passing shadow, a headlight or
 * a shop doorway must not make the torch blink on and off while somebody is
 * walking.
 */
class AutoTorch(context: Context, private val onDarkChange: (Boolean) -> Unit) {

    private val app = context.applicationContext
    private val manager =
        app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val main = Handler(Looper.getMainLooper())

    private var running = false
    private var dark = false
    private var dimSince = 0L
    private var brightSince = 0L

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val lux = event.values.getOrNull(0) ?: return
            val now = System.currentTimeMillis()

            when {
                lux <= DARK_LUX -> {
                    brightSince = 0L
                    if (dimSince == 0L) dimSince = now
                    if (!dark && now - dimSince >= DARK_MS) publish(true)
                }

                lux >= BRIGHT_LUX -> {
                    dimSince = 0L
                    if (brightSince == 0L) brightSince = now
                    if (dark && now - brightSince >= BRIGHT_MS) publish(false)
                }

                // In between is not a decision: the torch keeps doing what it
                // was doing until the light clearly changes.
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    /** True while the sensor says it is dark. */
    fun isDark(): Boolean = dark

    /** Starts watching. Does nothing on a phone with no light sensor. */
    fun start() {
        if (running) return
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        running = true
        dimSince = 0L
        brightSince = 0L
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stop() {
        if (!running) return
        running = false
        manager?.unregisterListener(listener)
        dimSince = 0L
        brightSince = 0L
    }

    private fun publish(isDark: Boolean) {
        dark = isDark
        main.post { if (running) onDarkChange(isDark) }
    }

    companion object {
        /**
         * A dark street, a tunnel, or a room at night: about 20 lux. A road
         * lit only by a distant street lamp measures around this, and it is
         * exactly where a little light helps.
         */
        private const val DARK_LUX = 20f

        /** Daylight again, with room to spare, so it does not flicker. */
        private const val BRIGHT_LUX = 60f

        /** Dark for this long before the light comes on. */
        private const val DARK_MS = 4_000L

        /** Bright for this long before the light goes off. */
        private const val BRIGHT_MS = 12_000L
    }
}
