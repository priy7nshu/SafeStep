package com.safestep.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Every spoken message in the app goes through here, so the voice slider
 * in Settings switches all of it at once.
 *
 * It also reports when it starts and stops speaking. The microphone rests
 * while the app is talking, otherwise it hears the app itself and does
 * nothing useful.
 */
class Voice(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ready = false
    private val main = Handler(Looper.getMainLooper())

    var enabled: Boolean = true

    /** True while a sentence is being spoken. */
    @Volatile
    var speaking: Boolean = false
        private set

    /** Told when speech starts and stops, so listening can pause. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    init {
        runCatching { tts = TextToSpeech(context.applicationContext, this) }
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        val engine = tts ?: return
        if (!ready) return

        // Indian English first: the people using this app hear "metres",
        // "signal" and "crossing" said the way they say them. Any English
        // voice is better than no voice at all.
        val wanted = listOf("en-IN", "en-GB", "en-US")
            .map { Locale.forLanguageTag(it) }
            .firstOrNull {
                runCatching {
                    engine.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE
                }.getOrDefault(false)
            }
            ?: Locale.US

        runCatching {
            engine.language = wanted
            engine.setSpeechRate(0.95f)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = setSpeaking(true)
                override fun onDone(utteranceId: String?) = setSpeaking(false)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = setSpeaking(false)

                override fun onStop(utteranceId: String?, interrupted: Boolean) =
                    setSpeaking(false)
            })
        }
    }

    private fun setSpeaking(value: Boolean) {
        if (speaking == value) return
        speaking = value
        main.post { onSpeakingChanged?.invoke(value) }
    }

    /** interrupt = true cuts off whatever is being said (used for dangers). */
    fun say(text: String, interrupt: Boolean = false) {
        if (!enabled || !ready || text.isBlank()) return
        val mode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        runCatching { tts?.speak(text, mode, null, "safestep") }
    }

    /** For a warning that must not wait behind a long sentence. */
    fun stop() {
        runCatching { tts?.stop() }
        setSpeaking(false)
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
        setSpeaking(false)
    }
}
