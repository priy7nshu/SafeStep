package com.safestep.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Which way the phone — and so the person holding it — is facing.
 *
 * The map's pointer has to turn with the walker, and the phone's own sensors
 * are the only thing that knows which way that is. The fused rotation sensor
 * is used when the phone has one; a phone without it still gets a compass
 * from its accelerometer and magnetometer.
 *
 * Readings are smoothed on the circle, so a shaky hand does not make the
 * arrow shiver, and 359° and 1° do not jump apart. Nothing is reported until
 * it has moved at least a couple of degrees, and at most every 150 ms, so
 * crossing the JavaScript bridge does not wear the battery down.
 */
class Compass(context: Context, private val onDegrees: (Float) -> Unit) {

    private val app = context.applicationContext
    private val manager =
        app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val main = Handler(Looper.getMainLooper())

    private var running = false
    private var seeded = false
    private var smoothSin = 0.0
    private var smoothCos = 1.0
    private var lastSent = 0f
    private var lastSentAt = 0L
    private var sawRotation = false

    // Only needed on phones that have no rotation sensor.
    private var gravity: FloatArray? = null
    private var magnetic: FloatArray? = null

    private val rotationListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            sawRotation = true
            val matrix = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(matrix, event.values)
            publish(matrix)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val accelListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (sawRotation) return
            gravity = lowPass(gravity, event.values)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val magnetListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (sawRotation) return
            magnetic = lowPass(magnetic, event.values)
            val g = gravity ?: return
            val m = magnetic ?: return
            val matrix = FloatArray(9)
            val inclination = FloatArray(9)
            if (SensorManager.getRotationMatrix(matrix, inclination, g, m)) {
                publish(matrix)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun start() {
        if (running) return
        val m = manager ?: return
        running = true
        val vector = m.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (vector != null) {
            m.registerListener(rotationListener, vector, SensorManager.SENSOR_DELAY_GAME)
        } else {
            m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                m.registerListener(accelListener, it, SensorManager.SENSOR_DELAY_GAME)
            }
            m.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
                m.registerListener(magnetListener, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        manager?.unregisterListener(rotationListener)
        manager?.unregisterListener(accelListener)
        manager?.unregisterListener(magnetListener)
    }

    private fun lowPass(old: FloatArray?, now: FloatArray): FloatArray {
        if (old == null || old.size != now.size) return now.copyOf()
        return FloatArray(now.size) { old[it] * 0.8f + now[it] * 0.2f }
    }

    /** Turns the phone's axes into the screen's, then reads the bearing. */
    private fun publish(rotation: FloatArray) {
        val adjusted = FloatArray(9)
        when (screenRotation()) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                rotation, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, adjusted
            )
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                rotation, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, adjusted
            )
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                rotation, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, adjusted
            )
            else -> System.arraycopy(rotation, 0, adjusted, 0, 9)
        }

        val orientation = FloatArray(3)
        SensorManager.getOrientation(adjusted, orientation)

        // Averaging on the circle: two neighbouring readings of a steady hand
        // add up instead of cancelling across the 0°/360° line.
        val s = sin(orientation[0].toDouble())
        val c = cos(orientation[0].toDouble())
        if (!seeded) {
            smoothSin = s
            smoothCos = c
            seeded = true
        } else {
            smoothSin = smoothSin * 0.82 + s * 0.18
            smoothCos = smoothCos * 0.82 + c * 0.18
        }
        var degrees = Math.toDegrees(atan2(smoothSin, smoothCos)).toFloat()
        if (degrees < 0) degrees += 360f

        val now = System.currentTimeMillis()
        if (!running) return
        if (abs(turn(degrees - lastSent)) < 2f) return
        if (now - lastSentAt < 150L) return

        lastSent = degrees
        lastSentAt = now
        main.post { if (running) onDegrees(degrees) }
    }

    /** The shortest way round the circle, so 350° to 10° is 20°, not 340°. */
    private fun turn(degrees: Float): Float {
        var d = degrees % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    @Suppress("DEPRECATION")
    private fun screenRotation(): Int {
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        return wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }
}
