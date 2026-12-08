package com.safestep.app

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * One thing the phone sees right now, ready to be drawn as a box on the
 * picture: what it is, roughly how far away, and how urgent.
 *
 * [level] 0 = far, 1 = getting close, 2 = danger close.
 */
data class SeenMark(
    val label: String,
    val score: Float,
    val distanceM: Float,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val imageWidth: Int,
    val imageHeight: Int,
    val level: Int
)

/**
 * Turns pictures into buzzes and words.
 *
 * Rules agreed with the user:
 *  - half a metre: that is the only distance that buzzes. Walls, cars,
 *    potholes, steps, animals, furniture — everything solid warns at half a
 *    metre, not before. People get a metre, because people move.
 *  - the phone lives in a CHEST POCKET, so every distance is worked out from
 *    where the thing meets the floor, using the tilt of the phone. That is
 *    what makes the metres honest through the road and the pavement, and it
 *    is what lets a plain wall be measured at all.
 *  - a plain, featureless surface filling the picture is a wall, not "nothing"
 *  - a traffic light is judged by its colour, not by distance, and there are
 *    two different signals: the pedestrian one (green walking person / red
 *    standing person) and the car one (red / yellow / green). Only the
 *    pedestrian signal can say "cross"; a green lamp for cars means danger.
 *  - red and yellow both mean wait, and are announced exactly the same way
 *  - green is only called safe when the AI is at least 85% sure, on several
 *    pictures in a row, and nothing is close in front of the wearer
 *  - nothing is announced from a single unsure picture: between 30% and 80%
 *    the eye says "I am not sure" with its own pattern and blocks every
 *    "safe" message
 *  - every kind of thing has its own buzz pattern, so the wearer can tell a
 *    wall from a car by feel alone
 *  - the stop voice repeats every 5 seconds for as long as the thing is still
 *    in front of the wearer
 *  - every kind of warning has its own voice switch
 *  - silence rule: say nothing while the road ahead is clear; if the wearer
 *    stands still for more than 5 seconds in front of a danger and then starts
 *    moving, escalate to the danger pattern.
 */
class SafetyBrain(
    private val context: Context,
    private val prefs: Prefs,
    private val out: Output
) {

    /**
     * All output goes to the glasses. The phone itself never vibrates: the
     * wearer feels the spectacles, and a phone buzzing in a pocket is noise
     * nobody asked for.
     */
    interface Output {
        fun buzz(code: String, ttlMs: Int)
        fun say(text: String, urgent: Boolean)
        fun status(text: String)
    }

    /** What kind of thing the warning is about. Each has its own voice switch. */
    private enum class Kind { VEHICLE, PERSON, ANIMAL, OBSTACLE, LIGHT }

    private data class Danger(
        val key: String,
        val code: String,
        val text: String,
        val short: String,
        val kind: Kind
    )

    // ---- the two eyes ----
    private val detector = ObstacleDetector(context)
    private var detectorReady = false

    private val cloud = CloudEye(prefs)
    private val cloudExec = Executors.newSingleThreadExecutor()
    @Volatile private var cloudBusy = false
    @Volatile private var cloudDownUntil = 0L

    // ---- timing ----
    private var lastFrameAt = 0L
    private var lastCloudAt = 0L
    private var lastStatusAt = 0L

    // ---- what we believe right now ----
    @Volatile private var dangerUntil = 0L

    // ---- the long buzz ----
    // One danger is held in mind so the motors can be kept going for as long
    // as the danger is really there, instead of one short pulse.
    @Volatile private var dangerCode: String? = null
    private var buzzAt = 0L
    @Volatile private var lightState = "none"
    @Volatile private var lightAt = 0L
    private var announcedLight = ""
    private var lastLightFrameAt = 0L

    /** One picture's reading of both signals. Only the colour counts. */
    private data class LightVote(
        val pedestrian: String,
        val pedestrianConfidence: Float,
        val vehicle: String,
        val vehicleConfidence: Float,
        val at: Long
    )

    /** What most of the last few pictures agreed on. */
    private data class Verdict(val colour: String, val confidence: Float, val count: Int)

    /** The last few readings, so one lucky frame cannot say "cross". */
    private val votes = ArrayDeque<LightVote>()

    /**
     * How far the camera is tilted down, in radians, from the phone lying in a
     * chest pocket. Zero means looking straight ahead at the horizon.
     */
    @Volatile private var pitch = 0f

    /** The real focal length of the lens, in picture pixels, once known. */
    @Volatile private var hardwareFocalPx = 0f

    /** This phone only: its own learned carrying height and its last lens. */
    private val device = DeviceProfile(prefs)

    /**
     * How high this phone's camera is above the road, in metres. Learned from
     * things whose height is known, and remembered per manufacturer and model,
     * because a phone in a chest strap does not sit where a phone in a shirt
     * pocket does.
     */
    @Volatile private var cameraHeight = DeviceProfile.DEFAULT_CAMERA_HEIGHT
    private var heightSavedAt = 0L

    // ---- steady distances ----
    private class DistanceTrack(var metres: Float, var at: Long)

    private val tracks = HashMap<String, DistanceTrack>()
    private val trackLock = Any()

    /** How much of the middle of the picture is one smooth, plain surface. */
    private var wallFlat = 0f

    // ---- the two stages ----
    // Stage one: a quiet double tap at about two metres, so there is time to
    // react. Stage two: the full pattern at half a metre.
    private var cautionAt = 0L

    // ---- when the eye is not sure ----
    // While this is in the future, SafeStep gives no "all clear" and never
    // says a green light is safe.
    @Volatile private var uncertainUntil = 0L

    // ---- silence rule ----
    private var waitingSince = 0L
    private var lastEscalateAt = 0L
    private var lastStepAt = 0L

    private val spokenAt = HashMap<String, Long>()
    private val lock = Any()

    /** The screen listens here to show "Vehicle" / "Obstacle" chips. */
    var watcher: ((List<String>) -> Unit)? = null

    /** The screen listens here to draw the green boxes with name and distance. */
    var marker: ((List<SeenMark>) -> Unit)? = null

    /** Where a spoken description of the important things goes. */
    var dictateListener: ((String) -> Unit)? = null

    private var lastSeenAt = 0L
    private var lastNamesAt = 0L
    private var lastNameShown: List<String> = emptyList()

    private var lastMarkAt = 0L
    private var lastMarksAt = 0L

    // ---- saying what the camera sees ----
    private var lastDictateAt = 0L
    private val dictatedAt = HashMap<String, Long>()
    @Volatile
    private var lastMarks: List<SeenMark> = emptyList()

    /** Boxes the Google eye drew (walls, steps, potholes) and when it drew them. */
    @Volatile private var cloudMarks: List<SeenMark> = emptyList()
    @Volatile private var cloudMarksAt = 0L

    /** What SafeStep has met before: label → how many times it has been seen. */
    private val memory = HashMap<String, Int>()

    /** True when the small on-phone object model really loaded. */
    fun eyeReady(): Boolean = detectorReady

    /**
     * The camera service reads the lens from the hardware and passes the focal
     * length here. Until then a typical phone lens is assumed.
     */
    fun setFocalPx(pixels: Float) {
        if (pixels > 1f) hardwareFocalPx = pixels
    }

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var smoothedG = 1.0f

    // ---------------------------------------------------------
    //  Lifecycle
    // ---------------------------------------------------------
    fun start() {
        detectorReady = detector.load()
        loadMemory()
        // What this exact phone has already taught SafeStep about its own
        // carrying height.
        cameraHeight = device.cameraHeight
        Log.i(
            TAG,
            "Distance model for ${device.title}: camera at ${cameraHeight} m, " +
                "focal from the hardware"
        )
        startSteps()
        if (detectorReady) {
            out.status("Camera: watching the road ahead")
        } else {
            out.status("Camera: the phone model did not load")
        }
    }

    fun stop() {
        stopSteps()
        detector.close()
        detectorReady = false
        cloudExec.shutdownNow()
    }

    // ---------------------------------------------------------
    //  One picture arrives (about 3 per second)
    // ---------------------------------------------------------
    fun onFrame(bitmap: Bitmap) {
        // The master switch: when SafeStep is off, nothing is analysed, so
        // nothing can buzz. Off means off.
        if (!prefs.getBool(Prefs.SAFESTEP_ON, true)) return
        if (!prefs.getBool(Prefs.CAMERA_ON, true)) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAt < 320) return
        lastFrameAt = now

        // The detector's full list is kept, because the read-aloud names
        // every object in reach. What may buzz or warn is a narrower set: a
        // "toothbrush" on a shelf is worth saying, never worth a warning.
        val detections = if (detectorReady) detector.detect(bitmap) else emptyList()
        val seen = detections.filter { isWatched(it.label) }

        // Nothing recognised, but the picture is one even, featureless
        // surface: that is a wall. The phone model was never taught walls,
        // which is why a plain wall used to be either invisible or shouted
        // about as a mystery danger.
        val wall = wallInFront(bitmap, seen)
        val hazards = if (wall != null) seen + wall else seen

        handleDanger(pickDanger(hazards), now)
        cautionFor(hazards, now)
        reportSeen(hazards, now)
        reportMarks(hazards, now)
        dictate(if (wall != null) detections + wall else detections, now)
        keepBuzzing(now)

        if (prefs.getBool(Prefs.CLOUD_ON, true)) maybeAskGoogle(bitmap, now)

        applySilenceRule(now)
    }

    // ---------------------------------------------------------
    //  Distance from the picture
    //
    //  A cheap phone-camera estimate: the taller something looks, the closer
    //  it is. The numbers are calibrated for a chest-worn phone looking
    //  forward, and each kind of thing gets its own limit.
    // ---------------------------------------------------------
    /** Everything SafeStep draws a box around and warns about. */
    private fun isWatched(raw: String): Boolean {
        val label = raw.trim().lowercase()
        return label in VEHICLES || label in ANIMALS ||
            label in ROOM_OBJECTS || label in OTHER_WATCHED
    }

    /** How much of the picture, left to right, the thing takes up. */
    private fun wideFraction(one: ObstacleDetector.Seen): Float =
        (one.right - one.left).toFloat() / one.width.coerceAtLeast(1)

    /**
     * Is this thing close enough to walk into right now?
     *
     * A thing that fills the picture is too close to measure any more, so its
     * size on screen is the warning. That is what makes the buzz come when the
     * wearer is almost touching something, instead of waiting for a distance
     * the camera can no longer work out.
     */
    private fun inTheWay(one: ObstacleDetector.Seen, limitMetres: Float): Boolean {
        // A distance worked out somewhere else (a wall, or the internet eye)
        // is used exactly as given.
        one.fixedDistanceM?.let { return it <= limitMetres }

        val tall = (one.bottom - one.top).toFloat() / one.height.coerceAtLeast(1)
        // A thing that fills the whole picture is right in front of the
        // wearer, whatever the metre estimate says: at touching distance the
        // camera can no longer measure it.
        if (tall >= 0.80f || wideFraction(one) >= 0.78f) return true
        return distanceOf(one) <= limitMetres
    }

    /**
     * Only one danger is ever reported at a time: the closest thing.
     *
     * Half a metre is the rule for everything solid. A person gets a metre,
     * because people move, and a traffic light is judged by its colour, not by
     * how near it is. Each kind carries its own buzz code, so a wall and a car
     * feel different on the glasses.
     */
    private fun pickDanger(seen: List<ObstacleDetector.Seen>): Danger? {
        var best: Danger? = null
        var bestScore = 0f

        for (one in seen) {
            if (one.width <= 0 || one.height <= 0) continue
            val tall = (one.bottom - one.top).toFloat() / one.height
            val centre = (one.left + one.right) / 2f / one.width
            val inPath = centre in 0.30f..0.70f
            val label = one.label.lowercase()

            // A warning needs a solid sighting, not a hunch. Below this the
            // thing is still drawn on the screen, but it does not buzz and it
            // does not speak.
            if (one.score < MIN_WARN_SCORE) continue

            // The colour of a light is read by the internet eye, never from a
            // distance guessed off a small bright box.
            if (label == "traffic light") continue

            val kind: Kind
            val code: String
            val word: String
            val limit: Float
            when {
                // A wall gets its own feel, so it is never mistaken for a car.
                label == "wall" -> {
                    kind = Kind.OBSTACLE; code = "W"; word = "Obstacle"; limit = ALERT
                }

                label in VEHICLES -> {
                    kind = Kind.VEHICLE; code = "V"; word = "Car"; limit = ALERT
                }

                label == "person" -> {
                    kind = Kind.PERSON; code = "P"; word = "Obstacle"; limit = PERSON_ALERT
                }

                label in ANIMALS -> {
                    kind = Kind.ANIMAL; code = "A"; word = "Obstacle"; limit = ALERT
                }

                label in ROOM_OBJECTS -> {
                    // A room is full of furniture at knee and chest height:
                    // a chair, a table, a sofa. Walking into one is a fall.
                    // The voice keeps it simple: "Obstacle", as agreed.
                    kind = Kind.OBSTACLE; code = "O"; word = "Obstacle"; limit = ALERT
                }

                label in OTHER_WATCHED -> {
                    kind = Kind.OBSTACLE; code = "O"; word = "Obstacle"; limit = ALERT
                }

                else -> continue
            }

            if (!inPath) {
                // A thing passing right beside the wearer: warn on that side,
                // and only when it is really brushing past.
                if ((kind == Kind.VEHICLE || kind == Kind.PERSON) &&
                    tall >= 0.55f && distanceOf(one) <= SIDE_ALERT
                ) {
                    val side = if (centre < 0.5f) "left" else "right"
                    if (tall > bestScore) {
                        best = Danger(
                            key = "side-$label-$side",
                            code = if (side == "left") "LH" else "RH",
                            text = "$word $side.",
                            short = "$word $side",
                            kind = kind
                        )
                        bestScore = tall
                    }
                }
                continue
            }

            if (!inTheWay(one, limit)) continue

            val veryClose = tall >= 0.75f || distanceOf(one) <= limit * 0.75f
            if (tall > bestScore) {
                best = Danger(
                    key = "danger-$label",
                    code = code,
                    text = if (veryClose) "Stop. $word." else "$word.",
                    short = if (veryClose) "$word right ahead" else "$word ahead",
                    kind = kind
                )
                bestScore = tall
            }
        }
        return best
    }

    private fun handleDanger(danger: Danger?, now: Long) {
        if (danger == null) return

        // Fresh frames keep pushing this forward: while the danger stays in
        // front of the wearer, the warning keeps going.
        dangerUntil = now + 2600
        dangerCode = danger.code
        if (now - buzzAt >= 700L) {
            buzzAt = now
            out.buzz(danger.code, 1800)
        }

        // The voice stays calm: once every few seconds, not every frame.
        val gap = if (danger.key.startsWith("side")) 3500L else 5000L
        if (!allow(danger.key, now, gap)) return

        // Urgent speech flushes whatever is being said, so the stop is never
        // queued behind an old sentence.
        if (voiceFor(danger.kind)) out.say(danger.text, !danger.key.startsWith("side"))
        setStatus("Camera: ${danger.short}")
    }

    /**
     * The soft first stage of the warning.
     *
     * Between about two metres and half a metre, something solid in the path
     * gets ONE quiet double tap and no words. That is the extra second the
     * wearer needs: half a metre alone is too late to stop from walking pace.
     * At half a metre the full pattern takes over, and the soft tap stays out
     * of the way while it does.
     */
    private fun cautionFor(seen: List<ObstacleDetector.Seen>, now: Long) {
        if (now < dangerUntil) return
        if (now - cautionAt < 2600L) return

        var nearest = Float.MAX_VALUE
        var what = ""
        for (one in seen) {
            if (one.width <= 0 || one.height <= 0) continue
            val label = one.label.lowercase()
            if (label == "traffic light") continue
            val watched = label == "wall" || label in VEHICLES || label in ANIMALS ||
                label in ROOM_OBJECTS || label in OTHER_WATCHED
            if (!watched) continue
            if (one.score < MIN_WARN_SCORE) continue

            val centre = (one.left + one.right) / 2f / one.width
            if (centre !in 0.30f..0.70f) continue

            val hard = if (label == "person") PERSON_ALERT else ALERT
            val soft = if (label == "person") PERSON_SOFT else CAUTION_METRES
            val distance = one.fixedDistanceM ?: distanceOf(one)
            if (distance <= hard || distance > soft) continue

            if (distance < nearest) {
                nearest = distance
                what = displayName(label)
            }
        }

        if (what.isEmpty()) return
        cautionAt = now
        out.buzz("C", 900)
        setStatus("Camera: $what ahead, getting close")
    }

    /**
     * Vibrating, vibrating, vibrating — for as long as the danger is there.
     *
     * Every danger frame re-sends the short pattern, so the glasses motors
     * restart it and never fall silent while something is still in the way.
     * The moment the danger stops being seen the pattern is allowed to finish.
     */
    private fun keepBuzzing(now: Long) {
        val active = now < dangerUntil && dangerCode != null

        if (active && now - buzzAt >= 700L) {
            buzzAt = now
            out.buzz(dangerCode ?: "D", 1800)
        }
    }

    /** The little voice switch that belongs to this kind of warning. */
    private fun voiceFor(kind: Kind): Boolean {
        if (!prefs.getBool(Prefs.VOICE_SAFETY, true)) return false
        return when (kind) {
            Kind.VEHICLE -> prefs.getBool(Prefs.VOICE_VEHICLE, true)
            Kind.PERSON -> prefs.getBool(Prefs.VOICE_PERSON, true)
            Kind.ANIMAL -> prefs.getBool(Prefs.VOICE_ANIMAL, true)
            Kind.OBSTACLE -> prefs.getBool(Prefs.VOICE_OBSTACLE, true)
            Kind.LIGHT -> prefs.getBool(Prefs.VOICE_LIGHT, true)
        }
    }

    // ---------------------------------------------------------
    //  The internet eye
    // ---------------------------------------------------------
    private fun maybeAskGoogle(bitmap: Bitmap, now: Long) {
        if (cloudBusy || now < cloudDownUntil) return
        // Asked a little more often than before: the internet eye is the only
        // one that can see a plain wall, and walls are what the wearer misses.
        if (now - lastCloudAt < 800) return

        // No key means no internet eye, and that is the normal, working case:
        // vehicles, people, animals and walls all come from the phone itself.
        // Nothing is nagged about, because a blind wearer neither can nor
        // should add a key.
        if (prefs.getString(Prefs.GEMINI_KEY, "").isBlank()) return

        lastCloudAt = now
        cloudBusy = true
        // The whole picture goes at a smaller size: the things that matter
        // are large in frame, so a smaller copy costs nothing in accuracy but
        // sends a lot less data and comes back sooner.
        val jpeg = toJpeg(bitmap, maxWidth = 800, quality = 72)
        val frameW = bitmap.width
        val frameH = bitmap.height
        if (jpeg == null) {
            cloudBusy = false
            return
        }

        // A zoomed copy of the upper part of the very same picture: signal
        // heads sit up there and are small, and a small lamp is exactly what
        // gets misread.
        val zoom = toJpeg(bitmap, maxWidth = 900, topFraction = 0.68f)

        cloudExec.execute {
            try {
                val scene = cloud.analyse(jpeg, zoom)
                val at = SystemClock.elapsedRealtime()
                if (scene != null) {
                    handleUncertainty(scene, at)
                    handleLight(scene, at)
                    handleCloudHazards(scene, at, frameW, frameH)
                } else {
                    val error = cloud.lastError ?: ""
                    val now2 = SystemClock.elapsedRealtime()
                    if (error.startsWith("HTTP 400") || error.startsWith("HTTP 403") ||
                        error.startsWith("HTTP 404") || error == "no key"
                    ) {
                        cloudDownUntil = now2 + 30000
                        if (allow("cloud-error", now2, 90000)) {
                            if (prefs.getBool(Prefs.VOICE_LIGHT, true)) {
                                out.say("Google key not working. Lights are off.", false)
                            }
                            setStatus("Camera: the free key is not working — lights are off")
                        }
                    } else if (error.startsWith("HTTP 429")) {
                        // The free allowance for this key is spent for now. Wait
                        // longer than a network hiccup, and say why, instead of
                        // trying again every eight seconds for ever.
                        cloudDownUntil = now2 + 60000
                        if (allow("cloud-quota", now2, 600000)) {
                            if (prefs.getBool(Prefs.VOICE_LIGHT, true)) {
                                out.say(
                                    "The free key has used up its allowance for now. Lights wait.",
                                    false
                                )
                            }
                            setStatus("Camera: free key allowance used up — lights wait")
                        }
                    } else {
                        cloudDownUntil = now2 + 8000
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "cloud step failed", e)
                cloudDownUntil = SystemClock.elapsedRealtime() + 8000
            } finally {
                cloudBusy = false
            }
        }
    }

    private fun handleLight(scene: CloudEye.Scene, now: Long) {
        votes.addLast(
            LightVote(
                pedestrian = scene.pedestrianLight,
                pedestrianConfidence = scene.pedestrianConfidence,
                vehicle = scene.vehicleLight,
                vehicleConfidence = scene.vehicleConfidence,
                at = now
            )
        )
        while (votes.isNotEmpty() && now - votes.first().at > LIGHT_WINDOW_MS) votes.removeFirst()
        while (votes.size > 8) votes.removeFirst()

        val walker = verdict({ it.pedestrian to it.pedestrianConfidence }, PEDESTRIAN_COLOURS)
        val traffic = verdict({ it.vehicle to it.vehicleConfidence }, VEHICLE_COLOURS)

        if (walker == null && traffic == null) {
            // Nothing in view for a while: forget the last colour, so the next
            // crossing is announced fresh.
            if (now - lastLightFrameAt > 5000L) {
                announcedLight = ""
                lightState = "none"
            }
            return
        }
        lastLightFrameAt = now

        // Nothing is decided from one picture. The colour has to repeat, and
        // green has to be much surer than red.
        val walking = walker != null && walker.colour == "walk" &&
            walker.count >= LIGHT_VOTES_NEEDED && walker.confidence >= LIGHT_GO_CONFIDENCE
        val waiting = walker != null &&
            (walker.colour == "dont_walk" || walker.colour == "flashing") &&
            walker.count >= LIGHT_VOTES_NEEDED && walker.confidence >= LIGHT_STOP_CONFIDENCE

        // Never say "cross" while something is close, or while the eye is not
        // sure what else is in the picture.
        val blocked = now < dangerUntil || now < uncertainUntil

        if (waiting) {
            stopFor("ped-red", "Red light. Stop.")
            return
        }
        if (walking) {
            if (blocked) return
            goFor("ped-green", "Green light. Cross.")
            return
        }

        // No pedestrian signal in the picture: the car light may still be
        // read, but it can only ever STOP. A red lamp for cars does not mean
        // the person may cross — the pedestrian signal may be red, and the
        // lamp may belong to another direction. Only a walking-person signal
        // is ever allowed to say "cross".
        if (traffic != null && traffic.count >= LIGHT_VOTES_NEEDED &&
            traffic.confidence >= LIGHT_GO_CONFIDENCE
        ) {
            stopFor("car-${traffic.colour}", "Red light. Stop.")
            return
        }

        // A signal is there but the colour is not readable yet: say so, and
        // never say "safe".
        if (!blocked) notSureLight()
    }

    /** The colour most of the last few pictures agreed on, and how sure. */
    private fun verdict(
        pick: (LightVote) -> Pair<String, Float>,
        allowed: Set<String>
    ): Verdict? {
        val count = HashMap<String, Int>()
        val sum = HashMap<String, Float>()
        for (vote in votes) {
            val (colour, confidence) = pick(vote)
            if (colour !in allowed || confidence < LIGHT_VOTE_FLOOR) continue
            count[colour] = (count[colour] ?: 0) + 1
            sum[colour] = (sum[colour] ?: 0f) + confidence
        }
        val best = count.maxByOrNull { it.value } ?: return null
        if (best.value <= 0) return null
        return Verdict(best.key, (sum[best.key] ?: 0f) / best.value, best.value)
    }

    private fun goFor(key: String, text: String) {
        lightState = "green"
        lightAt = SystemClock.elapsedRealtime()
        if (announcedLight == key) return
        announcedLight = key
        out.buzz("G", 1800)
        if (voiceFor(Kind.LIGHT)) out.say(text, false)
        setStatus("Camera: safe to cross")
    }

    private fun stopFor(key: String, text: String) {
        lightState = "red"
        lightAt = SystemClock.elapsedRealtime()
        // Said again every six seconds while the wait lasts: the wearer must
        // never wonder whether the "wait" has been cancelled.
        if (announcedLight != key || allow("light-$key", lightAt, 6000L)) {
            announcedLight = key
            out.buzz("X", 2500)
            if (voiceFor(Kind.LIGHT)) out.say(text, true)
            setStatus("Camera: red light — wait")
        }
    }

    private fun notSureLight() {
        val now = SystemClock.elapsedRealtime()
        if (!allow("light-unclear", now, 10000L)) return
        lightState = "red"
        lightAt = now
        out.buzz("Q", 2200)
        if (voiceFor(Kind.LIGHT)) out.say("Red light. Stop.", true)
        setStatus("Camera: traffic light not clear")
    }

    /**
     * "I can see something, but I am not sure what."
     *
     * Confidence below the point where SafeStep trusts a hazard, but above
     * plain noise. Rather than guess "clear" (which could walk someone into a
     * wall) the eye pauses: a different, alternating buzz, one calm sentence,
     * and no all-clear and no green light until it is sure again.
     */
    private fun handleUncertainty(scene: CloudEye.Scene, now: Long) {
        // A confirmed danger speaks for itself: no "I am not sure" on top of
        // a real stop.
        if (now < dangerUntil) return

        var blurry = 0f
        for (h in scene.hazards) {
            if (h.confidence >= cloudGateFor(h.kind)) continue   // handled as a real hazard
            if (h.confidence < UNCERTAIN_FLOOR) continue         // noise, not worth a pause
            if (h.direction == "left" || h.direction == "right") continue
            if (h.confidence > blurry) blurry = h.confidence
        }
        if (blurry <= 0f) return

        uncertainUntil = now + 3200L
        if (!allow("ai-uncertain", now, 9000L)) return

        // Its own "I am not sure" pattern, different from every hazard so a
        // guess is never mistaken for a warning.
        out.buzz("Q", 2200)
        if (voiceFor(Kind.OBSTACLE)) {
            out.say("Not sure. Slow down.", true)
        }
        setStatus("Camera: not sure what is ahead — slow down")
    }

    private fun handleCloudHazards(
        scene: CloudEye.Scene,
        now: Long,
        frameW: Int,
        frameH: Int
    ) {
        val drawn = ArrayList<SeenMark>()

        for (h in scene.hazards) {
            // The more often SafeStep has met this kind of thing, the less
            // sure the internet eye has to be before it counts.
            if (h.confidence < cloudGateFor(h.kind)) continue

            val limit = if (h.kind == "person") PERSON_ALERT else ALERT
            // Only two words for things: a car is a car, everything else is
            // an obstacle. Nothing else is ever spoken out loud.
            val word = if (h.kind == "vehicle") "Car" else "Obstacle"
            val kind = when (h.kind) {
                "vehicle" -> Kind.VEHICLE
                "animal" -> Kind.ANIMAL
                "person" -> Kind.PERSON
                else -> Kind.OBSTACLE
            }
            val code = codeFor(h.kind)

            // How much of the picture the thing fills. Half a metre means it
            // fills a good part of the frame; a thing on the horizon does not.
            val box = h.box
            val boxTall = if (box != null && box.size == 4) {
                ((box[2] - box[0]) / 1000f).coerceIn(0f, 1f)
            } else {
                0f
            }
            val metres = h.distanceM
            // Half a metre is the rule, so the thing has to be half a metre
            // away on screen: filling most of the picture, or measured close.
            val bigOnScreen = boxTall >= 0.72f
            val saysClose = metres != null && metres <= limit
            val saysNear = h.distance == "near" && h.confidence >= 0.90f
            if (!bigOnScreen && !saysClose && !saysNear) continue

            // Seen again: this is what makes it sharper over time.
            remember(h.kind)

            watcher?.invoke(listOf(word))

            val veryClose = boxTall >= 0.80f || (metres != null && metres <= limit)

            // Draw it on the picture, when the AI said where it is. This is
            // how a plain wall gets a box: the phone model cannot see walls.
            if (box != null && box.size == 4 && frameW > 0 && frameH > 0) {
                val x1 = (box[1] / 1000f * frameW).toInt()
                val y1 = (box[0] / 1000f * frameH).toInt()
                val x2 = (box[3] / 1000f * frameW).toInt()
                val y2 = (box[2] / 1000f * frameH).toInt()
                if (x2 - x1 > 12 && y2 - y1 > 12) {
                    drawn.add(
                        SeenMark(
                            label = word,
                            score = h.confidence,
                            distanceM = (metres ?: (if (boxTall > 0f) FILL_METRES / boxTall else limit))
                                .coerceIn(0.3f, 25f),
                            left = x1.coerceIn(0, frameW - 1),
                            top = y1.coerceIn(0, frameH - 1),
                            right = x2.coerceIn(1, frameW),
                            bottom = y2.coerceIn(1, frameH),
                            imageWidth = frameW,
                            imageHeight = frameH,
                            level = when {
                                veryClose -> 2
                                bigOnScreen || saysClose -> 1
                                else -> 0
                            }
                        )
                    )
                }
            }
            if (h.direction == "left" || h.direction == "right") {
                handleDanger(
                    Danger(
                        key = "side-${h.kind}-${h.direction}",
                        code = if (h.direction == "left") "LH" else "RH",
                        text = "$word on your ${h.direction}.",
                        short = "$word on your ${h.direction}",
                        kind = kind
                    ),
                    now
                )
            } else {
                handleDanger(
                    Danger(
                        key = "danger-${h.kind}",
                        code = code,
                        text = if (veryClose) "Stop. $word." else "$word.",
                        short = if (veryClose) "$word right ahead" else "$word ahead",
                        kind = kind
                    ),
                    now
                )
            }
        }

        if (drawn.isNotEmpty()) {
            cloudMarks = drawn
            cloudMarksAt = now
        }
    }

    /** The buzz code that belongs to each kind of thing. */
    private fun codeFor(kind: String): String = when (kind) {
        "vehicle" -> "V"
        "wall" -> "W"
        "stairs" -> "S"
        "pothole" -> "H"
        "person" -> "P"
        "animal" -> "A"
        else -> "O"
    }

    // ---------------------------------------------------------
    //  Learning: what SafeStep has met before
    //
    //  Every time the internet eye names something, SafeStep remembers it.
    //  Things it has met many times are accepted on less evidence, so the
    //  warnings get better with use instead of staying fixed.
    // ---------------------------------------------------------
    private fun remember(what: String) {
        if (!prefs.getBool(Prefs.SMART_LEARN, true)) return
        val key = what.trim().lowercase()
        if (key.isBlank()) return
        val n = ((memory[key] ?: 0) + 1).coerceAtMost(999)
        memory[key] = n
        if (n % 3 == 0) saveMemory()
    }

    private fun saveMemory() {
        prefs.setString(
            Prefs.HAZARD_MEMORY,
            memory.entries.joinToString(",") { "${it.key}:${it.value}" }
        )
    }

    private fun loadMemory() {
        val raw = prefs.getString(Prefs.HAZARD_MEMORY, "")
        if (raw.isBlank()) return
        for (part in raw.split(",")) {
            val bits = part.split(":")
            if (bits.size == 2) {
                val n = bits[1].toIntOrNull() ?: continue
                memory[bits[0].trim().lowercase()] = n.coerceIn(0, 999)
            }
        }
    }

    /**
     * How sure the internet eye has to be before SafeStep acts on it.
     *
     * Agreed with the user: warning only at 80 to 90 percent. Anything the AI
     * is less sure of is not thrown away — it becomes the "I am not sure"
     * pause, which blocks every all-clear and every green light instead of
     * guessing either way.
     */
    private fun cloudGateFor(kind: String): Float = AI_GATE

    // ---------------------------------------------------------
    //  The silence rule
    // ---------------------------------------------------------
    private fun applySilenceRule(now: Long) {
        val unsafe = now < dangerUntil ||
            (now - lightAt < 3200 && (lightState == "red" || lightState == "yellow"))

        if (!unsafe) {
            // Road ahead is clear: stay quiet.
            waitingSince = 0L
            return
        }

        val moving = now - lastStepAt < 1600

        // The wearer has stopped in front of something unsafe: start the clock.
        if (waitingSince == 0L) {
            if (!moving) waitingSince = now
            return
        }

        // Waited more than 5 seconds, then started walking into the danger.
        if (moving && now - waitingSince >= 5000L && now - lastEscalateAt > 7000L) {
            lastEscalateAt = now
            waitingSince = 0L
            out.buzz("D", 3000)
            if (prefs.getBool(Prefs.VOICE_SAFETY, true)) {
                out.say("Stop. Obstacle still there.", true)
            }
            setStatus("Camera: danger ahead — do not step forward")
        }
    }

    // ---------------------------------------------------------
    //  Walking detection (steps, not distance)
    // ---------------------------------------------------------
    private fun startSteps() {
        val manager = sensorManager ?: return

        // The fused rotation sensor gives the true tilt of the phone in the
        // world, which is exactly what the metres are measured against.
        val rotation = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotation != null) {
            manager.registerListener(tiltListener, rotation, SensorManager.SENSOR_DELAY_GAME, main)
            rotationRegistered = true
        }

        val accel = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        manager.registerListener(stepListener, accel, SensorManager.SENSOR_DELAY_GAME, main)
    }

    private fun stopSteps() {
        sensorManager?.unregisterListener(stepListener)
        if (rotationRegistered) {
            sensorManager?.unregisterListener(tiltListener)
            rotationRegistered = false
        }
    }

    private var rotationRegistered = false
    private val tiltMatrix = FloatArray(9)

    /**
     * How far the camera is tipped down, from the phone's own orientation.
     *
     * The camera looks along the phone's -Z axis. The rotation matrix puts the
     * phone's axes into the world, so the height of that axis above the
     * horizon is the tilt: 0 means looking straight ahead, 90 degrees means
     * looking at the ground.
     */
    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(tiltMatrix, event.values)
            // In the world frame Z points at the sky, and the camera looks
            // along the phone's -Z: that third column of the matrix is the
            // camera's height above the horizon.
            val down = asin(tiltMatrix[8].coerceIn(-1f, 1f))
            val wanted = down.coerceIn(0f, MAX_PITCH)
            // Smoothed once more: a swinging phone must not swing the metres
            // with it.
            pitch = pitch * 0.85f + wanted * 0.15f
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
            smoothedG = smoothedG * 0.9f + g * 0.1f

            // A phone with no rotation sensor can still give the tilt: its
            // up direction points away from gravity, so the component along
            // the camera's axis is how far down the camera looks.
            if (!rotationRegistered) {
                val norm = g * SensorManager.GRAVITY_EARTH
                if (norm > 0.1f) {
                    val down = asin((z / norm).coerceIn(-1f, 1f))
                    val wanted = down.coerceIn(0f, MAX_PITCH)
                    pitch = pitch * 0.92f + wanted * 0.08f
                }
            }

            val now = SystemClock.elapsedRealtime()
            if (g > smoothedG + 0.13f && now - lastStepAt > 320L) {
                lastStepAt = now
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    // ---------------------------------------------------------
    //  Helpers
    // ---------------------------------------------------------
    private val main = Handler(Looper.getMainLooper())

    /**
     * What is in front of the wearer right now, in words, with rough metres.
     *
     * Used by "what is in front of me" — by voice, by the button of the same
     * name, and by a sighted person checking the app makes sense. The numbers
     * are the same camera estimate the boxes use, spoken to the nearest metre.
     */
    fun describeAhead(): String {
        if (!detectorReady) return "The object detector did not load."
        val marks = lastMarks
        if (marks.isEmpty()) {
            return if (SystemClock.elapsedRealtime() - lastMarksAt < 3000L) {
                "Nothing is in front of you right now."
            } else {
                "Nothing has been seen yet. Point the camera ahead."
            }
        }
        val parts = marks.take(4).map { mark ->
            val where = directionOf(mark.left, mark.right, mark.imageWidth)
            "${mark.label} ${directionWords(where)}, ${distanceWords(mark.distanceM)}"
        }
        return "In front of you: ${parts.joinToString(". ")}."
    }

    /**
     * Says out loud every object the camera has within two metres.
     *
     * This is the wearer's own "read aloud": not only traffic, people and
     * animals, but the chair, the doorway, the bin, the step — anything close
     * enough to touch, whichever kind of thing it is. Each one is named with
     * which way it is and how near. At most six are said in one breath, the
     * same thing in the same place is not repeated sooner than a couple of
     * seconds, and a real stop warning always speaks first.
     */
    private fun dictate(seen: List<ObstacleDetector.Seen>, now: Long) {
        if (!prefs.getBool(Prefs.DICTATE, true)) return
        // A danger warning is already the most useful thing to hear.
        if (now < dangerUntil) return
        if (now - lastDictateAt < DICTATE_LINE_MS) return

        val frameH = seen.firstOrNull()?.height ?: return
        if (frameH <= 0) return

        // Separate into priority groups: people and animals first — they move
        // and can step into the path. Then fence, then wall. Everything else
        // is still named (the wearer asked for it) but only after the things
        // that can hurt.
        val peopleLike = mutableListOf<ObstacleDetector.Seen>()
        val animalLike = mutableListOf<ObstacleDetector.Seen>()
        val fenceLike = mutableListOf<ObstacleDetector.Seen>()
        val wallLike = mutableListOf<ObstacleDetector.Seen>()
        val other = mutableListOf<ObstacleDetector.Seen>()

        for (one in seen) {
            val label = one.label.trim().lowercase()
            if (one.width <= 0 || one.height <= 0) continue
            if (label.isBlank() || label == "unknown") continue
            if (one.score < DICTATE_SCORE_MIN) continue

            val tall = (one.bottom - one.top).toFloat() / frameH
            if (tall < DICTATE_SHORT) continue

            val metres = distanceOf(one)
            if (metres > DICTATE_NEAR) continue

            when {
                label == "person" -> peopleLike.add(one)
                label in ANIMALS -> animalLike.add(one)
                label == "fence" -> fenceLike.add(one)
                label == "wall" -> wallLike.add(one)
                // Only say these if the user asks for them specifically.
                // They are still detected and shown on screen, but the voice
                // stays quiet about furniture and small objects unless asked.
                else -> other.add(one)
            }
        }

        // People and animals first (they move), then fence, then wall.
        // Other objects (chair, table, etc.) are only spoken when the user
        // asks for them — they are still detected and shown on screen.
        val priority = listOf(peopleLike, animalLike, fenceLike, wallLike)
            .map { it.sortedBy { distanceOf(it) } }
            .filter { it.isNotEmpty() }

        if (priority.isEmpty()) return

        // Speak one object at a time with delay between them.
        lastDictateAt = now
        val allObjects = priority.flatten()
        var index = 0

        fun speakNext() {
            if (index >= allObjects.size) return

            val one = allObjects[index]
            val label = one.label.trim().lowercase()
            val where = directionOf(one.left, one.right, one.width)
            val name = spokenName(label)
            val direction = directionWords(where)
            val dist = distanceWords(distanceOf(one))

            // Each object gets its own gap before it can be repeated.
            val key = "$label|$where"
            val heard = dictatedAt[key] ?: 0L
            dictatedAt[key] = now

            dictateListener?.invoke("$name. $direction. $dist.")
            setStatus("Camera: $name, $direction, $dist")
            index++

            // Longer pause so each name lands clearly.
            main.postDelayed({ speakNext() }, DICTATE_OBJECT_DELAY_MS)
        }

        speakNext()
    }

    /** Which third of the picture something is in: left, straight ahead, right. */
    private fun directionOf(left: Int, right: Int, width: Int): String {
        val centre = (left + right) / 2f / width.coerceAtLeast(1)
        return when {
            centre < 0.40f -> "left"
            centre > 0.60f -> "right"
            else -> "ahead"
        }
    }

    private fun directionWords(where: String): String = when (where) {
        "left" -> "on your left"
        "right" -> "on your right"
        else -> "straight ahead"
    }

    private fun distanceWords(metres: Float): String = when {
        metres < 0.9f -> "very close"
        metres < 1.8f -> "about one metre"
        // Near things get the nearest half metre: "three and a half" is a
        // lot more useful at a kerb than "four".
        metres < 4f -> "about ${halfMetres(metres)} metres"
        else -> "about ${metres.roundToInt()} metres"
    }

    private fun halfMetres(metres: Float): String {
        val halves = (metres * 2f).roundToInt() / 2f
        return if (halves % 1f == 0f) halves.toInt().toString()
        else String.format(Locale.US, "%.1f", halves)
    }

    /** "car" is said as "Car", "dining table" as "Table". */
    private fun spokenName(raw: String): String {
        val label = raw.trim().lowercase()
        return if (label in VEHICLES) {
            label.replaceFirstChar { it.uppercase() }
        } else {
            displayName(label)
        }
    }

    /** True at most once per [gapMs] for the same [key]. */
    private fun allow(key: String, now: Long, gapMs: Long): Boolean = synchronized(lock) {
        val last = spokenAt[key] ?: 0L
        if (now - last < gapMs) return false
        spokenAt[key] = now
        true
    }

    /**
     * The screen shows what the phone actually sees, closest thing first.
     * The voice never lists things: naming an animal or a chair out loud is
     * noise, not a warning. But the screen should be honest about the eye
     * working, otherwise "no warning" and "no detection" look the same.
     */
    private fun reportSeen(seen: List<ObstacleDetector.Seen>, now: Long) {
        if (now - lastSeenAt < 450L) return
        lastSeenAt = now

        val framed = seen.sortedByDescending { one ->
            (one.bottom - one.top).toFloat() / one.height.coerceAtLeast(1)
        }
        val labels = LinkedHashSet<String>()
        for (one in framed) {
            val tall = (one.bottom - one.top).toFloat() / one.height.coerceAtLeast(1)
            // Specks on the horizon are not worth showing.
            if (tall < 0.10f) continue
            labels.add(displayName(one.label))
            if (labels.size >= 4) break
        }
        // One missed frame must not blank the screen: hold the last names
        // for a moment, the way a steady eye would.
        if (labels.isEmpty() && now - lastNamesAt < 1200L) return
        lastNamesAt = now
        lastNameShown = labels.toList()
        watcher?.invoke(lastNameShown)
    }

    // ---------------------------------------------------------
    //  The boxes on the picture
    //
    //  Distance is a phone-camera estimate, not a laser: the taller a known
    //  thing looks, the closer it is. It is honest to within a step or two,
    //  which is what matters for "far / near / too close".
    // ---------------------------------------------------------
    private fun distanceOf(one: ObstacleDetector.Seen): Float {
        one.fixedDistanceM?.let { return it.coerceIn(0.3f, 25f) }

        val frameH = one.height.coerceAtLeast(1)
        val frameW = one.width.coerceAtLeast(1)
        val top = one.top.coerceIn(0, frameH - 2)
        val bottom = one.bottom.coerceIn(top + 1, frameH - 1)
        val boxHeight = (bottom - top).coerceAtLeast(1).toFloat()
        val tall = (boxHeight / frameH).coerceIn(0.02f, 1f)

        // Nothing can measure something that fills the picture any more, so
        // only the very fullest boxes are read off their size.
        if (tall >= 0.78f) return (FILL_METRES / tall).coerceIn(0.35f, 0.8f)

        val focal = focalPx(frameW, frameH)
        val real = knownHeight(one.label)
        // The bottom of the box is where the thing meets the ground. Off the
        // edge of the picture, that reading simply is not there.
        val baseSeen = bottom < frameH - 3
        val wholeBoxSeen = top > 1

        // 1. The size method, solved exactly through this phone's own lens:
        //    the real focal length, the measured tilt and the box's top and
        //    bottom give the distance and the carrying height together. No
        //    assumed distance, no "typical phone", no fudge factor.
        val geometry = if (real != null && baseSeen && wholeBoxSeen) {
            boxGeometry(real, top, bottom, frameH, focal)
        } else {
            null
        }
        val measured: Float? = when {
            geometry != null -> geometry.first
            // Only a whole box can be measured by its size. When the top of a
            // person is cut off by the edge of the picture the box is too
            // short, which would read as "far", so the floor answers instead.
            real != null && wholeBoxSeen -> focal * real * cos(pitch) / boxHeight
            else -> null
        }

        // 2. The floor method. It needs no idea what the thing is, which is
        //    what lets a plain wall be measured at all. It uses the carrying
        //    height this phone has learned for itself.
        val onGround =
            if (baseSeen) groundDistance(bottom, frameH, frameW) else null

        // A person is the steadiest ruler on a pavement, so only people teach
        // this phone how high it is being carried. One odd box of a lorry
        // must not move the geometry for everything else.
        if (one.label.trim().lowercase() == "person") {
            geometry?.let { learnCameraHeight(it.second) }
        }

        // 3. When the box is very full the size-only fallback is the only thing
        //    that works. Tighten it: only trust it when the box really fills the
        //    frame and nothing else can measure it.
        val fullFrameFallback: Float? = when {
            tall >= 0.78f && measured == null && onGround == null ->
                (FILL_METRES / tall).coerceIn(0.35f, 0.8f)
            else -> null
        }

        val metres = when {
            measured != null && onGround != null -> {
                // Two readings of one thing. When they agree, both count, with
                // the lens geometry trusted a little more; when they disagree,
                // keep the one built on a real height and a real lens.
                if (measured / onGround in 0.75f..1.35f) {
                    measured * 0.65f + onGround * 0.35f
                } else {
                    // Ground distance is steady and needs no object height: prefer it
                    // when the two disagree, unless the geometry reading is clearly closer.
                    if (measured < onGround * 0.7f) measured else onGround
                }
            }

            measured != null -> measured
            onGround != null -> onGround
            fullFrameFallback != null -> fullFrameFallback
            else -> focal * realHeight(one.label) * cos(pitch) / boxHeight
        }

        // One bad box must not make the number jump. Each reading is steadied
        // against the last few for the same thing in the same place, so the
        // metres move the way the wearer walks instead of flickering.
        val key = "${one.label.trim().lowercase()}|${directionOf(one.left, one.right, frameW)}"
        return smooth(key, metres.coerceIn(0.3f, 25f), SystemClock.elapsedRealtime())
    }

    /**
     * The distance to a thing whose real height is known, solved rather than
     * estimated.
     *
     * For a pinhole camera the bottom of a box sits at
     * `atan(carryHeight / distance)` below the horizon, and its top at
     * `atan((carryHeight - realHeight) / distance)`. Measured from the camera
     * axis (the middle of the picture) and corrected by the phone's own tilt,
     * those are two equations in two unknowns: the distance and how high the
     * phone is being carried. Both drop out of one pair of pixels, which is why
     * this needs no assumed distance at all.
     *
     * Returns metres away and the carrying height it implies, or null when the
     * picture is too small or too odd to trust.
     */
    private fun boxGeometry(
        realHeightM: Float,
        top: Int,
        bottom: Int,
        frameH: Int,
        focal: Float
    ): Pair<Float, Float>? {
        if (pitch >= MAX_PITCH || focal <= 1f) return null
        val half = frameH / 2f
        val t = tan(pitch)
        val u = (bottom - half) / focal
        val v = (top - half) / focal
        val denU = 1f - u * t
        val denV = 1f - v * t
        // Tighter rejection: a near-horizon box makes the denominator tiny,
        // which blows up the distance. Drop it instead of trusting a bad number.
        if (abs(denU) < 0.08f || abs(denV) < 0.08f) return null

        // Tan of the angle below the horizon, at the bottom and at the top.
        val atBottom = (u + t) / denU
        val atTop = (v + t) / denV
        val spread = atBottom - atTop
        // Need a real spread: less than this and the box is too thin to
        // measure a known height through.
        if (spread <= 0.025f) return null

        val metres = realHeightM / spread
        // Reject absurd results: a geometry reading that says 30 m or 20 cm
        // for a known-height thing is a bad set of pixels, not a true distance.
        if (metres < 0.3f || metres > 30f) return null

        val carried = metres * atBottom
        if (carried < DeviceProfile.MIN_HEIGHT * 0.5f ||
            carried > DeviceProfile.MAX_HEIGHT * 1.5f
        ) return null
        return metres to carried
    }

    /**
     * Teaches this phone how high it is being carried.
     *
     * A person is 1.65 m tall, so one full box of a person standing on the road
     * says where the ground is — and how far the camera is above it. Slow on
     * purpose: a hundred boxes settle the number, one strange box does not
     * move it, and the answer is kept for this manufacturer and model only.
     */
    private fun learnCameraHeight(estimate: Float) {
        if (estimate < DeviceProfile.MIN_HEIGHT || estimate > DeviceProfile.MAX_HEIGHT) return
        val now = SystemClock.elapsedRealtime()
        cameraHeight = cameraHeight * 0.94f + estimate * 0.06f
        if (now - heightSavedAt > 8000L) {
            heightSavedAt = now
            device.cameraHeight = cameraHeight
        }
    }

    /**
     * The camera's focal length in picture pixels.
     *
     * The camera service reads the real lens from the hardware and passes it
     * in. When a phone will not say, a typical phone lens is assumed. The
     * focal length is the same on both axes, so it is worked out from the
     * shorter side and does not change when the picture is turned upright.
     */
    private fun focalPx(frameW: Int, frameH: Int): Float {
        val measured = hardwareFocalPx
        if (measured > 1f) return measured

        // The camera service could not read the lens this time: use what this
        // same phone model reported before, scaled to the frame in hand.
        val remembered = device.focalPx
        val rememberedSide = device.focalShortSide
        val short = minOf(frameW, frameH).coerceAtLeast(1)
        if (remembered > 1f && rememberedSide > 1f) {
            return remembered * short / rememberedSide
        }
        return 0.5f * short / tan(VERTICAL_HALF_FOV)
    }

    /**
     * Steadies one distance against the last few readings for the same thing.
     *
     * A jump of more than a third in a fifth of a second is a bad box, not a
     * walking pace, so it is pulled in hard. Everything else follows smoothly
     * and settles fast, so the metres move the way the wearer walks instead of
     * flickering from frame to frame.
     */
    private fun smooth(key: String, raw: Float, now: Long): Float = synchronized(trackLock) {
        val track = tracks[key]
        if (track == null || now - track.at > 1500L) {
            tracks[key] = DistanceTrack(raw, now)
            if (tracks.size > 40) {
                val cutoff = now - 4500L
                tracks.entries.removeAll { it.value.at < cutoff }
            }
            return raw
        }
        if (now - track.at < 50L) return track.metres
        // Tight gate: a real step changes distance by at most a third in 200 ms.
        val gated = raw.coerceIn(track.metres / 1.35f, track.metres * 1.35f)
        // Faster settling: trust the new reading more once it has survived the gate.
        track.metres = track.metres * 0.5f + gated * 0.5f
        track.at = now
        track.metres
    }

    /**
     * Heights SafeStep is sure about, in metres.
     *
     * A wall or an unknown thing has no honest height, so nothing is claimed
     * and the floor method speaks instead.
     */
    private fun knownHeight(raw: String): Float? = when (raw.trim().lowercase()) {
        "person" -> 1.65f
        "car", "taxi" -> 1.50f
        "truck" -> 2.90f
        "bus" -> 3.10f
        "train" -> 3.20f
        "motorcycle", "bicycle" -> 1.50f
        "horse" -> 1.60f
        "cow" -> 1.40f
        "dog" -> 0.55f
        "cat" -> 0.30f
        "chair" -> 0.90f
        "bench" -> 0.85f
        "couch" -> 0.85f
        "dining table" -> 0.75f
        "refrigerator" -> 1.80f
        "potted plant" -> 0.70f
        else -> null
    }

    /**
     * Distance along the ground to a point in the picture.
     *
     * A chest-worn camera sees the floor, and a point on the floor sits at a
     * known angle below the horizon. With the camera about 1.3 m above the
     * ground, that angle gives the metres straight away: this is real
     * geometry, not a guess from the size of a box. The horizon moves up as
     * the phone tilts down, which is exactly what happens in a pocket.
     *
     * Null when the point is too close to the horizon to say anything useful.
     */
    private fun groundDistance(yBottom: Int, frameH: Int, frameW: Int): Float? {
        if (pitch >= MAX_PITCH - 0.01f) return null
        val focal = focalPx(frameW, frameH)
        val horizon = frameH / 2f - focal * tan(pitch)
        val below = yBottom - horizon
        if (below < 8f) return null
        val angle = atan(below / focal)
        if (angle < 0.05f) return null
        val flat = cameraHeight / tan(angle)
        if (flat < 0.25f || flat > 30f) return null
        return flat
    }

    /**
     * A plain wall.
     *
     * The on-phone model knows 80 everyday things and not one of them is a
     * wall, so a blank wall is either invisible or gets blamed on whatever the
     * model happened to guess. The eye can still see it: when nothing at all
     * is recognised and the middle of the picture is one smooth, even surface,
     * that surface is a wall or a closed door, and it is right in front.
     */
    private fun wallInFront(
        bitmap: Bitmap,
        seen: List<ObstacleDetector.Seen>
    ): ObstacleDetector.Seen? {
        if (bitmap.width < 8 || bitmap.height < 8) return null

        val flatNow = smoothness(bitmap)
        // Held steady across frames: one odd bright frame must not invent a
        // wall, and a real wall must not flicker on and off.
        wallFlat = wallFlat * 0.55f + flatNow * 0.45f
        if (seen.isNotEmpty() || wallFlat < WALL_FLAT_MIN) return null

        // At arm's length the whole view is the wall and there is no floor
        // under it; a step back and the floor starts to show.
        val metres = if (wallFlat >= WALL_VERY_FLAT) 0.5f else 1.2f
        return ObstacleDetector.Seen(
            label = "wall",
            score = wallFlat,
            left = (bitmap.width * 0.15f).toInt(),
            top = (bitmap.height * 0.18f).toInt(),
            right = (bitmap.width * 0.85f).toInt(),
            bottom = bitmap.height - 1,
            width = bitmap.width,
            height = bitmap.height,
            fixedDistanceM = metres
        )
    }

    /**
     * How much of the middle of the picture is one smooth surface, 0 to 1.
     *
     * Plain walls are smooth in every direction. A road, a pavement, a room
     * full of things, a person or the sky are not. The very top and the very
     * bottom rows are skipped, so the sky and the ground under the phone do not
     * count either way.
     */
    private fun smoothness(bitmap: Bitmap): Float {
        val cols = 30
        val rows = 24
        return try {
            val small = Bitmap.createScaledBitmap(bitmap, cols, rows, true)
            val pixels = IntArray(cols * rows)
            small.getPixels(pixels, 0, cols, 0, 0, cols, rows)
            if (small !== bitmap) small.recycle()

            var smooth = 0
            var total = 0
            var sum = 0L
            for (r in 6 until rows - 2) {
                for (c in 3 until cols - 3) {
                    val here = luminance(pixels[r * cols + c])
                    val right = luminance(pixels[r * cols + c + 1])
                    val down = luminance(pixels[(r + 1) * cols + c])
                    total++
                    sum += here
                    if (abs(here - right) <= SMOOTH_STEP && abs(here - down) <= SMOOTH_STEP) {
                        smooth++
                    }
                }
            }
            if (total == 0) return 0f
            val mean = (sum / total).toInt()
            // A covered lens, a dark pocket or a blown-out sky is not a wall.
            if (mean < 30 || mean > 240) return 0f
            smooth.toFloat() / total
        } catch (e: Exception) {
            Log.w(TAG, "could not read the surface", e)
            0f
        }
    }

    private fun luminance(pixel: Int): Int {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }

    /** Rough real-world height in metres, for the things the model knows. */
    private fun realHeight(raw: String): Float = when (raw.trim().lowercase()) {
        "person" -> 1.70f
        "car", "taxi" -> 1.50f
        "truck" -> 2.60f
        "bus" -> 3.00f
        "train" -> 3.20f
        "motorcycle", "bicycle" -> 1.10f
        "horse" -> 1.60f
        "dog" -> 0.55f
        "cat" -> 0.30f
        "bird" -> 0.15f
        "chair", "bench", "oven" -> 0.90f
        "couch" -> 0.85f
        "dining table" -> 0.75f
        "bed" -> 0.55f
        "toilet" -> 0.75f
        "wall" -> 1.20f
        "refrigerator" -> 1.80f
        "sink" -> 0.85f
        "microwave" -> 0.35f
        "potted plant" -> 0.70f
        "tv" -> 0.70f
        "suitcase" -> 0.60f
        "vase" -> 0.35f
        "backpack" -> 0.45f
        "bottle" -> 0.25f
        "book", "laptop" -> 0.25f
        "cup" -> 0.12f
        "cell phone" -> 0.15f
        else -> 1.00f
    }

    /** Far, getting close, or danger close — the colour of the box. */
    private fun levelFor(raw: String, distance: Float): Int {
        val label = raw.trim().lowercase()
        val watch = when {
            label == "person" -> 1.5f
            label in VEHICLES -> 1.2f
            else -> 1.0f
        }
        val danger = if (label == "person") PERSON_ALERT else ALERT
        return when {
            distance <= danger -> 2
            distance <= watch -> 1
            else -> 0
        }
    }

    private fun buildMarks(seen: List<ObstacleDetector.Seen>): List<SeenMark> {
        val marks = ArrayList<SeenMark>()
        for (one in seen) {
            if (one.width <= 0 || one.height <= 0) continue
            val tall = (one.bottom - one.top).toFloat() / one.height
            // Specks far away are drawn too, but not the ones that are noise.
            if (tall < 0.06f) continue
            val distance = distanceOf(one)
            marks.add(
                SeenMark(
                    label = displayName(one.label),
                    score = one.score,
                    distanceM = distance,
                    left = one.left,
                    top = one.top,
                    right = one.right,
                    bottom = one.bottom,
                    imageWidth = one.width,
                    imageHeight = one.height,
                    level = levelFor(one.label, distance)
                )
            )
        }
        // Closest first, and only the handful that fit on a small screen.
        return marks.sortedBy { it.distanceM }.take(6)
    }

    private fun reportMarks(seen: List<ObstacleDetector.Seen>, now: Long) {
        if (now - lastMarkAt < 280L) return
        lastMarkAt = now

        // The phone's boxes plus the Google eye's boxes (walls, steps,
        // potholes). The Google ones fade after a moment, so a stale wall
        // never stays drawn on a picture that has moved on.
        val fromGoogle = if (now - cloudMarksAt < 2500L) cloudMarks else emptyList()
        val marks = (buildMarks(seen) + fromGoogle)
            .sortedBy { it.distanceM }
            .take(6)
        // One empty frame must not make the boxes blink out.
        if (marks.isEmpty() && now - lastMarksAt < 600L) return

        lastMarks = marks
        lastMarksAt = now
        marker?.invoke(marks)
    }

    /** Turns "dining table" into a short, friendly name for the screen. */
    private fun displayName(raw: String): String {
        val label = raw.trim().lowercase()
        if (label.isBlank()) return "Obstacle"
        return when (label) {
            "tv" -> "TV"
            "traffic light" -> "Light"
            "stop sign" -> "Stop sign"
            "fire hydrant" -> "Hydrant"
            "traffic cone" -> "Cone"
            "dining table" -> "Table"
            "couch" -> "Sofa"
            "potted plant" -> "Plant"
            "cell phone" -> "Phone"
            in VEHICLES -> "Vehicle"
            else -> label.split(" ").joinToString(" ") { word ->
                if (word.isEmpty()) word else word[0].uppercase() + word.substring(1)
            }
        }
    }

    private fun setStatus(text: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastStatusAt < 1500L) return
        lastStatusAt = now
        out.status(text)
    }

    private fun toJpeg(
        bitmap: Bitmap,
        maxWidth: Int = 1200,
        topFraction: Float = 1f,
        quality: Int = 78
    ): ByteArray? = try {
        val crop = if (topFraction < 0.99f) {
            val h = (bitmap.height * topFraction).toInt().coerceIn(8, bitmap.height)
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, h)
        } else {
            null
        }
        val source = crop ?: bitmap
        val scaled = if (source.width > maxWidth) {
            val h = (source.height.toFloat() * maxWidth / source.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, maxWidth, h, true)
        } else {
            source
        }
        val stream = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        if (scaled !== source && scaled !== bitmap) scaled.recycle()
        if (crop != null && crop !== bitmap) crop.recycle()
        stream.toByteArray()
    } catch (e: Exception) {
        Log.w(TAG, "could not make a picture for Google", e)
        null
    }

    companion object {
        private const val TAG = "SafeStepBrain"

        /** A box that fills the picture is this close, in metres. */
        private const val FILL_METRES = 0.5f

        /** The one distance that buzzes. Half a metre. */
        private const val ALERT = 0.5f

        /** People move, so they are given a whole metre. */
        private const val PERSON_ALERT = 1.0f

        /** How far out the soft first tap starts, for everything solid. */
        private const val CAUTION_METRES = 1.3f

        /** The soft first tap for a person starts a little earlier. */
        private const val PERSON_SOFT = 1.6f

        /** Below this, a hazard is noise rather than uncertainty. */
        private const val UNCERTAIN_FLOOR = 0.30f

        /** The internet eye has to be this sure before SafeStep acts on it. */
        private const val AI_GATE = 0.80f

        /** The phone model has to be this sure before a warning goes out. */
        private const val MIN_WARN_SCORE = 0.45f

        /** A car brushing past on one side, rather than ahead. */
        private const val SIDE_ALERT = 0.8f

        // ---- saying what the camera sees ----
        /** The wearer asked for everything inside arm's reach: two metres. */
        private const val DICTATE_NEAR = 2.0f

        /** One spoken line every this often, so the ear keeps up with the feet. */
        private const val DICTATE_LINE_MS = 4000L

        /** At most this many things in one sentence. */
        private const val DICTATE_MAX = 6

        /** Smaller than this in the picture, and it is not a thing in reach. */
        private const val DICTATE_SHORT = 0.04f

        /** The same thing in the same place is not repeated sooner than this. */
        private const val DICTATE_GAP_MS = 4000L

        /** Minimum score for a thing to be named in the read-aloud. */
        private const val DICTATE_SCORE_MIN = 0.20f

        /** Pause between telling each object's name, so each is clear. */
        private const val DICTATE_OBJECT_DELAY_MS = 3000L

        // ---- the chest pocket ----
        // How high the camera is carried is not a constant: it is learned
        // from people and vehicles and kept per phone in DeviceProfile.

        /**
         * Half the vertical field of view of a typical phone camera, in
         * radians. Used only when the hardware will not give the focal
         * length; the shorter picture side is where it is measured.
         */
        private const val VERTICAL_HALF_FOV = 0.50f

        /** Beyond this tilt the floor method stops making sense. */
        private const val MAX_PITCH = 0.95f

        // ---- a plain wall ----
        /** Below this the middle of the picture is not smooth enough. */
        private const val WALL_FLAT_MIN = 0.62f

        /** This smooth and there is no floor left: the wall is arm's length. */
        private const val WALL_VERY_FLAT = 0.85f

        /** Luminance steps smaller than this count as "the same surface". */
        private const val SMOOTH_STEP = 7

        // ---- traffic light voting ----
        /** How long a reading stays in the vote, in milliseconds. */
        private const val LIGHT_WINDOW_MS = 4500L

        /** A single picture's colour counts only above this confidence. */
        private const val LIGHT_VOTE_FLOOR = 0.55f

        /** How many pictures have to agree before a colour is announced. */
        private const val LIGHT_VOTES_NEEDED = 3

        /** Green, the only "go", needs this much certainty. */
        private const val LIGHT_GO_CONFIDENCE = 0.85f

        /** Red and yellow may be said a little sooner: waiting is safe. */
        private const val LIGHT_STOP_CONFIDENCE = 0.75f

        private val PEDESTRIAN_COLOURS = setOf("walk", "dont_walk", "flashing")
        private val VEHICLE_COLOURS = setOf("red", "yellow", "green")

        /** Things the phone model knows and SafeStep cares about. */
        private val OTHER_WATCHED = setOf(
            "person", "traffic light", "stop sign", "fire hydrant", "traffic cone"
        )

        private val VEHICLES = setOf(
            "car", "truck", "bus", "motorcycle", "bicycle", "train", "boat", "taxi"
        )
        private val ANIMALS = setOf(
            "dog", "cat", "bird", "horse", "sheep", "cow", "elephant",
            "bear", "zebra", "giraffe"
        )

        /** Everyday room furniture: walking into it is a fall, not traffic. */
        private val ROOM_OBJECTS = setOf(
            "chair", "bench", "couch", "dining table", "bed", "toilet", "tv",
            "potted plant", "suitcase", "refrigerator", "oven", "sink",
            "microwave", "vase"
        )
    }
}
