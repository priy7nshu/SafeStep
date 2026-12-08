package com.safestep.app

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads a sentence in the wearer's own words and turns it into one of
 * SafeStep's own actions.
 *
 * The built-in phrases stay first: they work with no internet, no key and no
 * delay. This is the fallback for the sentence that the phrase list did not
 * expect — "take me to the chemist near the bus stop", "switch the light on",
 * "how much charge is left". The model is never allowed to invent an action:
 * only the names in [KNOWN] are accepted, and the app still performs the
 * action itself, so the AI can mishear the words but can never do something
 * the app could not already do.
 *
 * Off by default, and switched off entirely by its own toggle.
 */
object GeminiBrain {

    private const val TAG = "SafeStepGeminiAction"

    /** Every action the model may choose from. */
    val KNOWN = setOf(
        "where_am_i",
        "describe_ahead",
        "where_should_i_go",
        "start_walking",
        "stop_walking",
        "open_map",
        "camera_on",
        "camera_off",
        "torch_on",
        "torch_off",
        "safe_step_on",
        "safe_step_off",
        "cancel_destination",
        "save_destination",
        "ai_on",
        "ai_off",
        "app_off",
        "open_settings",
        "battery",
        "help",
        "connect_glasses",
        "silence",
        "wake",
        "navigate"
    )

    /**
     * One sentence in, one action out.
     *
     * The network call runs on its own thread; the answer is delivered on the
     * main thread. An empty action means the model did not understand, and
     * the caller says so in the app's own words.
     */
    fun command(
        text: String,
        key: String,
        model: String,
        onAction: (action: String, place: String) -> Unit
    ) {
        val chosen = model.trim().ifBlank { CloudEye.DEFAULT_MODEL }
        Thread {
            val answer = runCatching { ask(text, CloudEye.cleanKey(key), chosen) }.getOrNull()
            val action = answer?.first?.takeIf { it in KNOWN } ?: ""
            onAction(action, answer?.second ?: "")
        }.start()
    }

    private fun ask(text: String, key: String, model: String): Pair<String, String>? {
        if (key.isBlank()) return null
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            )
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 9000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            conn.outputStream.use { it.write(body(text).toByteArray(Charsets.UTF_8)) }

            if (conn.responseCode != 200) {
                Log.w(TAG, "HTTP ${conn.responseCode}")
                return null
            }
            val raw = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            parse(raw)
        } catch (e: Exception) {
            Log.w(TAG, "The command could not be read", e)
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun body(text: String): String {
        val ask = PROMPT + "\n\nThe person said: \"" + text.replace("\"", " ") + "\""
        return JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", ask))
                    )
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0)
                    .put("responseMimeType", "application/json")
                    .put("responseSchema", schema())
            )
            .toString()
    }

    private fun schema(): JSONObject = JSONObject()
        .put("type", "OBJECT")
        .put(
            "properties",
            JSONObject()
                .put("action", JSONObject().put("type", "STRING"))
                .put("place", JSONObject().put("type", "STRING"))
        )
        .put("required", JSONArray().put("action"))

    private fun parse(raw: String): Pair<String, String>? {
        val root = JSONObject(raw)
        val candidate = root.optJSONArray("candidates")?.optJSONObject(0) ?: return null
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return null

        var json = ""
        for (i in 0 until parts.length()) {
            val t = parts.optJSONObject(i)?.optString("text", "") ?: ""
            if (t.isNotBlank()) json = t
        }
        if (json.isBlank()) return null

        var clean = json.trim()
        if (clean.startsWith("```")) {
            clean = clean.substringAfter('\n', clean)
            clean = clean.substringBeforeLast("```").trim()
        }
        val obj = JSONObject(clean)
        val action = obj.optString("action", "")
            .lowercase()
            .trim()
            .replace('-', '_')
            .replace(' ', '_')
        val place = obj.optString("place", "").trim()
        return if (action.isBlank()) null else action to place
    }

    private val PROMPT = """
        You are the command reader of SafeStep, a walking assistant for a blind
        person in India. Turn one sentence into exactly ONE action from this
        list, and answer in JSON only:

        where_am_i        where the person is now
        describe_ahead    what the camera sees in front of them
        where_should_i_go where their saved destination is
        start_walking     begin walking the current route
        stop_walking      stop the route
        open_map          show the map
        camera_on         start the camera
        camera_off        stop the camera
        torch_on          flashlight on
        torch_off         flashlight off
        safe_step_on      turn the whole SafeStep system on
        safe_step_off     turn the whole SafeStep system off
                cancel_destination     stop the walk and forget the chosen place
        save_destination      save the current destination in memory
        ai_on             turn the AI assistant on
        ai_off            turn the AI assistant off
        app_off           turn the whole app off; it will ask twice first
        open_settings     show the settings page
        battery           phone battery level
        help              list the commands
        connect_glasses   connect the glasses
        silence           stop listening to the room
        wake              start listening again
        navigate          go to a place; put the place in "place" exactly as
                          the person said it, in their own script
        unknown           nothing on the list fits

        Rules:
        - One action only. If the sentence asks for several things, choose the
          first one that matters for walking.
        - For navigate, "place" is the raw place name, not a full sentence.
        - Never invent a place or an action outside the list.
        - If the sentence is ordinary conversation, answer "unknown".
    """.trimIndent()
}
