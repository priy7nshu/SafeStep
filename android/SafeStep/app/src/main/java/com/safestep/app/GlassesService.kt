package com.safestep.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.sqrt

/**
 * The one place that owns the glasses.
 *
 * It runs as a foreground service, so it keeps working with the screen off,
 * in a pocket, or while another app is open — like a smartwatch companion.
 * It also watches the phone battery, the Bluetooth link, and the shake
 * gesture, and it drives FootPilot.
 */
class GlassesService : Service(), SafeStepBle.Listener {

    companion object {
        private const val TAG = "SafeStepService"

        /** The service was started from the app itself: it may use the mic. */
        const val EXTRA_MIC = "safestep_with_mic"
        private const val CHANNEL_ID = "safestep_status"
        private const val NOTIF_ID = 42

        /** Pattern codes that only the newer glasses firmware understands. */
        private val NEW_PATTERNS = setOf("V", "W", "S", "H", "O", "P", "A", "C", "Q")

        @Volatile
        private var inst: GlassesService? = null

        /** True while the phone is in a call: nothing is said over it. */
        @Volatile
        var phoneInCall = false

        fun get(): GlassesService? = inst

        // ---- four shakes ----
        /** Over this much gravity, a shake has started (about two and a half g). */
        private const val SHAKE_ON = 2.45f

        /**
         * Back under this, and the shake is over. The gap between the two
         * lines is what lets four separate shakes be counted, instead of one
         * flick of the wrist counting as four.
         */
        private const val SHAKE_OFF = 1.30f

        /** Two rises closer together than this are the same shake. */
        private const val SHAKE_GAP_MS = 180L

        /** All four shakes have to happen inside this much time. */
        private const val SHAKE_WINDOW_MS = 5000L

        /** How many shakes open the app. */
        private const val SHAKES_NEEDED = 4

        /**
         * Android 14 only lets a location foreground service run when the app
         * already holds the location and Bluetooth permissions, so the service
         * is started only after the user has allowed them.
         */
        fun canRun(context: Context): Boolean {
            val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (!fine) return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED &&
                    context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        /**
         * [withMic] is true only when the app itself is in front. Android 14
         * refuses a microphone foreground service started from the
         * background (after a restart, for example), so the type is claimed
         * only from the screen that is allowed to ask for it.
         */
        fun start(context: Context, withMic: Boolean = false) {
            if (!canRun(context)) {
                Log.i(TAG, "Service not started yet: permissions are missing")
                return
            }
            val intent = Intent(context, GlassesService::class.java)
            if (withMic) intent.putExtra(EXTRA_MIC, true)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not start the SafeStep service", e)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    /** The last thing the ears said they were doing; the screen shows it. */
    @Volatile
    var lastEarsState = "Voice is off"

    /** Set by the screen while it is visible; cleared when it goes away. */
    var earsStateListener: ((String) -> Unit)? = null

    private var earsInstance: VoiceCommands? = null

    /**
     * The ears: one microphone for the whole app.
     *
     * They belong to this always-on service, not to the screen, so "where am
     * I", "what is in front of me" and "safe step on" keep working with the
     * app in the background or the phone locked — which is how a walking
     * assistant is actually carried. A foreground service of the microphone
     * type is what Android requires for listening with the display off.
     */
    val ears: VoiceCommands
        get() = earsInstance ?: VoiceCommands(
            context = this,
            onPhrase = { phrase -> VoiceBridge.say(this, phrase) },
            onState = { state ->
                lastEarsState = state
                main.post { earsStateListener?.invoke(state) }
            }
        ).also { earsInstance = it }

    private lateinit var prefs: Prefs
    private lateinit var voice: Voice
    private lateinit var ble: SafeStepBle
    private lateinit var footPilot: FootPilot

    /** The compass, awake only while a walk is running. */
    private var navCompass: Compass? = null

    /** The screen attaches to these to show status. */
    var statusListener: ((String) -> Unit)? = null
    var connectedListener: ((Boolean) -> Unit)? = null
    var routeListener: ((String) -> Unit)? = null

    /** The map centres on the user when "Where am I?" finds them. */
    var mapPointListener: ((Double, Double, String) -> Unit)? = null

    /**
     * Told when the app starts and stops talking, so the microphone on the
     * screen can rest while the app speaks.
     */
    var speakingListener: ((Boolean) -> Unit)? = null

    /**
     * Sound is only allowed after the user has connected the glasses once.
     * Downloading and opening the app must stay completely silent.
     */
    @Volatile
    private var sessionActive = false

    private var wantConnection = false
    private var currentStatus = "Glasses not connected"
    private var lastBatteryWarn = 100
    private var reconnectRunning = false

    private var sensorManager: SensorManager? = null
    private var shakeAccel: Sensor? = null
    private var shakeHits = 0
    private var firstShakeAt = 0L
    private var lastShakeAt = 0L
    private var shaking = false
    private var lastBatteryPercent = -1

    // ---------------------------------------------------------
    //  Lifecycle
    // ---------------------------------------------------------
    override fun onCreate() {
        super.onCreate()
        inst = this

        prefs = Prefs(this)
        // The language chosen on this phone, before the first sentence.
        I18n.load(prefs)
        voice = Voice(this)
        voice.enabled = prefs.getBool(Prefs.VOICE_MASTER, true)
        voice.onSpeakingChanged = { speaking ->
            main.post {
                // The ears close while the app talks, wherever the screen is.
                // The service owns them now, so a screen-only pause would let
                // the app hear and answer its own words in a pocket.
                val ears = earsInstance
                if (speaking) ears?.pause() else ears?.resume()
                speakingListener?.invoke(speaking)
            }
        }

        ble = SafeStepBle(applicationContext)
        ble.listener = this

        footPilot = FootPilot(this, prefs, navCallback)
        footPilot.loadSavedDestination()

        createChannel()
        goForeground()

        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        startShakeWatch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(EXTRA_MIC, false) == true) {
            // Asked for by the app while it was in front: the microphone type
            // may be claimed now, which is what lets listening survive a
            // locked screen.
            goForeground(claimMic = true)
            // Start the ears now, so they are running even if the screen is off.
            // The screen's onResume() also starts them, but this covers the case
            // where the service starts before the screen gets to onResume().
            ears.start()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        inst = null
        earsInstance?.shutdown()
        reconnectRunning = false
        runCatching { unregisterReceiver(batteryReceiver) }
        stopShakeWatch()
        stopNavCompass()
        footPilot.stop()
        ble.shutdown()
        voice.shutdown()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SafeStep status",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "Shows whether the glasses are connected."
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)
    }

    private fun goForeground(claimMic: Boolean = false) {
        val notification = buildNotification(currentStatus)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Only claim the service types we are actually allowed to use.
            var type = 0
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            // Microphone, only when the app itself asked for it: Android 14
            // rejects this type on a service started from the background.
            if (claimMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (type != 0) {
                try {
                    startForeground(NOTIF_ID, notification, type)
                    return
                } catch (e: Exception) {
                    Log.w(TAG, "Typed startForeground failed, falling back", e)
                }
            }
        }

        try {
            startForeground(NOTIF_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
        }
    }

    private fun buildNotification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("SafeStep")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text))
        }
    }

    // ---------------------------------------------------------
    //  Public controls used by the screen
    // ---------------------------------------------------------
    fun isConnected(): Boolean = ble.isReady()

    fun connect() {
        wantConnection = true
        if (!hasBlePermissions()) {
            setStatus("Bluetooth permission is missing. Allow it and tap Connect again.")
            return
        }
        startReconnectLoop()
        ble.startScan()
    }

    fun disconnectGlasses() {
        wantConnection = false
        reconnectRunning = false
        stopNavCompass()
        footPilot.stop()
        sessionActive = false
        ble.disconnect()
        setStatus("Glasses disconnected")
    }

    /** Every spoken word, including warnings, can be turned off at once. */
    private fun voiceAllowed(): Boolean =
        !prefs.getBool(Prefs.SLEEPING, false) &&
            prefs.getBool(Prefs.VOICE_MASTER, true) &&
            !prefs.getBool(Prefs.VOICE_ALL_OFF, false) &&
            !phoneInCall

    fun speak(text: String) {
        if (!voiceAllowed()) return
        if (!sessionActive || !ble.isReady()) return
        voice.say(text, false)
    }

    /**
     * For something the wearer asked for on purpose (Where am I, a test buzz).
     * It answers even before the glasses are connected, because the person
     * tapped the button and is waiting for an answer.
     */
    fun speakNow(text: String) {
        // A button the wearer pressed always answers, even when the top-right
        // switch has turned the app's own voice off. Only a call stays quiet.
        if (phoneInCall) return
        if (!prefs.getBool(Prefs.VOICE_MASTER, true)) return
        voice.say(text, false)
    }

    fun refreshVoice() {
        voice.enabled = prefs.getBool(Prefs.VOICE_MASTER, true)
    }

    /** The language was changed: speak it from the next sentence on. */
    fun refreshLanguage() {
        voice.reloadLanguage()
    }

    /** Cuts off whatever the app is saying right now. */
    fun stopSpeaking() {
        voice.stop()
    }

    /** The sentences just said, so the ears can ignore the app's own voice. */
    fun lastSpoken(): String = voice.recentText()

    /** True while a sentence is still coming out of the speaker. */
    fun isSpeaking(): Boolean = voice.speaking

    fun savedDestination(): String = footPilot.destinationName()

    fun setDestination(name: String, lat: Double, lng: Double) =
        footPilot.setDestination(name, lat, lng)

    fun searchDestination(text: String, startAfter: Boolean = false) =
        footPilot.searchDestination(text, startAfter)

    fun startNavigation() {
        footPilot.start()
        // The compass tells FootPilot which way the phone is really facing, so
        // the spoken turn matches the pointer turning on the map.
        if (footPilot.isNavigating()) startNavCompass()
    }

    private fun startNavCompass() {
        if (navCompass != null) return
        val c = Compass(this) { degrees -> footPilot.setHeading(degrees) }
        navCompass = c
        c.start()
    }

    private fun stopNavCompass() {
        navCompass?.stop()
        navCompass = null
    }

    /** True once a walk really started (a destination and a GPS fix exist). */
    fun isNavigating(): Boolean = footPilot.isNavigating()

    fun stopNavigation() {
        footPilot.stop()
        stopNavCompass()
    }

    /** The app was turned off: stop the walk and go quiet, but keep the shake
     *  and volume wake paths alive. */
    fun enterSleep() {
        stopNavCompass()
        footPilot.stop()
        voice.stop()
        setStatus("SafeStep is asleep. Shake four times or press both volume keys to wake it.")
    }

    /** Woken by four shakes, the volume pair, or a deliberate app launch. */
    fun wakeFromSleep() {
        setStatus(if (ble.isReady()) "Glasses connected" else "Glasses not connected")
        if (wantConnection && !ble.isReady()) connect()
    }

    /** "Cancel my destination": stop walking and forget the place. */
    fun clearDestination() = footPilot.clearDestination()

    fun whereAmI() = footPilot.whereAmI()

    /** "Where should I go?": the place chosen, and how far it still is. */
    fun whereShouldIGo() = footPilot.whereShouldIGo()

    /** The phone battery, in words, for the voice command "battery". */
    fun batteryText(): String = if (lastBatteryPercent in 1..100) {
        "The phone battery is at $lastBatteryPercent percent."
    } else {
        "I cannot read the phone battery yet."
    }

    /**
     * The whole system on or off, in one step and one sentence. No second
     * question: the wearer asked, so it is done.
     */
    fun setMaster(on: Boolean) {
        prefs.setBool(Prefs.SAFESTEP_ON, on)
        if (on) {
            setStatus("SafeStep is on.")
        } else {
            // Cut the speech first: "off" must be quiet, immediately.
            voice.stop()
            setStatus("SafeStep is off. Nothing will buzz.")
        }
    }

    // ---------------------------------------------------------
    //  Camera safety (used by CameraSafetyService)
    // ---------------------------------------------------------
    fun safetyBuzz(code: String, ttlMs: Int) {
        // Off means off: the master switch silences everything at once.
        if (!prefs.getBool(Prefs.SAFESTEP_ON, true)) return
        // Quiet while disconnected: nothing buzzes or vibrates until the
        // glasses are actually connected.
        if (!ble.isReady()) return
        if (!prefs.getBool(Prefs.VIB_SAFETY, true)) return
        if (!prefs.getBool(Prefs.VIB_MASTER, true)) return
        // Old glasses firmware only knows the single danger pattern. Sending
        // it a code it does not know would be silence, so fall back to that
        // one pattern instead of buzzing nothing.
        val safeCode = when {
            ble.hasPatternSet() -> code
            // Old glasses have no soft first stage: staying quiet is better
            // than sounding a full danger at two metres.
            code == "C" -> return
            // Old glasses know the old uncertain pattern, so use it for the
            // "I am not sure" state rather than nothing.
            code == "Q" -> "U"
            code in NEW_PATTERNS -> "D"
            else -> code
        }
        ble.send(safeCode, ttlMs)
    }

    fun safetySay(text: String, urgent: Boolean) {
        if (!voiceAllowed()) return
        if (!prefs.getBool(Prefs.SAFESTEP_ON, true)) return
        if (!sessionActive || !ble.isReady()) return
        if (!prefs.getBool(Prefs.VOICE_SAFETY, true)) return
        voice.say(text, urgent)
    }

    fun safetyStatus(text: String) = setStatus(text)

    /** Test button: buzz one pattern on the glasses. */
    fun testPattern(code: String, ttlMs: Int) {
        if (!ble.isReady()) {
            if (voiceAllowed()) voice.say("Glasses are not connected.")
            return
        }
        ble.send(code, ttlMs)
    }

    // ---------------------------------------------------------
    //  Voice / nav callbacks
    // ---------------------------------------------------------
    private val navCallback = object : FootPilot.Callback {

        override fun navBuzz(code: String, ttlMs: Int) {
            if (prefs.getBool(Prefs.VIB_NAV, true) && prefs.getBool(Prefs.VIB_MASTER, true)) {
                ble.send(code, ttlMs)
            }
        }

        /**
         * A turn instruction is the thing that keeps the wearer walking the
         * right way, so it is always spoken: it does not wait for the glasses
         * to be connected, and no switch can silence it by accident. Only the
         * master voice switch, the sighted-companion mode and a phone call
         * still stop it, like every other spoken word.
         */
        override fun navSay(text: String) {
            if (!voiceAllowed()) return
            voice.say(text, false)
        }

        override fun navSayNow(text: String) {
            // A deliberate question (Where am I, Where should I go) answers
            // even while every automatic comment is silenced.
            if (phoneInCall) return
            if (!prefs.getBool(Prefs.VOICE_MASTER, true)) return
            voice.say(text, false)
        }

        override fun navPoint(lat: Double, lng: Double, name: String) {
            main.post { mapPointListener?.invoke(lat, lng, name) }
        }

        override fun navStatus(text: String) {
            setStatus(text)
        }

        override fun navRoute(geoJson: String) {
            main.post { routeListener?.invoke(geoJson) }
        }

        override fun navClear() {
            main.post { routeListener?.invoke("") }
        }

        override fun navFinished() {
            // Arrived: the compass was only needed while the walk was on.
            main.post { stopNavCompass() }
        }
    }

    // ---------------------------------------------------------
    //  BLE callbacks
    // ---------------------------------------------------------
    override fun onStatus(text: String) {
        setStatus(text)
    }

    override fun onGlassesReady() {
        sessionActive = true
        setStatus("Glasses connected. SafeStep is ready.")
        if (voiceAllowed()) voice.say("Glasses connected. SafeStep is ready.")
        main.post { connectedListener?.invoke(true) }
    }

    override fun onGlassesLost(reason: String) {
        setStatus(reason)
        main.post { connectedListener?.invoke(false) }

        if (wantConnection) {
            // Not the user's choice, so say it out loud — but never vibrate:
            // the phone stays calm whenever the glasses are not connected.
            if (sessionActive && voiceAllowed()) {
                voice.say("Glasses disconnected. Stop and reconnect.", true)
            }
            startReconnectLoop()
        } else {
            // The user chose this: stay quiet.
        }
    }

    private fun setStatus(text: String) {
        // While asleep, Bluetooth changes must not replace the one line that
        // tells the wearer how to wake the app.
        val shown = if (prefs.getBool(Prefs.SLEEPING, false)) {
            "SafeStep is asleep. Shake four times or press both volume keys to wake it."
        } else {
            text
        }
        currentStatus = shown
        updateNotification(shown)
        main.post { statusListener?.invoke(shown) }
    }

    // ---------------------------------------------------------
    //  Reconnecting
    // ---------------------------------------------------------
    private fun startReconnectLoop() {
        if (reconnectRunning) return
        reconnectRunning = true
        main.postDelayed(reconnectTask, 12000L)
    }

    private val reconnectTask = object : Runnable {
        override fun run() {
            if (!wantConnection) {
                reconnectRunning = false
                return
            }
            if (!ble.isReady()) {
                setStatus("Reconnecting to the glasses...")
                ble.startScan()
                main.postDelayed(this, 20000L)
            } else {
                reconnectRunning = false
            }
        }
    }

    // ---------------------------------------------------------
    //  Battery
    // ---------------------------------------------------------
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: return
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            onBatteryLevel(level * 100 / scale)
        }
    }

    private fun onBatteryLevel(percent: Int) {
        lastBatteryPercent = percent
        val threshold = when {
            percent <= 5 -> 5
            percent <= 10 -> 10
            percent <= 20 -> 20
            else -> 0
        }
        updateNotification(
            if (percent in 1..100) "$currentStatus — phone battery $percent%"
            else currentStatus
        )
        if (threshold == 0) return
        if (lastBatteryWarn <= threshold) return
        lastBatteryWarn = threshold

        // Buzz on the glasses with the low-battery pattern. Only buzz while
        // the link is up: the phone itself never vibrates.
        if (ble.isReady()) ble.send("K", 3500)
        if (sessionActive && voiceAllowed() && prefs.getBool(Prefs.VOICE_BATTERY, true)) {
            voice.say("Phone battery low, $percent percent. Please charge soon.", true)
        }
    }

    // ---------------------------------------------------------
    //  Four-shake launch (optional slider)
    // ---------------------------------------------------------
    private fun startShakeWatch() {
        // Always on. Waking the app after it sleeps must not depend on a
        // setting that can be switched off.
        shakeHits = 0
        firstShakeAt = 0L
        shaking = false
        val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager = sm
        shakeAccel = accel
        sm.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun stopShakeWatch() {
        sensorManager?.unregisterListener(shakeListener)
        sensorManager = null
        shakeAccel = null
    }

    fun restartShakeWatch() {
        stopShakeWatch()
        startShakeWatch()
    }

    /**
     * Four shakes, counted properly.
     *
     * The old version counted every sensor sample that was over the line. One
     * shake is dozens of such samples, so four shakes were counted in a single
     * flick of the wrist, and a phone in a walking pocket opened the app by
     * itself. A shake is now one trip OVER the line and back UNDER it, with a
     * gap between shakes so the wobble at the end of one does not count as the
     * next.
     */
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
            val now = SystemClock.elapsedRealtime()

            if (!shaking) {
                if (g < SHAKE_ON) return
                shaking = true

                // Still the same shake, rocking back over the line.
                if (now - lastShakeAt < SHAKE_GAP_MS) return
                lastShakeAt = now

                if (firstShakeAt == 0L || now - firstShakeAt > SHAKE_WINDOW_MS) {
                    firstShakeAt = now
                    shakeHits = 0
                }
                shakeHits++

                if (shakeHits >= SHAKES_NEEDED) {
                    shakeHits = 0
                    firstShakeAt = 0L
                    lastShakeAt = now
                    onFourShakes()
                }
                return
            }

            // Back below the line: the shake is finished, and the next rise
            // counts as a new one.
            if (g <= SHAKE_OFF) shaking = false
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun onFourShakes() {
        openApp()
        // If the app is already on screen, this still does something useful:
        // it looks for the glasses.
        if (!ble.isReady()) connect()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_FROM_TRIGGER, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { startActivity(intent) }
    }

    // ---------------------------------------------------------
    //  Helpers
    // ---------------------------------------------------------
    private fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }
}
