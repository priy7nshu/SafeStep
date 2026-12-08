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

    /**
     * The last few sentences, so the microphone never mistakes the app's own
     * voice for a command. The ears stay open while it talks (that is how
     * "stop" cuts a sentence off), so this is what keeps it honest.
     */
    @Volatile
    private var recent: List<String> = emptyList()

    /**
     * The sentences the engine has been handed but not finished yet.
     *
     * A queue reports onStart/onDone per sentence, so without this the app
     * looks silent in the gap between two sentences and the microphone opens
     * in the middle of what it is saying.
     */
    private val pending = HashSet<String>()
    private var nextUtterance = 0

    /** Old words are forgotten once their echo can no longer be picked up. */
    private val forgetRecent = Runnable { recent = emptyList() }

    /**
     * The safety valve: no single sentence in this app is anywhere near this
     * long, so if the engine is still "speaking" after it, the report was lost
     * and the app must count as quiet again.
     */
    private val stuckSpeaking = Runnable {
        synchronized(pending) { pending.clear() }
        setSpeaking(false)
    }

    fun recentText(): String = recent.joinToString(" ")

    init {
        runCatching { tts = TextToSpeech(context.applicationContext, this) }
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        val engine = tts ?: return
        if (!ready) return

        applyLanguage()

        runCatching {
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = utteranceStarted(utteranceId)
                override fun onDone(utteranceId: String?) = utteranceFinished(utteranceId)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = utteranceFinished(utteranceId)

                override fun onStop(utteranceId: String?, interrupted: Boolean) =
                    utteranceFinished(utteranceId)
            })
        }
    }

    /**
     * Speaks in the language chosen on the phone: Hindi, Bangla or English.
     *
     * A phone with no Hindi or Bangla voice is not left reading Devanagari
     * letters to an English engine: the app keeps speaking English out loud,
     * and the screen alone changes language.
     */
    fun reloadLanguage() {
        if (ready) applyLanguage()
    }

    private fun applyLanguage() {
        val engine = tts ?: return
        val wanted = Locale.forLanguageTag(I18n.speechTag())
        val available = runCatching {
            engine.isLanguageAvailable(wanted) >= TextToSpeech.LANG_AVAILABLE
        }.getOrDefault(false)

        if (available) {
            I18n.speechOk = true
            runCatching {
                engine.language = wanted
                engine.setSpeechRate(0.95f)
            }
            return
        }

        I18n.speechOk = I18n.lang == I18n.EN
        // Indian English first: the people using this app hear "metres",
        // "signal" and "crossing" said the way they say them.
        val english = listOf("en-IN", "en-GB", "en-US")
            .map { Locale.forLanguageTag(it) }
            .firstOrNull {
                runCatching {
                    engine.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE
                }.getOrDefault(false)
            }
            ?: Locale.US
        runCatching {
            engine.language = english
            engine.setSpeechRate(0.95f)
        }
    }

    private fun utteranceStarted(id: String?) {
        if (id == null) return
        val wasQuiet = synchronized(pending) {
            val first = pending.isEmpty()
            pending.add(id)
            first
        }
        if (wasQuiet) setSpeaking(true)
    }

    private fun utteranceFinished(id: String?) {
        if (id == null) return
        val nowQuiet = synchronized(pending) {
            pending.remove(id)
            pending.isEmpty()
        }
        if (nowQuiet) setSpeaking(false)
    }

    private fun setSpeaking(value: Boolean) {
        if (speaking == value) return
        speaking = value
        main.removeCallbacks(stuckSpeaking)
        main.removeCallbacks(forgetRecent)
        // An engine that never reports a sentence finished — common after a
        // Bluetooth dropout or a flushed queue — would otherwise leave the app
        // "speaking" for the rest of the walk. The ears are shut while the app
        // talks, so that one lost callback used to silence every command.
        if (value) main.postDelayed(stuckSpeaking, MAX_UTTERANCE_MS)
        // Once the app is quiet, its old words stay a little longer: a phone
        // microphone and Bluetooth glasses can still be ringing with them.
        else main.postDelayed(forgetRecent, ECHO_MEMORY_MS)
        main.post { onSpeakingChanged?.invoke(value) }
    }

    /** interrupt = true cuts off whatever is being said (used for dangers). */
    fun say(text: String, interrupt: Boolean = false) {
        if (!enabled || !ready || text.isBlank()) return
        if (interrupt) {
            // Cut off whatever is being said first, so the urgent message is
            // not queued behind a long sentence and the microphone can reopen.
            runCatching { tts?.stop() }
            synchronized(pending) { pending.clear() }
            setSpeaking(false)
        }
        // The English words are kept, so the ears can still tell the app's
        // own voice apart from the wearer's, whatever language it speaks.
        recent = (recent + text).takeLast(3)
        val said = I18n.speak(text)
        val mode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val id = "safestep-${nextUtterance++}"
        runCatching { tts?.speak(said, mode, null, id) }
    }

    /** For a warning that must not wait behind a long sentence. */
    fun stop() {
        runCatching { tts?.stop() }
        synchronized(pending) { pending.clear() }
        setSpeaking(false)
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
        synchronized(pending) { pending.clear() }
        setSpeaking(false)
    }

    companion object {
        /** How long the app's last words are remembered after it stops. */
        private const val ECHO_MEMORY_MS = 6_000L

        /**
         * Longer than any sentence the app says. A "speaking" that outlives
         * this is a lost callback, not speech.
         */
        private const val MAX_UTTERANCE_MS = 15_000L
    }
}
