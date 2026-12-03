package com.safestep.app

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * The glasses can only buzz while they are connected. When the link drops
 * or the phone battery gets low, the PHONE itself must warn the user, so
 * these patterns are played on the phone's own vibrator.
 */
object PhoneAlert {

    /** Hard-to-miss alarm: used for disconnection and low battery. */
    fun alarm(context: Context) {
        play(context, longArrayOf(0, 300, 150, 300, 150, 300, 150, 700, 150, 300, 150, 300))
    }

    /** Softer nudge for reminders. */
    fun nudge(context: Context) {
        play(context, longArrayOf(0, 200, 200, 200))
    }

    /**
     * Keeps humming, on and on, until [stop] is called. This is the danger
     * pattern used when the glasses are not connected and the phone has to
     * warn on its own.
     */
    fun hold(context: Context) {
        // Called again and again by the camera, so never restart the pattern.
        if (holding) return
        val vibrator = vibrator(context) ?: return
        if (!vibrator.hasVibrator()) return
        holding = true
        val pattern = longArrayOf(0, 320, 180)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // repeat at index 0 = loop forever
            runCatching { vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0)) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { vibrator.vibrate(pattern, 0) }
        }
    }

    /** The danger is gone: stop at once. */
    fun stop(context: Context) {
        holding = false
        runCatching { vibrator(context)?.cancel() }
    }

    @Volatile
    private var holding = false

    private fun vibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun play(context: Context, pattern: LongArray) {
        val vibrator = vibrator(context) ?: return
        if (!vibrator.hasVibrator()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }
}
