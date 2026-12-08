package com.safestep.app

import android.content.Context
import android.content.SharedPreferences

/**
 * All the on/off sliders and the chosen destination, saved on the phone.
 */
class Prefs(context: Context) {

    private val p: SharedPreferences =
        context.applicationContext.getSharedPreferences("safestep", Context.MODE_PRIVATE)

    fun getBool(key: String, def: Boolean): Boolean = p.getBoolean(key, def)

    fun setBool(key: String, value: Boolean) {
        p.edit().putBoolean(key, value).apply()
    }

    fun getString(key: String, def: String): String = p.getString(key, def) ?: def

    fun setString(key: String, value: String) {
        p.edit().putString(key, value).apply()
    }

    fun getFloat(key: String, def: Float): Float = p.getFloat(key, def)

    fun setFloat(key: String, value: Float) {
        p.edit().putFloat(key, value).apply()
    }

    companion object {
        // Voice
        const val VOICE_MASTER = "voice_master"
        const val VOICE_NAV = "voice_nav"
        const val VOICE_DISTANCE = "voice_distance"

        // Say the next turn 40 metres before it, not only when close
        const val NAV_TURN_AHEAD = "nav_turn_ahead"
        const val VOICE_SAFETY = "voice_safety"
        const val VOICE_BATTERY = "voice_battery"

        // One voice switch for each kind of warning
        const val VOICE_VEHICLE = "voice_vehicle"
        const val VOICE_PERSON = "voice_person"
        const val VOICE_ANIMAL = "voice_animal"
        const val VOICE_OBSTACLE = "voice_obstacle"
        const val VOICE_LIGHT = "voice_light"

        // Vibration
        const val VIB_MASTER = "vib_master"
        const val VIB_NAV = "vib_nav"
        const val VIB_SAFETY = "vib_safety"

        // Systems
        const val SAFESTEP_ON = "safestep_on"
        const val FOOTPILOT_ON = "footpilot_on"

        // Learning: SafeStep remembers what it has met before
        const val SMART_LEARN = "smart_learn"
        const val HAZARD_MEMORY = "hazard_memory"

        // Launch triggers
        const val TRIGGER_VOLUME = "trigger_volume"
        const val TRIGGER_SHAKE = "trigger_shake"

        // Speaking commands ("where am I", "start walking")
        const val VOICE_COMMANDS = "voice_commands"

        // The sighted-companion switch: no speech at all, and no listening
        const val VOICE_ALL_OFF = "voice_all_off"

        // English, Hindi or Bangla: the screen, the voice and the ears
        const val LANGUAGE = "language"

        // Said "stop": the app is quiet and ignores the room until "start"
        const val LISTEN_PAUSED = "listen_paused"

        // The wearer opened the microphone at least once. Remembered so the
        // ears are already open on the next launch, with no button to find.
        // Listening still stops with the screen, so a pocket stays unheard.
        const val MIC_OPEN = "mic_open"

        // Camera torch, for a sighted helper and for a dark street
        const val TORCH = "torch"

        // The same light, but switched by the light sensor in a dark place
        const val TORCH_AUTO = "torch_auto"

        // The optional Google key is a helper's job, not the wearer's.
        const val ADVANCED_OPEN = "advanced_open"

        // Destination
        const val DESTINATION = "destination"
        const val DEST_LAT = "dest_lat"
        const val DEST_LNG = "dest_lng"

        // Camera safety
        const val CAMERA_ON = "camera_on"

        // Say what the camera sees out loud, with direction (on by default — read aloud within 2 m)
        const val DICTATE = "dictate_seen"
        const val CLOUD_ON = "cloud_on"
        const val GEMINI_KEY = "gemini_key"
        const val GEMINI_MODEL = "gemini_model"

        // Let Gemini understand commands said in the wearer's own words
        const val GEMINI_CONTROL = "gemini_control"

        // The app was turned off (at midnight or by command) and is waiting
        // for four shakes or the volume pair before it starts again.
        const val SLEEPING = "sleeping"
    }
}
