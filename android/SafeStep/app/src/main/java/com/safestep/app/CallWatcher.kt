package com.safestep.app

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Notices when the phone is in a call.
 *
 * Talking on the phone is not walking: the microphone must not listen to the
 * conversation, the speaker must not read the road over it, and the camera
 * has nothing useful to look at. The audio mode says a call is happening
 * without asking for the phone-state permission, and it covers ordinary calls
 * and app calls (WhatsApp, Signal and the like) the same way.
 *
 * The check is a four-second timer, not a sensor, so it costs almost nothing
 * and stops completely when the screen or the service is not running.
 */
class CallWatcher(context: Context, private val onCallChange: (Boolean) -> Unit) {

    private val audio = context.applicationContext
        .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val main = Handler(Looper.getMainLooper())

    private var running = false
    private var inCall = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val mode = audio?.mode ?: AudioManager.MODE_NORMAL
            val now = mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION ||
                mode == AudioManager.MODE_RINGTONE
            if (now != inCall) {
                inCall = now
                onCallChange(now)
            }
            main.postDelayed(this, INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        inCall = false
    }

    companion object {
        private const val INTERVAL_MS = 4_000L
    }
}
