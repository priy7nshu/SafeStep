package com.safestep.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Every spoken message in the app goes through here, so the voice slider
 * in Settings switches all of it at once.
 */
class Voice(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    var enabled: Boolean = true

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            // English only, as agreed.
            tts?.language = Locale.US
            tts?.setSpeechRate(0.95f)
        }
    }

    /** interrupt = true cuts off whatever is being said (used for dangers). */
    fun say(text: String, interrupt: Boolean = false) {
        if (!enabled || !ready || text.isBlank()) return
        val mode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(text, mode, null, "safestep")
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
    }
}
