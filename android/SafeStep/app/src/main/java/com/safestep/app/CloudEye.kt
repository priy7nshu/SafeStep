package com.safestep.app

import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * The internet eye: Google's AI looks at one picture and answers with a tiny
 * block of JSON.
 *
 * This is the part that can recognise a red / yellow / green light, a pothole,
 * a wall or steps — things the small on-phone model was never trained on.
 * It is optional: switch it off and the on-phone eye keeps working.
 *
 * Two signals are read separately, because they are not the same thing:
 *  - [Scene.pedestrianLight] is the small signal for people on foot: a green
 *    walking person, a red standing person, a red hand.
 *  - [Scene.vehicleLight] is the big three-lamp signal that faces cars.
 * Only the pedestrian signal can ever say "cross". A green lamp for cars is
 * reported as green for cars, and SafeStep treats it as danger.
 */
class CloudEye(private val prefs: Prefs) {

    data class Hazard(
        val kind: String,
        val direction: String,
        val distance: String,
        val confidence: Float,
        /** Rough metres away, when the AI can tell. Null if it could not. */
        val distanceM: Float? = null,
        /**
         * Where the thing is in the picture: ymin, xmin, ymax, xmax on a
         * 0..1000 scale. Null when the AI could not place it.
         */
        val box: List<Float>? = null
    )

    data class Scene(
        /** "walk", "dont_walk", "flashing" or "none". */
        val pedestrianLight: String,
        val pedestrianConfidence: Float,
        /** "red", "yellow", "green" or "none" — the light for cars. */
        val vehicleLight: String,
        val vehicleConfidence: Float,
        val hazards: List<Hazard>,
        val pathClear: Boolean,
        val note: String
    )

    /** Last failure, so the app can say "the Google key is wrong" instead of nothing. */
    var lastError: String? = null
        private set

    /**
     * Blocking call: run it on a background thread, never on the camera thread
     * or the screen thread.
     */
    fun analyse(jpeg: ByteArray, zoom: ByteArray? = null): Scene? {
        lastError = null
        val key = cleanKey(prefs.getString(Prefs.GEMINI_KEY, ""))
        if (key.isBlank()) {
            lastError = "no key"
            return null
        }

        val body = buildRequest(jpeg, zoom)
        var lastCode = 0
        var lastText = ""

        // Google renames and retires model names, and an old name is answered
        // with a 404 even though the key is perfectly good. So the name is not
        // trusted: each one is tried in turn, and the one that answers is
        // remembered for the next picture.
        for (model in modelsToTry()) {
            val (code, text) = post(model, key, body)
            if (code == -1) return null          // post() already set lastError
            if (code == 200) {
                remember(model)
                return parse(text)
            }
            lastCode = code
            lastText = text
            if (code == 404) continue
            lastError = "HTTP $code"
            Log.w(TAG, "Gemini error $code on $model: ${text.take(300)}")
            return null
        }

        lastError = "HTTP $lastCode"
        Log.w(TAG, "No Gemini model answered: ${lastText.take(300)}")
        return null
    }

    /**
     * One small call to the plain-text endpoint: is this key accepted, and
     * which model name answers it today? Returns a sentence for the Settings
     * page, so a helper can see what Google said instead of guessing.
     *
     * Blocking: run it on a background thread.
     */
    fun checkKey(rawKey: String): String {
        val key = cleanKey(rawKey)
        if (key.isBlank()) return "No key to check."

        var lastCode = 0
        var lastText = ""
        for (model in modelsToTry()) {
            val (code, text) = post(model, key, textBody("Reply with the single word OK."))
            if (code == -1) return "Could not reach Google: ${lastError ?: "network"}"
            if (code == 200) {
                remember(model)
                return "Key works. Google answered with $model."
            }
            lastCode = code
            lastText = text
            if (code == 404) continue
            break
        }
        return "Key saved, but Google said no: ${reasonFor(lastCode, lastText)}"
    }

    // ---------------------------------------------------------
    //  Talking to Google
    // ---------------------------------------------------------
    /**
     * One request, and never an exception out of here: the caller only needs
     * the HTTP code and the answer's text. A code of -1 means the phone could
     * not reach Google at all.
     */
    private fun post(model: String, key: String, body: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            )
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                // A picture plus a zoom, read by a thinking model on a free key
                // is slow. Twelve seconds cut good answers off in the middle.
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val text = if (code == 200) {
                BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            } else {
                conn.errorStream?.let { stream ->
                    BufferedReader(InputStreamReader(stream)).use { it.readText() }
                } ?: ""
            }
            code to text
        } catch (e: Exception) {
            lastError = e.message ?: "network"
            Log.w(TAG, "Gemini call failed", e)
            -1 to ""
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun textBody(ask: String): String = JSONObject()
        .put(
            "contents",
            JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", ask)))
            )
        )
        .toString()

    /** The model names to try, the chosen one first and the stable ones after it. */
    private fun modelsToTry(): List<String> {
        val list = ArrayList<String>()
        val chosen = prefs.getString(Prefs.GEMINI_MODEL, "").trim()
        if (chosen.isNotBlank()) list.add(chosen)
        for (model in MODEL_FALLBACKS) if (model !in list) list.add(model)
        return list
    }

    /** The name that answered, so the next call goes straight to it. */
    private fun remember(model: String) {
        if (prefs.getString(Prefs.GEMINI_MODEL, "") != model) {
            prefs.setString(Prefs.GEMINI_MODEL, model)
        }
    }

    /** Why Google refused, in words a helper can act on. */
    private fun reasonFor(code: Int, body: String): String {
        val detail = errorMessage(body)
        val tail = if (detail.isBlank()) "" else " — $detail"
        return when (code) {
            400 -> "the key is not a working Gemini key$tail"
            403 -> "this key is not allowed to use Gemini$tail"
            404 -> "no Gemini model is available for this key$tail"
            429 -> "the free allowance for now is used up. Try again later"
            in 500..599 -> "Google is having trouble. Try again in a minute"
            else -> "HTTP $code$tail"
        }
    }

    /** Google's own sentence about a refusal, when there is one. */
    private fun errorMessage(body: String): String = try {
        JSONObject(body).optJSONObject("error")?.optString("message", "")?.take(140).orEmpty()
    } catch (e: Exception) {
        ""
    }

    // ---------------------------------------------------------
    //  Request
    // ---------------------------------------------------------
    private fun buildRequest(jpeg: ByteArray, zoom: ByteArray?): String {
        val picture = JSONObject().put(
            "inline_data",
            JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        )

        val parts = JSONArray()
            .put(picture)

        // A signal head is small in a wide picture, and a small light is the
        // one thing the eye gets wrong. The zoomed copy of the top of the same
        // moment makes the lamp itself big enough to read.
        if (zoom != null && zoom.isNotEmpty()) {
            parts.put(
                JSONObject()
                    .put("text", "The next picture is a ZOOM of the upper part of the same scene: " +
                        "read the traffic signals from it, and the hazards from the first picture.")
                    .put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", Base64.encodeToString(zoom, Base64.NO_WRAP))
                    )
            )
        }

        parts.put(JSONObject().put("text", PROMPT))

        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0)
                    .put("responseMimeType", "application/json")
                    .put("responseSchema", schema())
            )
            .toString()
    }

    private fun schema(): JSONObject {
        val hazard = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("kind", JSONObject().put("type", "STRING"))
                    .put("direction", JSONObject().put("type", "STRING"))
                    .put("distance", JSONObject().put("type", "STRING"))
                    .put("distance_m", JSONObject().put("type", "NUMBER"))
                    .put("confidence", JSONObject().put("type", "NUMBER"))
                    .put(
                        "box",
                        JSONObject()
                            .put("type", "ARRAY")
                            .put("items", JSONObject().put("type", "NUMBER"))
                    )
            )
            .put(
                "required",
                JSONArray().put("kind").put("direction").put("distance").put("confidence")
            )

        return JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("pedestrian_light", JSONObject().put("type", "STRING"))
                    .put("pedestrian_confidence", JSONObject().put("type", "NUMBER"))
                    .put("vehicle_light", JSONObject().put("type", "STRING"))
                    .put("vehicle_confidence", JSONObject().put("type", "NUMBER"))
                    .put(
                        "hazards",
                        JSONObject().put("type", "ARRAY").put("items", hazard)
                    )
                    .put("path_clear", JSONObject().put("type", "BOOLEAN"))
                    .put("note", JSONObject().put("type", "STRING"))
            )
            .put(
                "required",
                JSONArray()
                    .put("pedestrian_light")
                    .put("pedestrian_confidence")
                    .put("vehicle_light")
                    .put("vehicle_confidence")
                    .put("hazards")
                    .put("path_clear")
                    .put("note")
            )
    }

    // ---------------------------------------------------------
    //  Answer
    // ---------------------------------------------------------
    private fun parse(raw: String): Scene? {
        return try {
            val root = JSONObject(raw)
            val candidate = root.optJSONArray("candidates")?.optJSONObject(0) ?: return null
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return null

            var json = ""
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text", "") ?: ""
                if (t.isNotBlank()) json = t
            }
            if (json.isBlank()) return null

            // Models sometimes wrap JSON in ```json fences. Strip them.
            var clean = json.trim()
            if (clean.startsWith("```")) {
                clean = clean.substringAfter('\n', clean)
                clean = clean.substringBeforeLast("```").trim()
            }

            val obj = JSONObject(clean)
            val hazards = ArrayList<Hazard>()
            val array = obj.optJSONArray("hazards")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val h = array.optJSONObject(i) ?: continue
                    hazards.add(
                        Hazard(
                            kind = h.optString("kind", "other").lowercase().trim(),
                            direction = h.optString("direction", "center").lowercase().trim(),
                            distance = h.optString("distance", "far").lowercase().trim(),
                            confidence = h.optDouble("confidence", 0.0).toFloat(),
                            distanceM = if (h.has("distance_m")) {
                                h.optDouble("distance_m", 0.0).toFloat().takeIf { it > 0f }
                            } else {
                                null
                            },
                            box = h.optJSONArray("box")?.let { array2 ->
                                if (array2.length() == 4) {
                                    (0 until 4).map { k -> array2.optDouble(k, 0.0).toFloat() }
                                } else {
                                    null
                                }
                            }
                        )
                    )
                }
            }

            var pedestrian = obj.optString("pedestrian_light", "none").lowercase().trim()
            if (pedestrian !in setOf("walk", "dont_walk", "flashing", "none")) {
                pedestrian = "none"
            }
            var vehicle = obj.optString("vehicle_light", "none").lowercase().trim()
            if (vehicle !in setOf("red", "yellow", "green", "none")) {
                vehicle = "none"
            }

            Scene(
                pedestrianLight = pedestrian,
                pedestrianConfidence = obj.optDouble("pedestrian_confidence", 0.0)
                    .toFloat().coerceIn(0f, 1f),
                vehicleLight = vehicle,
                vehicleConfidence = obj.optDouble("vehicle_confidence", 0.0)
                    .toFloat().coerceIn(0f, 1f),
                hazards = hazards,
                pathClear = obj.optBoolean("path_clear", true),
                note = obj.optString("note", "")
            )
        } catch (e: Exception) {
            lastError = "bad answer"
            Log.w(TAG, "Could not read the answer", e)
            null
        }
    }

    companion object {
        private const val TAG = "SafeStepCloud"

        /** Google keeps this name pointing at the current fast model. */
        const val DEFAULT_MODEL = "gemini-flash-latest"

        /**
         * Tried in order when a name is not served any more. Google retires
         * model names, and a retired name answers 404 even for a good key,
         * which used to look exactly like "the free key is not working".
         */
        private val MODEL_FALLBACKS = listOf(
            "gemini-flash-latest",
            "gemini-2.5-flash",
            "gemini-flash-lite-latest"
        )

        /**
         * The key exactly as Google wants it, from whatever was pasted: a bare
         * key, a line from a file (GEMINI_API_KEY=…), a whole URL, a quoted
         * copy, or a key wrapped across two lines.
         */
        fun cleanKey(raw: String): String {
            var s = raw.trim()
            if (s.contains("key=")) s = s.substringAfter("key=")
            else if (s.contains('=')) s = s.substringAfterLast('=')
            s = s.substringBefore('&').substringBefore('?').trim()
            s = s.trim('"', '\'', '<', '>', '`').trim()
            return s.filterNot { it.isWhitespace() }
        }

        private val PROMPT = """
            You are the eyes of a blind person walking. The phone is worn in a
            CHEST POCKET and looks forward, slightly downward, along the
            pavement and the road ahead. Answer with JSON only.

            ===== TRAFFIC LIGHTS: TWO DIFFERENT SIGNALS =====
            There are two kinds of signal and they are NOT the same thing. Read
            them separately and never swap them.

            1) PEDESTRIAN signal (the one for this person, who is on foot).
               It is a small signal head on the far side of the crossing,
               usually lower down, showing a FIGURE OF A PERSON, or a hand.
               pedestrian_light = "walk"      only for a clearly GREEN WALKING
                                              PERSON figure, or a green walking
                                              man on the crossing button box.
               pedestrian_light = "dont_walk" for a RED STANDING PERSON figure,
                                              a red hand, or a red standing man.
               pedestrian_light = "flashing"  for a FLASHING red hand, a
                                              flashing red man, or a countdown
                                              that is about to end.
               pedestrian_light = "none"      if no pedestrian signal is visible.
               GOLDEN RULE: if you cannot actually see a walking person figure,
               the answer is "none". A green lamp that faces cars is never
               "walk".

            2) VEHICLE signal (the big round three-lamp light that faces cars).
               vehicle_light = "red", "yellow" or "green" for that car signal,
               or "none" if no car signal is visible.
               A green car light means CARS ARE MOVING. It is dangerous for a
               pedestrian, so never let it influence "walk".

            ped_confidence and vehicle_confidence: how sure you are, 0 to 1.
            (The JSON fields are pedestrian_confidence and vehicle_confidence.)
            Calibrate honestly:
              0.90-1.00 only when the lamp is large, sharp, facing you and the
                        colour is unmistakable in this picture.
              0.75-0.89 when you can clearly see the signal but it is small,
                        far, or partly blocked.
              0.45-0.74 when you are reading shape, position or traffic
                        behaviour rather than the lamp itself.
              below 0.45 when you are guessing. Never give 0.9 to a guess.

            ===== HAZARDS =====
            Report only things this person could hit, trip on or fall into, in
            the walking path or immediately beside it. Skip the sky, distant
            scenery, shadows, road markings, and things safely off to the side.

            kind is one of: pothole, wall, obstacle, vehicle, animal, person,
            stairs, other.
            direction is left, center or right.
            distance is near, medium or far.
            distance_m is your best estimate of the metres from the camera.
            confidence is 0 to 1, calibrated as above.
            box is [ymin, xmin, ymax, xmax] on a 0 to 1000 scale (0 = top/left
            edge, 1000 = bottom/right edge). Give a box for EVERY hazard: the
            box is how the warning is placed. A hazard without a box is much
            less useful.

            A PLAIN WALL IS THE MOST IMPORTANT THING HERE. A blind person walks
            into a blank wall far more often than into anything else. A
            featureless, even surface that fills the middle of the picture, with
            no floor visible under it, is a WALL or a closed door right in front
            of them: report kind "wall", direction "center", distance "near",
            distance_m between 0.4 and 0.8, and a box around it. Do NOT answer
            "no hazard" just because the surface is plain. Likewise a hedge, a
            fence, a shop shutter, a parked car, a pillar, a kerb, a step and a
            pothole are hazards.

            path_clear: true only if the ground directly ahead is free of
            hazards for at least two steps.

            note: at most eight words describing the scene.
        """.trimIndent()
    }
}
