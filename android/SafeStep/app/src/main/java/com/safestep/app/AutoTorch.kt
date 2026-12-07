package com.safestep.app

import android.os.Handler
import android.os.Looper

/**
 * Decides when the phone light helps, from what the camera can actually see.
 *
 * A light sensor measures the phone's own corner of the world — a pocket, a
 * bag, a hand over the lens. The camera measures the pavement ahead, which is
 * the thing the wearer is about to walk into, so that is what this watches.
 *
 * The reading is average brightness of one frame, 0 (black) to 255 (white).
 * A dark street sits around 20-40; a torch-lit road around 80-120; daylight
 * passes 150. The torch comes on only when the picture is genuinely too dark
 * to walk by, and goes off when the picture is clearly bright again.
 *
 * Every change needs to last: several seconds of darkness before the light
 * comes on, and several seconds of brightness before it goes off, so a
 * headlight, a shop window or a passing shadow cannot make it blink. When the
 * torch is switched off for brightness, it stays off for a while, because the
 * torch itself was lighting the wall that made the picture look bright.
 */
class AutoTorch(private val onDarkChange: (Boolean) -> Unit) {

    private val main = Handler(Looper.getMainLooper())

    private var running = false
    private var dark = false

    /** True while the torch is lit, so the "bright enough" limit can be higher. */
    private var torchOn = false

    /** Smoothed brightness, so one bright frame does not decide anything. */
    private var smooth = -1f

    private var darkSince = 0L
    private var brightSince = 0L

    /** After the light is switched off for brightness, wait before relighting. */
    private var holdUntil = 0L

    /** True while the picture is too dark to walk by. */
    fun isDark(): Boolean = dark

    fun start() {
        // A camera rebind starts the watcher again. Resetting a watcher that
        // is already running used to clear `dark` while the torch was lit, so
        // the "bright enough, switch it off" branch could never run again and
        // the light stayed on. Only a stopped watcher starts from scratch.
        if (running) return
        running = true
        smooth = -1f
        darkSince = 0L
        brightSince = 0L
        holdUntil = 0L
    }

    fun stop() {
        running = false
        dark = false
        torchOn = false
        smooth = -1f
        darkSince = 0L
        brightSince = 0L
        holdUntil = 0L
    }

    /**
     * The torch was switched (by hand or by this watcher), so the next frame
     * will be brighter or darker than the one before it.
     */
    fun noteTorch(on: Boolean) {
        if (torchOn == on) return
        torchOn = on
        darkSince = 0L
        brightSince = 0L
    }

    /** One camera frame's average brightness, 0..255. */
    fun onLuma(luma: Float) {
        if (!running || luma <= 0f) return
        smooth = if (smooth < 0f) luma else smooth * 0.72f + luma * 0.28f

        val now = System.currentTimeMillis()

        if (!dark) {
            if (smooth <= DARK_FOR_ON) {
                brightSince = 0L
                if (darkSince == 0L) darkSince = now
                if (now >= holdUntil && now - darkSince >= DARK_MS) publish(true)
            } else {
                darkSince = 0L
            }
            return
        }

        // Lit: a torch-lit wall is much brighter than the street, so the bar
        // for "there is really enough light" is higher while the torch is on.
        val brightLimit = if (torchOn) BRIGHT_WITH_TORCH else BRIGHT_WITHOUT
        if (smooth >= brightLimit) {
            darkSince = 0L
            if (brightSince == 0L) brightSince = now
            if (now - brightSince >= BRIGHT_MS) {
                holdUntil = now + HOLD_MS
                publish(false)
            }
        } else {
            brightSince = 0L
        }
    }

    private fun publish(isDark: Boolean) {
        dark = isDark
        brightSince = 0L
        darkSince = 0L
        main.post { if (running) onDarkChange(isDark) }
    }

    companion object {
        /** This dark, held for a moment, and the light comes on. */
        private const val DARK_FOR_ON = 34f

        /** Bright enough with the torch off: the light is not needed. */
        private const val BRIGHT_WITHOUT = 80f

        /** Bright enough even with the torch lighting the picture. */
        private const val BRIGHT_WITH_TORCH = 135f

        /** Dark for this long before the light comes on. */
        private const val DARK_MS = 2_500L

        /** Bright for this long before the light goes off again. */
        private const val BRIGHT_MS = 4_000L

        /** A torch that just went off leaves the street darker than it looks. */
        private const val HOLD_MS = 20_000L
    }
}
