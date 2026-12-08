package com.safestep.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * The ears of the app.
 *
 * Listens, on the phone, and hands every heard phrase to [onPhrase]. It is
 * what makes SafeStep usable without looking: say "where am I", "where should
 * I go", "start walking", "safe step off" or "what is in front of me".
 *
 * A few things this class takes care of, because Android's speech recogniser
 * is fussy:
 *  - one fresh recogniser per listen (a reused one goes deaf after an error);
 *  - it never listens while the app is speaking, or it hears itself;
 *  - it keeps coming back after "no match" and silence, but stops politely
 *    when the microphone permission is refused.
 */
class VoiceCommands(
    private val context: Context,
    private val onPhrase: (String) -> Boolean,
    private val onState: (String) -> Unit
) {

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var wantListening = false

    /** True while the app is speaking, so the microphone stays shut. */
    @Volatile
    private var resting = false

    /** The wake lock that keeps the CPU alive while we listen with the screen off. */
    private var wakeLock: PowerManager.WakeLock? = null

    /** True once the wake lock is held; false if the phone will not give it. */
    private var wakeHeld = false

    /** Screens off while we listen, so the recogniser does not die with the display. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                onState("Screen on")
                // The recogniser may have died with the display; restart if we want to.
                if (wantListening && !listening) begin()
            }
        }
    }

    /** Some phones refuse a language tag; retry once without one. */
    private var useLanguageTag = true

    /** The tag this session is listening in; a language change resets that. */
    private var tagUsed = ""

    private val restart = Runnable { begin() }

    /** The end of the longest rest allowed, so the ears always come back. */
    private val unpause = Runnable {
        if (resting) {
            Log.w(TAG, "Still marked as speaking; listening again anyway")
            resume()
        }
    }

    /**
     * A request that never answers is the reason the ears seem to die: the
     * recogniser reports nothing, so nothing asks it to listen again. When
     * this fires, the request is thrown away and a fresh one starts.
     */
    private val watchdog = Runnable {
        if (listening) {
            Log.w(TAG, "The recogniser went quiet; listening again")
            cancelListening()
            restartSoon(300L)
        }
    }

    fun isAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(context)
    } catch (e: Exception) {
        false
    }

    fun isListening(): Boolean = wantListening

    /**
     * Start listening and keep listening. The recogniser restarts itself after
     * every result, silence or error — there is no separate "stop" path for the
     * wearer to find. The only things that close the microphone are a phone call,
     * a "stop/quiet" command, or the screen going off.
     */
    fun start() {
        wantListening = true
        // So the recogniser survives the screen going off, hold a partial wake
        // lock while we listen. It keeps the CPU awake so the recogniser is not
        // killed when the display turns off.
        if (!wakeHeld) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SafeStep::voice ears")
                wakeLock?.setReferenceCounted(true)
                wakeLock?.acquire()
                wakeHeld = true
            } catch (e: Exception) {
                Log.w(TAG, "Could not hold wake lock for voice", e)
            }
        }
        registerScreenReceiver()
        restartSoon(120L)
    }

    /**
     * Pause the recogniser without ending the session. Used by the service when
     * the app speaks, or when a "stop/quiet" command closes the room.
     * The ears come back on their own; there is no "start listening" button to
     * press first.
     */
    fun stop() {
        // Do not flip wantListening: the wearer should not have to find a
        // "start" button again. Only pause the current recogniser.
        main.removeCallbacks(restart)
        main.removeCallbacks(unpause)
        resting = false
        cancelListening()
        onState("Paused")
    }

    /**
     * The app started talking: close the ears for a moment.
     *
     * It is a moment, not for ever: if the "finished talking" signal is lost
     * (a TTS engine that never reports a sentence done, a Bluetooth dropout)
     * the ears open again on their own after [MAX_REST_MS]. A microphone that
     * never came back was the whole of "voice is not capturing".
     */
    /**
     * The app started talking: close the ears for a moment.
     *
     * The recogniser is actually cancelled so it cannot hear the app's own
     * voice and turn it into a command. It comes back on its own after the
     * app finishes talking — either via resume() or, if that signal is lost,
     * via the safety timer.
     */
    fun pause() {
        resting = true
        main.removeCallbacks(unpause)
        // Cancel the current listen so the app's own voice is not heard.
        if (listening) {
            cancelListening()
            // Restart on the safety timer if resume() is never called.
            main.postDelayed(unpause, MAX_REST_MS)
        }
    }

    /**
     * The app finished talking: listen again after a short tail.
     *
     * The engine reports the last sentence as done before the speaker (or a
     * Bluetooth headset) has actually stopped making sound, so opening the
     * microphone at once would catch the final words.
     */
    fun resume() {
        resting = false
        main.removeCallbacks(unpause)
        if (wantListening) restartSoon(900L)
    }

    /** "Talk to me now": used by the big microphone button. */
    fun listenNow() {
        wantListening = true
        resting = false
        main.removeCallbacks(restart)
        main.removeCallbacks(unpause)
        cancelListening()
        restartSoon(120L)
    }

    private fun restartSoon(delay: Long) {
        if (!wantListening) return
        main.removeCallbacks(restart)
        main.postDelayed(restart, delay)
    }

    private fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun begin() {
        if (!wantListening) return
        if (listening) return

        if (!hasPermission()) {
            wantListening = false
            onState("Microphone permission is needed for voice commands")
            return
        }
        if (!isAvailable()) {
            wantListening = false
            onState("Voice commands are not available on this phone")
            return
        }

        // A fresh engine every time: a recogniser that has just reported an
        // error often never hears anything again.
        endRecognizer()

        val engine = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            Log.w(TAG, "Could not create the recogniser", e)
            null
        } ?: run {
            restartSoon(2000L)
            return
        }

        recognizer = engine
        engine.setRecognitionListener(listener)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            // More candidates = more chance a misheard word still matches.
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            // Partial results let the app act on a phrase before the speaker
            // has fully stopped, which helps when someone speaks fast.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Be patient: a fast talker may pause briefly between words.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            // Shorter minimum: a quick command does not need a long utterance.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 400L)
            val tag = I18n.speechTag()
            if (tag != tagUsed) {
                // English, Hindi or Bangla: listen in the one chosen, and
                // give the phone another chance to accept its tag.
                tagUsed = tag
                useLanguageTag = true
            }
            if (useLanguageTag) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            }
        }

        listening = true
        try {
            engine.startListening(intent)
            // A listen that never reports back would leave the ears shut for
            // ever; this makes sure one is always on its way.
            main.removeCallbacks(watchdog)
            main.postDelayed(watchdog, WATCHDOG_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start listening", e)
            listening = false
            restartSoon(1500L)
        }
    }

    /** Stop the current listen without ending the session. */
    private fun cancelListening() {
        listening = false
        main.removeCallbacks(watchdog)
        val engine = recognizer ?: return
        runCatching { engine.cancel() }
        endRecognizer()
    }

    private fun endRecognizer() {
        main.removeCallbacks(watchdog)
        val engine = recognizer ?: return
        recognizer = null
        listening = false
        runCatching { engine.setRecognitionListener(null) }
        runCatching { engine.destroy() }
    }

    private fun heard(text: String): Boolean {
        val phrase = text.trim()
        if (phrase.isBlank()) return false
        // When the app is speaking, do not process the phrase — the microphone
        // should be silent at this point, but partial results or a late result
        // can still arrive. Drop them so the app does not hear itself.
        if (resting) return false
        return try {
            onPhrase(phrase)
        } catch (e: Exception) {
            Log.w(TAG, "Could not handle a spoken command", e)
            false
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            onState("Listening")
        }

        override fun onBeginningOfSpeech() {
            onState("Hearing you…")
        }

        override fun onRmsChanged(rmsdB: Float) {}

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            // The words are still being worked out, so the request is still
            // in flight: it ends in onResults or onError, and the watchdog
            // covers a phone that sends neither.
        }

        override fun onError(error: Int) {
            listening = false
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    wantListening = false
                    onState("Microphone permission is needed for voice commands")
                    endRecognizer()
                }

                SpeechRecognizer.ERROR_CLIENT,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    endRecognizer()
                    restartSoon(1500L)
                }

                // No speech, or speech that was not understood: just listen
                // again. This is the normal case in a noisy street.
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_AUDIO,
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    endRecognizer()
                    restartSoon(400L)
                }

                // The phone will not take "en-IN". Try once with no language
                // at all, which lets the phone pick its own.
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    useLanguageTag = false
                    endRecognizer()
                    restartSoon(400L)
                }

                else -> {
                    endRecognizer()
                    restartSoon(900L)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            listening = false
            val heardList = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                .orEmpty()

            var handled = false
            for (candidate in heardList) {
                if (heard(candidate)) {
                    handled = true
                    break
                }
            }
            endRecognizer()
            // A short breath after answering, then the ears open again.
            restartSoon(if (handled) 1200L else 350L)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            // A partial result is a phrase the recogniser is still working on.
            // Try it as a command: if it matches, great; if not, the final result
            // will come later and be tried again. When the app is speaking, skip
            // partials too — the microphone should be quiet, but a late partial
            // can still arrive and must not be turned into a command.
            if (resting) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                .orEmpty()
                .firstOrNull()
            if (partial.isNullOrBlank()) return
            heard(partial)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun registerScreenReceiver() {
        try {
            context.registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        } catch (e: Exception) {
            Log.w(TAG, "Could not register screen-on receiver", e)
        }
    }

    private fun unregisterScreenReceiver() {
        try {
            context.unregisterReceiver(screenReceiver)
        } catch (e: Exception) {
            // Already unregistered is fine.
        }
    }

    /**
     * Release the wake lock and the screen receiver. Called when the ears are
     * stopped for good, so the phone is not kept awake for no reason.
     */
    fun shutdown() {
        wantListening = false
        cancelListening()
        unregisterScreenReceiver()
        if (wakeHeld) {
            try {
                wakeLock?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Could not release wake lock", e)
            }
            wakeLock = null
            wakeHeld = false
        }
    }

    companion object {
        private const val TAG = "SafeStepEars"

        /** Longer than any listen should take, short enough to feel alive. */
        private const val WATCHDOG_MS = 10_000L

        /** The longest the ears may stay shut while the app is (not) talking. */
        private const val MAX_REST_MS = 10_000L

        /** "en-IN", "hi-IN" or "bn-IN", from the language chosen in the app. */
        val LANGUAGE: String get() = I18n.speechTag()
    }
}
