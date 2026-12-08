package com.safestep.app

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * One door for every heard phrase.
 *
 * The screen installs [screen] while it is in front, so a command can use
 * everything the screen knows — dialogs, pages, the map. The moment it is
 * taken away — the app closed, the phone locked, someone else's screen in
 * front — the same words are answered here instead, by the always-on service.
 * That is what keeps "where am I", "what is in front of me" and "safe step on"
 * working with the display dark, which is how the glasses are used on a walk.
 *
 * Everything said from here goes through [GlassesService.speakNow], which
 * answers even before the glasses are connected, and only an active call keeps
 * it quiet.
 */
object VoiceBridge {

    /** Set by MainActivity while its screen is visible; null when it is not. */
    @Volatile
    var screen: ((String) -> Boolean)? = null

    private val main = Handler(Looper.getMainLooper())

    /** A question asked out loud by the service, with no screen to show it. */
    private var question: String? = null
    private var questionUntil = 0L
    private var onYes: (() -> Unit)? = null
    private var onNo: (() -> Unit)? = null

    /** Called by the service for every phrase the microphone hears. */
    fun say(service: GlassesService, raw: String): Boolean {
        screen?.let { handler ->
            return try {
                handler(raw)
            } catch (e: Exception) {
                false
            }
        }
        return try {
            answer(service, raw)
        } catch (e: Exception) {
            false
        }
    }

    private fun answer(service: GlassesService, raw: String): Boolean {
        val prefs = Prefs(service)
        val said = I18n.toEnglish(raw)
            .replace(Regex("[^\\p{L}\\p{M}0-9]+"), " ")
            .trim()
        if (said.isBlank()) return false

        // The words, not the order. A recogniser adds and drops a trailing s
        // all the time, so "safe steps on" and "safe step on" are one phrase.
        val words = buildSet {
            for (word in said.split(" ")) {
                if (word.isEmpty()) continue
                add(word)
                if (word.length > 3 && word.endsWith("s")) add(word.dropLast(1))
            }
        }

        fun has(vararg wanted: String) = wanted.all { it in words }

        if (question != null && SystemClock.elapsedRealtime() > questionUntil) clearQuestion()

        if (question != null) {
            val yes = words.any { it in YES_WORDS }
            val no = words.any { it in NO_WORDS }
            // Anything else heard while a question is open is a conversation
            // in the street, never a "no". It changes nothing.
            if (!yes && !no) return true
            val act = if (yes) onYes else onNo
            clearQuestion()
            act?.invoke()
            return true
        }

        // Detect a safe-step on/off request. The recogniser may hear
        // "safe step on", "safestep off", "turn safe step on", "switch off
        // safety", "enable safety mode" and the like, so we look for the
        // product name plus a direction word, not for one exact sentence.
        // "turn safe step on" → words {turn, safe, step, on} → isSafeProduct
        //   is true (safe + step) and turnOn is true (on).
        val isSafeStepProduct = has("safe", "step") || has("safestep") ||
            has("safety")
        val isModeTalk = has("mode") && (has("safe") || has("safety") ||
            has("step"))
        val isSafeProduct = isSafeStepProduct || isModeTalk

        // Direction words: which way the user wants to move SafeStep.
        val turnOff = words.any { it in TURN_OFF_WORDS }
        val turnOn = words.any { it in TURN_ON_WORDS }

        if (isSafeProduct) {
            if (turnOff && !turnOn) {
                // "Safe step off", "turn safe step off", "disable safety",
                // "switch off safestep", "safestep disable".
                if (!prefs.getBool(Prefs.SAFESTEP_ON, true)) {
                    service.speakNow("SafeStep is already off.")
                } else {
                    prefs.setBool(Prefs.SAFESTEP_ON, false)
                    service.setMaster(false)
                    CameraSafetyService.stop(service)
                    service.speakNow("SafeStep is off. Nothing will buzz.")
                }
                return true
            }
            if (turnOn && !turnOff) {
                // "Safe step on", "turn safe step on", "enable safety mode",
                // "switch on safestep", "safestep enable".
                if (prefs.getBool(Prefs.SAFESTEP_ON, true)) {
                    service.speakNow("SafeStep is already on.")
                } else {
                    askTwice(service, prefs)
                }
                return true
            }
            // Both directions fired (e.g. "turn safe step off" — "turn" is an
            // on-word, "off" is an off-word). The last direction word found wins,
            // so the recogniser's ordering is not trusted: the phrase's own last
            // direction word decides. "turn safe step off" → "off" last → off.
            if (turnOff && turnOn) {
                var lastOff = -1
                var lastOn = -1
                var idx = 0
                for (w in words) {
                    if (w in TURN_OFF_WORDS) lastOff = idx
                    if (w in TURN_ON_WORDS) lastOn = idx
                    idx++
                }
                if (lastOff > lastOn) {
                    if (!prefs.getBool(Prefs.SAFESTEP_ON, true)) {
                        service.speakNow("SafeStep is already off.")
                    } else {
                        prefs.setBool(Prefs.SAFESTEP_ON, false)
                        service.setMaster(false)
                        CameraSafetyService.stop(service)
                        service.speakNow("SafeStep is off. Nothing will buzz.")
                    }
                    return true
                }
                if (lastOn > lastOff) {
                    if (prefs.getBool(Prefs.SAFESTEP_ON, true)) {
                        service.speakNow("SafeStep is already on.")
                    } else {
                        askTwice(service, prefs)
                    }
                    return true
                }
            }
        }

        // Silence the app, but keep the ears open for "start".
        if (words.any { it in QUIET_WORDS }) {
            prefs.setBool(Prefs.LISTEN_PAUSED, true)
            service.stopSpeaking()
            service.speakNow("Quiet. Say start to wake me.")
            return true
        }

        val asksForQuiet = words.any { it in QUIET_WORDS }

        // "Stop" / "quiet" always works — even after a previous stop, even
        // while paused, even while the app is speaking. It cuts the speech
        // and closes the room. A second "stop" while already quiet is
        // harmless: it just says the same thing again.
        if (asksForQuiet) {
            prefs.setBool(Prefs.LISTEN_PAUSED, true)
            service.stopSpeaking()
            service.speakNow("Quiet. Say start to wake me.")
            return true
        }

        // "start listening", "start ears", "wake up", "listen again",
        // "start" on its own (but not "start walking" or "start navigation").
        val wake = has("start", "listening") || has("start", "ears") ||
            has("wake", "up") || has("listen", "again") ||
            (has("start") && !has("walking") && !has("navigation") &&
                !has("navigate") && !has("working")) && !has("safe", "step")
        if (wake) {
            prefs.setBool(Prefs.LISTEN_PAUSED, false)
            service.speakNow("Listening.")
            return true
        }
        // After "stop", a conversation in the room is not a command.
        if (prefs.getBool(Prefs.LISTEN_PAUSED, false)) return false

        // While the app is talking, only the commands that change the app
        // itself (quiet / safe step) get through; the rest wait for quiet.
        val letThrough = isSafeProduct
        val speakingNow = service.isSpeaking()
        if (speakingNow && !letThrough) return false

        val spoken = service.lastSpoken()
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{M}0-9]+"), " ")
            .trim()
        val saidNorm = said.lowercase()
            .replace(Regex("[^\\p{L}\\p{M}0-9]+"), " ")
            .trim()
        if (!letThrough && spoken.isNotBlank() && spoken.contains(saidNorm)) return false

        when {
            // "where am I", "where are we", "my location", "current location",
            // "tell me where I am", "where I am right now", "where I am now",
            // "where am I right now", "where are we now", "where I am",
            // "where I am right", "tell me my location", "where in the world",
            // "where am I currently", "where are we currently".
            has("where", "am", "i") || has("where", "are", "we") ||
                has("my", "location") || has("current", "location") ||
                (has("tell") && has("where")) ||
                (has("where") && has("right", "now")) ||
                (has("where") && has("now")) || (has("where") && has("currently")) ||
                (has("tell") && has("my") && has("location")) ||
                (has("where") && has("world")) || (has("where") && has("am")) -> {
                service.whereAmI()
                return true
            }

            // "where should I go", "which way", "where to go", "what direction",
            // "which way should I go", "where do I go", "where to", "which way to go",
            // "where I should go", "in which direction", "which direction".
            has("where", "go") || has("which", "way") ||
                (has("where") && has("go")) || (has("what") && has("direction")) ||
                (has("which") && has("way") && has("go")) ||
                (has("where") && has("do") && has("go")) ||
                (has("where") && has("to")) || (has("which") && has("way") && has("to")) ||
                (has("where") && has("should") && has("go")) ||
                (has("in") && has("direction")) || (has("which") && has("direction")) -> {
                service.whereShouldIGo()
                return true
            }

            // "what is in front of me", "what is ahead", "describe what you see",
            // "what can you see", "around me", "in front", "what do you see",
            // "what is around me", "describe what is ahead", "see what is",
            // "what is in front", "tell me what is in front".
            (has("what") && has("front")) || (has("what") && has("ahead")) ||
                (has("what") && has("see")) || (has("describe")) ||
                (has("around") && has("me")) || (has("in") && has("front")) ||
                (has("ahead") && has("me")) || (has("see") && has("what")) ||
                (has("around") && has("what")) || (has("tell") && has("what") && has("front")) ||
                (has("describe") && has("ahead")) -> {
                val cam = CameraSafetyService.get()
                service.speakNow(
                    if (cam == null) "The camera is not watching right now."
                    else cam.describeAhead()
                )
                return true
            }

            // "Save my destination": remember the place that is currently set.
            has("save", "destination") || has("save", "my", "destination") ||
                has("remember", "this", "place") || has("mark", "this", "place") -> {
                val name = service.savedDestination()
                if (name.isBlank()) {
                    service.speakNow("No destination is set yet. Say, take me to, and a place.")
                } else {
                    service.speakNow("Destination saved: $name.")
                }
                return true
            }

            // "Cancel my destination": stop walking and forget the place.
            has("cancel", "my", "destination") || has("clear", "my", "destination") ||
                has("forget", "this", "place") || has("change", "destination") -> {
                service.stopNavigation()
                service.clearDestination()
                service.speakNow("Destination cancelled. Nothing is chosen now.")
                return true
            }

            // "Start working": start walking the current route.
            // Also "navigate to", "take me to", "go to", "walk to",
            // "start walking", "begin walking", "navigate", "take me",
            // "drive me", "lead me", "guide me", "start route", "start nav".
            has("start", "working") || has("begin", "working") ||
                has("start", "the", "work") || has("start", "feature") ||
                (has("navigate") && has("to")) || (has("start") && has("walking")) ||
                (has("begin") && has("walking")) ||
                (has("take") && has("me")) ||
                (has("go") && has("to")) ||
                (has("navigate") && !has("where") && !has("which") && !has("what")) ||
                (has("walk") && has("to")) ||
                (has("drive") && has("me")) || (has("lead") && has("me")) ||
                (has("guide") && has("me")) || (has("start") && has("route")) ||
                (has("start") && has("nav")) || (has("begin") && has("route")) ||
                (has("begin") && has("nav")) -> {
                val hasDestination = service.savedDestination().isNotBlank()
                if (!service.isNavigating() && !hasDestination) {
                    service.speakNow("No destination yet. Say, take me to, and a place first.")
                } else {
                    service.startNavigation()
                    service.speakNow("Working. Walk started.")
                }
                return true
            }

            has("battery") || has("charge") -> {
                service.speakNow(service.batteryText())
                return true
            }

            // "Read aloud on/off": toggle the continuous describe-within-2m feature.
            has("read", "aloud") || has("dictate") ||
                (has("read") && has("aloud")) -> {
                val turnOn = words.any { it in TURN_ON_WORDS } && !words.any { it in TURN_OFF_WORDS }
                val turnOff = words.any { it in TURN_OFF_WORDS } && !words.any { it in TURN_ON_WORDS }
                val toggle = !turnOn && !turnOff
                val next = when {
                    turnOn -> true
                    turnOff -> false
                    else -> !prefs.getBool(Prefs.DICTATE, false)
                }
                prefs.setBool(Prefs.DICTATE, next)
                service.speakNow(
                    if (next) "Read aloud on. I will name what is near."
                    else "Read aloud off. I am silent about what is near."
                )
                return true
            }



            has("open", "app") || has("open", "safestep") || has("show", "app") ||
                has("open", "screen") -> {
                val open = Intent(service, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(MainActivity.EXTRA_FROM_TRIGGER, true)
                }
                runCatching { service.startActivity(open) }
                return true
            }
        }

        // Not a command of its own: the screen is not there to ask the AI.
        return false
    }

    /**
     * The two answers, out loud, with no dialog to look at.
     *
     * This is the same pair the screen asks: what will happen, then one more
     * yes so a misheard sentence cannot start the road-watch by itself.
     */
    private fun askTwice(service: GlassesService, prefs: Prefs) {
        ask(
            service,
            "Turn SafeStep on? Say yes.",
            yes = {
                // A breath between the two, so one "yes" cannot answer both.
                main.postDelayed({
                    ask(
                        service,
                        "Second check. Say yes to start watching the road.",
                        yes = {
                            prefs.setBool(Prefs.SAFESTEP_ON, true)
                            prefs.setBool(Prefs.CAMERA_ON, true)
                            service.setMaster(true)
                            if (!prefs.getBool(Prefs.SLEEPING, false)) {
                                CameraSafetyService.start(service)
                            }
                            service.speakNow(
                                "SafeStep is on. The glasses will watch the road."
                            )
                        },
                        no = { service.speakNow("SafeStep stays off.") }
                    )
                }, 1000L)
            },
            no = { service.speakNow("SafeStep stays off.") }
        )
    }

    private fun ask(
        service: GlassesService,
        text: String,
        yes: () -> Unit,
        no: () -> Unit
    ) {
        question = text
        questionUntil = SystemClock.elapsedRealtime() + 20_000L
        onYes = yes
        onNo = no
        service.speakNow(text)
    }

    private fun clearQuestion() {
        question = null
        onYes = null
        onNo = null
        questionUntil = 0L
    }

    /** One of these alone means "be quiet and stop acting on the room". */
    private val QUIET_WORDS =
        setOf("quiet", "silence", "shut", "enough", "pause", "mute", "hush", "shush")

    /** Words that turn SafeStep off: "off", "disable", "shut down", etc. */
    private val TURN_OFF_WORDS =
        setOf("off", "disable", "deactivate", "shut", "close", "cancel",
            "stop", "kill", "exit", "finish", "end", "over")

    /** Words that turn SafeStep on: "on", "enable", "activate", etc. */
    private val TURN_ON_WORDS =
        setOf("on", "enable", "activate", "resume", "run", "begin", "start", "turn")

    private val YES_WORDS = setOf(
        "yes", "yeah", "yep", "ok", "okay", "sure", "confirm", "correct",
        "haan", "han", "ji", "bilkul", "sahi", "acha", "accha"
    )

    private val NO_WORDS = setOf(
        "no", "nope", "nah", "dont", "cancel", "wrong", "negative",
        "nahi", "nahin", "mat"
    )
}
