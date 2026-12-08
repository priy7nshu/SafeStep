package com.safestep.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.PopupMenu
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.camera.view.PreviewView
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * The SafeStep screen.
 *
 * Three soft tabs:
 *   Home      — the big Connect card and the few switches that matter;
 *   SafeStep  — the live camera view, what it sees, and the road settings;
 *   FootPilot — a map you tap to choose where to walk.
 *
 * On the first open the whole screen is blurred and only Connect can be
 * pressed, so nothing else needs to be understood before the glasses work.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs

    private lateinit var appContent: View
    private lateinit var focusOverlay: LinearLayout
    private lateinit var focusStatus: TextView
    private lateinit var focusConnectButton: Button

    private lateinit var statusText: TextView
    private lateinit var homeStatus: TextView
    private lateinit var homeConnectButton: Button
    private lateinit var voiceOffButton: Button

    private lateinit var cameraPreview: PreviewView
    private lateinit var cameraOverlay: DetectionOverlay
    private lateinit var cameraPlaceholder: TextView
    private lateinit var cameraStatus: TextView
    private lateinit var cameraStatusBadge: TextView
    private lateinit var seenChips: TextView

    private lateinit var mapView: WebView
    private lateinit var mapFrame: android.widget.FrameLayout
    private lateinit var mapFullSlot: android.widget.FrameLayout
    private lateinit var mapFullOverlay: View
    private lateinit var langEn: Button
    private lateinit var langHi: Button
    private lateinit var langBn: Button

    /** True while the map is covering the whole screen. */
    private var mapFull = false

    private lateinit var destinationText: TextView
    private lateinit var liveAddressText: TextView
    private lateinit var settingsGeminiKey: EditText
    private lateinit var settingsGeminiStatus: TextView

    /** What Google said about the saved key, and which key it was said about. */
    private var keyVerdict: String = ""
    private var keyVerdictFor: String = ""
    private lateinit var shortcutStatus: TextView
    private lateinit var voiceStatus: TextView
    private lateinit var listenToggleButton: Button

    // The always-there dock, so the six things that matter are one thumb away
    // on every page.
    private lateinit var dockListen: Button
    private lateinit var dockCamera: Button
    private lateinit var dockQuiet: Button
    private lateinit var dockAhead: Button
    private lateinit var dockWhere: Button
    private lateinit var dockGo: Button
    private lateinit var dockMenu: Button

    private lateinit var navHome: View
    private lateinit var navSafe: View
    private lateinit var navFoot: View
    private lateinit var navSettings: View
    private lateinit var pageHome: View
    private lateinit var pageSafe: View
    private lateinit var pageFoot: View
    private lateinit var pageSettings: View

    private val main = Handler(Looper.getMainLooper())
    private var attachTries = 0
    private var cameraTries = 0
    private var loadingSwitches = false
    private var previewAttached = false
    private var previewOwner: CameraSafetyService? = null
    private var previewPolls = 0
    private var previewPolling = false
    private var askedBackgroundLocation = false

    /** True while a connect tap is waiting for Bluetooth to be switched on. */
    private var connectAfterBluetooth = false

    /** True while this screen is really in front of the wearer. */
    private var resumed = false

    /** True while the phone is in a call: no listening, no reading aloud. */
    private var inCall = false

    /** True while SafeStep's own voice is coming out of the speaker. */
    private var appSpeaking = false
    private var callWatcher: CallWatcher? = null
    private var mapLoaded = false
    private var mapAskedForFix = false
    private var mapFixListener: LocationListener? = null

    /** Which page is in front of the wearer. */
    private var pageIndex = 0

    /** The last compass reading, in degrees from north. */
    private var mapHeading = 0f

    /** The compass and the walking fix, awake only while the map is open. */
    private var compass: Compass? = null
    private var mapTrackListener: LocationListener? = null

    private var lastVolUpAt = 0L
    private var lastVolDownAt = 0L

    /**
     * The ears live in the always-on service, so the microphone keeps working
     * with the screen off or the app closed. [earsOffService] is only a
     * stand-in for the first moments after opening, or for a phone where the
     * service cannot run because its permissions were refused.
     */
    private var earsOffService: VoiceCommands? = null

    private val voiceCommands: VoiceCommands?
        get() = GlassesService.get()?.ears ?: earsOffService

    /**
     * True once the wearer has asked for the microphone in this launch — with
     * the dock button, the big mic button, or the shake/volume shortcut.
     *
     * Opening the app never opens the microphone by itself: nothing in the room
     * is heard until it was asked for.
     */
    private var micOpened = false

    /** Clear the sleep flag once, as soon as this launch or wake reaches the screen. */
    private var wokeFromSleep = false

    /** Midnight has spoken its warning; saying cancel or stay keeps the app on. */
    private var midnightPending = false
    private var sleepLocked = false
    private var sleepLockDialog: AlertDialog? = null

    /** Used only when the glasses service (which owns the usual voice) is off. */
    private var fallbackVoice: Voice? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        // English, Hindi or Bangla, before anything speaks or listens.
        I18n.load(prefs)

        // The microphone is always on once the wearer has opened it once.
        // Nothing in the room is heard until the mic has been opened — by the
        // dock button, the shortcut, or tapping the big mic button — but once
        // opened it stays open for the next launch. There is no start/stop to
        // find: the ears come back on their own every time they close.
        micOpened = prefs.getBool(Prefs.MIC_OPEN, false)
        // Four shakes or the volume pair (or a deliberate tap on the icon)
        // open this screen after the app has gone to sleep.
        if (prefs.getBool(Prefs.SLEEPING, false)) {
            if (intent?.getBooleanExtra(EXTRA_FROM_TRIGGER, false) == true) {
                prefs.setBool(Prefs.SLEEPING, false)
                wokeFromSleep = true
            } else if (GlassesService.canRun(this)) {
                // The app is asleep: only four shakes or the volume pair wake it.
                // The icon itself only explains how; it never turns the app on.
                sleepLocked = true
            } else {
                // No wake path is available yet, so do not lock the wearer out.
                prefs.setBool(Prefs.SLEEPING, false)
                wokeFromSleep = true
            }
        }

        appContent = findViewById(R.id.appContent)
        focusOverlay = findViewById(R.id.focusOverlay)
        focusStatus = findViewById(R.id.focusStatus)
        focusConnectButton = findViewById(R.id.focusConnectButton)

        statusText = findViewById(R.id.statusText)
        homeStatus = findViewById(R.id.homeStatus)
        homeConnectButton = findViewById(R.id.homeConnectButton)
        voiceOffButton = findViewById(R.id.voiceOffButton)

        cameraPreview = findViewById(R.id.cameraPreview)
        cameraOverlay = findViewById(R.id.cameraOverlay)
        cameraPlaceholder = findViewById(R.id.cameraPlaceholder)
        cameraStatus = findViewById(R.id.cameraStatus)
        cameraStatusBadge = findViewById(R.id.cameraStatusBadge)
        seenChips = findViewById(R.id.seenChips)

        mapView = findViewById(R.id.mapView)
        mapFrame = findViewById(R.id.mapFrame)
        mapFullSlot = findViewById(R.id.mapFullSlot)
        mapFullOverlay = findViewById(R.id.mapFullOverlay)
        langEn = findViewById(R.id.langEn)
        langHi = findViewById(R.id.langHi)
        langBn = findViewById(R.id.langBn)
        destinationText = findViewById(R.id.destinationText)
        liveAddressText = findViewById(R.id.liveAddressText)
        settingsGeminiKey = findViewById(R.id.settingsGeminiKey)
        settingsGeminiStatus = findViewById(R.id.settingsGeminiStatus)
        shortcutStatus = findViewById(R.id.shortcutStatus)
        voiceStatus = findViewById(R.id.voiceStatus)
        listenToggleButton = findViewById(R.id.listenToggleButton)

        dockListen = findViewById(R.id.dockListen)
        dockCamera = findViewById(R.id.dockCamera)
        dockQuiet = findViewById(R.id.dockQuiet)
        dockAhead = findViewById(R.id.dockAhead)
        dockWhere = findViewById(R.id.dockWhere)
        dockGo = findViewById(R.id.dockGo)
        dockMenu = findViewById(R.id.dockMenu)

        // The plain surface view is what leaves a black rectangle behind a
        // scrolling page on many phones; the texture version always paints.
        cameraPreview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        // FIT_CENTER: the whole picture is shown, corner to corner. The camera
        // used to be cropped sideways to fill the card, so everything at the
        // left and right edge of the path was invisible.
        cameraPreview.scaleType = PreviewView.ScaleType.FIT_CENTER

        // The camera card is upright — taller than it is wide, the way the path
        // ahead really looks. Its height follows the width of the screen.
        val cameraCard = findViewById<View>(R.id.cameraCard)
        cameraCard.post {
            val w = cameraCard.width
            if (w > 0) {
                val params = cameraCard.layoutParams
                params.height = (w * 4 / 3)
                cameraCard.layoutParams = params
            }
        }

        navHome = findViewById(R.id.navHome)
        navSafe = findViewById(R.id.navSafe)
        navFoot = findViewById(R.id.navFoot)
        navSettings = findViewById(R.id.navSettings)
        pageHome = findViewById(R.id.pageHome)
        pageSafe = findViewById(R.id.pageSafe)
        pageFoot = findViewById(R.id.pageFoot)
        pageSettings = findViewById(R.id.pageSettings)

        settingsGeminiKey.setText(prefs.getString(Prefs.GEMINI_KEY, ""))
        updateGeminiStatus()

        // The service is started a few lines below; until it is up, the screen
        // keeps ears of its own so a tap on the microphone is never silent.
        // They are closed again the moment the service's ears are ready.
        if (GlassesService.get() == null) {
            earsOffService = VoiceCommands(
                context = this,
                onPhrase = { phrase -> handleVoicePhrase(phrase) },
                onState = { state ->
                    runOnUiThread {
                        if (::voiceStatus.isInitialized) voiceStatus.text = state
                    }
                }
            )
        }

        loadSwitches()
        wireNavigation()
        wireButtons()
        wireDock()
        updateDock()
        setUpMap()

        showPage(0)
        showFocusOverlay()

        // The master slide is remembered, and it really silences everything.
        // Quiet on start: opening the app must not shout.
        applySafetyState(prefs.getBool(Prefs.SAFESTEP_ON, true), quiet = true)

        // Opened by four shakes or the volume pair: say hello and listen.
        if (intent?.getBooleanExtra(EXTRA_FROM_TRIGGER, false) == true) {
            main.postDelayed({ greetFromShortcut() }, 1200L)
        }

        // Started from the screen, so the service may claim the microphone
        // type: that is what keeps listening alive once the phone is locked.
        GlassesService.start(this, withMic = true)

        val saved = prefs.getString(Prefs.DESTINATION, "")
        if (saved.isNotBlank()) destinationText.text = saved

        applyLanguage()
        updateVoiceOffUi()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // Opened again by the volume shortcut or four shakes.
        if (midnightPending) {
            midnightPending = false
            scheduleMidnightSleep()
        }
        if (sleepLocked) {
            sleepLocked = false
            dismissSleepLock()
            prefs.setBool(Prefs.SLEEPING, false)
            main.removeCallbacks(finishSleep)
            svc()?.wakeFromSleep()
            attachCamera()
            main.postDelayed({ greetFromShortcut() }, 1200L)
            return
        }
        if (prefs.getBool(Prefs.SLEEPING, false)) {
            prefs.setBool(Prefs.SLEEPING, false)
            main.removeCallbacks(finishSleep)
            svc()?.wakeFromSleep()
            wokeFromSleep = false
            attachCamera()
        }
        hideFocusOverlay()
        attachTries = 0
        attachService()
        greetFromShortcut()
    }

    override fun onResume() {
        super.onResume()
        // While asleep, the screen only shows how to wake the app; it does not
        // start the camera, the microphone or the navigation.
        if (sleepLocked) {
            GlassesService.start(this)
            showSleepLock()
            return
        }
        // The screen is on its way out after a shutdown: do not restart the
        // camera or the ears just because a dialog closed.
        if (prefs.getBool(Prefs.SLEEPING, false)) return
        resumed = true
        attachTries = 0
        cameraTries = 0
        attachService()

        // A call pauses the ears and the voice; the road can wait. The
        // watcher below decides from scratch, so a flag left over from a
        // call that has already ended cannot keep the voice switched off.
        inCall = false
        GlassesService.phoneInCall = false
        if (callWatcher == null) {
            callWatcher = CallWatcher(this) { now -> onCallState(now) }
        }
        callWatcher?.start()

        // Back from the Bluetooth window, or from Settings where the radio was
        // switched on by hand: carry on with the connect that was waiting.
        if (connectAfterBluetooth && bluetoothOn()) {
            connectAfterBluetooth = false
            main.postDelayed({ onConnectTapped() }, 400L)
        }

        // While this screen is in front it answers the voice itself; when it
        // goes away the service answers instead.
        VoiceBridge.screen = { phrase -> handleVoicePhrase(phrase) }
        // The app is in front now, so the microphone type may be claimed and
        // listening survives the phone being locked.
        GlassesService.start(this, withMic = true)
        ensurePermissions()
        // Speech can carry on in the service while this screen is away, so
        // take the real state from the speaker instead of a stale flag.
        appSpeaking = svc()?.isSpeaking() == true || fallbackVoice?.speaking == true
        val listening = prefs.getBool(Prefs.VOICE_COMMANDS, true)
        // The microphone is always on once the wearer has opened it once.
        // Nothing in the room is heard until the mic has been opened — by the
        // dock button, the shortcut, or tapping the big mic button — but once
        // opened it stays open for the next launch. There is no start/stop to
        // find: the ears come back on their own every time they close.
        if (listening && micOpened && !voiceAllOff()) voiceCommands?.start()
        else voiceCommands?.stop()
        // A sentence still being spoken keeps the ears shut until it ends.
        if (appSpeaking) voiceCommands?.pause()
        updateListenButton()
        updateDock()
        voiceStatus.text = when {
            voiceAllOff() -> I18n.t("Voice is off.")
            !listening -> "Say-commands are off. Turn them on below."
            prefs.getBool(Prefs.LISTEN_PAUSED, false) ->
                "Paused. Say start to wake me."
            !micOpened -> "Microphone is off. Tap 🎤 Start to talk."
            else -> voiceStatus.text
        }
        updateGeminiStatus()
        if (GlassesService.canRun(this)) GlassesService.start(this)
        if (wokeFromSleep) {
            svc()?.wakeFromSleep()
            wokeFromSleep = false
        }
        scheduleMidnightSleep()
        attachCamera()
        updateShortcutStatus()
        if (mapLoaded) {
            mapView.onResume()
            pushMyLocationToMap()
        }
        if (pageIndex == 2) startMapLive()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        val s = GlassesService.get()
        s?.statusListener = null
        s?.connectedListener = null
        s?.routeListener = null
        s?.mapPointListener = null
        val cam = CameraSafetyService.get()
        cam?.seenListener = null
        cam?.marksListener = null
        cam?.dictateListener = null
        if (::cameraOverlay.isInitialized) cameraOverlay.clear()
        if (previewAttached) {
            cam?.detachPreview()
            previewAttached = false
            previewOwner = null
        }
        // A question left on screen while the app is away is stale, and an
        // old window must never outlive the thing it was asking about.
        waiting = null
        main.removeCallbacks(answerTimeout)
        dismissConfirmDialog()
        stopMapFix()
        stopMapLive()
        callWatcher?.stop()
        if (mapLoaded) mapView.onPause()
        // The ears stay with the service, so spoken commands keep working
        // with the screen off or another app in front. Only sleep, a call,
        // "stop" and voice-off close the microphone.
        VoiceBridge.screen = null
        svc()?.earsStateListener = null
    }

    override fun onDestroy() {
        super.onDestroy()
        dismissConfirmDialog()
        main.removeCallbacksAndMessages(null)
        dismissSleepLock()
        if (prefs.getBool(Prefs.SLEEPING, false)) CameraSafetyService.stop(this)
        runCatching { fallbackVoice?.shutdown() }
    }

    // ---------------------------------------------------------
    //  Tabs
    // ---------------------------------------------------------
    private fun wireNavigation() {
        navHome.setOnClickListener { showPage(0) }
        navSafe.setOnClickListener { showPage(1) }
        navFoot.setOnClickListener { showPage(2) }
        navSettings.setOnClickListener { showPage(3) }
    }

    private fun showPage(index: Int) {
        pageIndex = index
        pageHome.visibility = if (index == 0) View.VISIBLE else View.GONE
        pageSafe.visibility = if (index == 1) View.VISIBLE else View.GONE
        pageFoot.visibility = if (index == 2) View.VISIBLE else View.GONE
        pageSettings.visibility = if (index == 3) View.VISIBLE else View.GONE

        styleTab(navHome, index == 0)
        styleTab(navSafe, index == 1)
        styleTab(navFoot, index == 2)
        styleTab(navSettings, index == 3)

        if (index == 1) {
            // A picture cannot be given to a page that is hidden, so the
            // surface is handed over now that the card is really on screen.
            previewAttached = false
            main.postDelayed({ attachCamera() }, 60L)
        }

        // The map is the only page that needs to know where it is and which
        // way it is facing, so the sensors sleep on the other two.
        if (index == 2) startMapLive() else stopMapLive()

        if (index == 2 && mapLoaded) {
            mapView.onResume()
            // The map was born inside a hidden page, where it measures zero
            // size. Telling it to measure again is what makes the roads show.
            mapView.evaluateJavascript("invalidate()", null)
            main.postDelayed({
                mapView.evaluateJavascript("invalidate()", null)
                pushMyLocationToMap()
            }, 350L)
            pushMyLocationToMap()
            requestMapLocation()
        }
    }

    private fun styleTab(tab: View, active: Boolean) {
        tab.setBackgroundResource(if (active) R.drawable.bg_nav_active else 0)
        val label = (tab as LinearLayout).getChildAt(1) as TextView
        label.setTextColor(Color.parseColor(if (active) "#FF20583A" else "#FF55685B"))
        label.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
    }

    // ---------------------------------------------------------
    //  Language: the screen, the voice and the ears together
    // ---------------------------------------------------------
    /**
     * One tap on English, हिन्दी or বাংলা.
     *
     * The screen is rewritten in place, the voice is asked for that language,
     * the ears start listening for that language's words, and the map names
     * its places in the same words. The app then says which language it is in,
     * so a blind wearer knows the tap worked without looking.
     */
    private fun chooseLanguage(code: String) {
        I18n.choice(prefs, code)
        svc()?.refreshLanguage()
        fallbackVoice?.reloadLanguage()
        applyLanguage()
        if (mapLoaded) {
            mapView.evaluateJavascript("setLang('${I18n.apiCode()}')", null)
        }
        // The ears open again in the new language, if they were open.
        if (isMicOn()) voiceCommands?.listenNow()

        val line = when {
            code == I18n.HI && I18n.speechOk -> "अब हिन्दी। बोलिए, मैं कहाँ हूँ।"
            code == I18n.BN && I18n.speechOk -> "এখন বাংলা। বলুন, আমি কোথায়।"
            code == I18n.HI ->
                "The screen is in Hindi, but this phone has no Hindi voice. " +
                    "I will keep speaking English."
            code == I18n.BN ->
                "The screen is in Bangla, but this phone has no Bangla voice. " +
                    "I will keep speaking English."
            else -> "English."
        }
        speakLoud(line)
    }

    private fun applyLanguage() {
        I18n.applyTo(window.decorView)
        updateLanguageButtons()
        updateCameraStatus(prefs.getBool(Prefs.CAMERA_ON, true))
        updateListenButton()
        updateDock()
        updateVoiceOffUi()
        updateShortcutStatus()
        findViewById<TextView>(R.id.masterStateText).text = I18n.t(
            if (prefs.getBool(Prefs.SAFESTEP_ON, true)) "On — watching and buzzing"
            else "Off — nothing will buzz"
        )
    }

    /** The chosen language is the filled-in button, so it is seen at once. */
    private fun updateLanguageButtons() {
        if (!::langEn.isInitialized) return
        styleLanguage(langEn, I18n.lang == I18n.EN)
        styleLanguage(langHi, I18n.lang == I18n.HI)
        styleLanguage(langBn, I18n.lang == I18n.BN)
        styleLanguage(findViewById(R.id.setLangEn), I18n.lang == I18n.EN)
        styleLanguage(findViewById(R.id.setLangHi), I18n.lang == I18n.HI)
        styleLanguage(findViewById(R.id.setLangBn), I18n.lang == I18n.BN)
    }

    private fun styleLanguage(button: Button, active: Boolean) {
        button.setBackgroundResource(
            if (active) R.drawable.bg_connect else R.drawable.bg_btn_soft
        )
        button.setTextColor(
            if (active) Color.WHITE else Color.parseColor("#FF182A1E")
        )
    }

    /** Scroll the Settings page so a whole group starts at the top. */
    private fun scrollSettingsTo(sectionId: Int) {
        val scroll = pageSettings as? ScrollView ?: return
        val section = findViewById<View>(sectionId)
        scroll.post { scroll.smoothScrollTo(0, section.top) }
    }

    // ---------------------------------------------------------
    //  The blurred first-open screen
    // ---------------------------------------------------------
    private fun showFocusOverlay() {
        focusOverlay.visibility = View.VISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContent.setRenderEffect(
                RenderEffect.createBlurEffect(22f, 22f, Shader.TileMode.CLAMP)
            )
        }
    }

    private fun hideFocusOverlay() {
        focusOverlay.visibility = View.GONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContent.setRenderEffect(null)
        }
    }

    // ---------------------------------------------------------
    //  Service wiring
    // ---------------------------------------------------------
    private fun svc(): GlassesService? = GlassesService.get()

    private fun attachService() {
        val service = svc()
        if (service == null) {
            if (attachTries++ < 25) main.postDelayed({ attachService() }, 200L)
            return
        }

        service.statusListener = { text ->
            runOnUiThread {
                statusText.text = text
                if (text.startsWith("Camera")) {
                    cameraStatus.text = text.removePrefix("Camera: ")
                }
            }
        }
        service.connectedListener = { connected ->
            runOnUiThread { updateConnectState(connected) }
        }
        service.routeListener = { geo ->
            runOnUiThread {
                if (geo.isBlank()) {
                    if (mapLoaded) mapView.evaluateJavascript("clearRoute()", null)
                    updateWalkUi(false)
                } else {
                    if (mapLoaded) {
                        mapView.evaluateJavascript("drawRoute(${JSONObject.quote(geo)})", null)
                    }
                }
            }
        }
        service.mapPointListener = { lat, lng, name ->
            runOnUiThread {
                if (mapLoaded) {
                    mapView.evaluateJavascript(
                        "setStart($lat, $lng, ${JSONObject.quote(name)})", null
                    )
                }
            }
        }

        // The app speaking and the app listening never overlap, or the
        // microphone hears SafeStep's own voice and treats it as a command.
        // The ears close the moment speech starts and reopen after a short
        // tail once the speaker is really quiet.
        service.speakingListener = { speaking ->
            appSpeaking = speaking
            if (speaking) voiceCommands?.pause() else voiceCommands?.resume()
        }

        updateConnectState(service.isConnected())
        updateWalkUi(service.isNavigating())
        val saved = service.savedDestination()
        if (saved.isNotBlank()) destinationText.text = saved
    }

    // ---------------------------------------------------------
    //  The volume shortcut and the four shakes
    // ---------------------------------------------------------
    private fun isAccessibilityOn(): Boolean {
        val enabled = AndroidSettings.Secure.getString(
            contentResolver,
            AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains("$packageName/.KeyTriggerService") ||
            enabled.contains("$packageName/${KeyTriggerService::class.java.name}")
    }

    private fun updateShortcutStatus() {
        if (!::shortcutStatus.isInitialized) return
        shortcutStatus.text = I18n.t(
            if (isAccessibilityOn()) {
                "Ready: press Volume Up and Volume Down together."
            } else {
                "Not active yet. Tap the button below, then turn SafeStep on in the list."
            }
        )
    }

    /** Volume Up + Volume Down, while this screen is open. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val now = SystemClock.elapsedRealtime()
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) lastVolUpAt = now
            else lastVolDownAt = now
            if (now - lastVolUpAt < 700L && now - lastVolDownAt < 700L) {
                lastVolUpAt = 0L
                lastVolDownAt = 0L
                onShortcutPressed()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun onShortcutPressed() {
        hideFocusOverlay()
        val service = svc()
        if (service != null) {
            // The wearer asked for something with the buttons: answer, even
            // before the glasses are connected.
            showPage(2)
            service.whereAmI()
            if (!service.isConnected()) service.connect()
            // Both volume keys mean "talk to me": the microphone opens now
            // and stays open for the next launch.
            setMicOpened(true)
            prefs.setBool(Prefs.LISTEN_PAUSED, false)
            updateDock()
            updateListenButton()
            voiceCommands?.listenNow()
            return
        }
        homeStatus.text = "Looking for the glasses…"
        focusStatus.text = "Looking for the glasses…"
        ensurePermissions()
        GlassesService.start(this)
        main.postDelayed({
            attachService()
            svc()?.connect()
            greetFromShortcut()
        }, 700L)
    }

    // ---------------------------------------------------------
    //  Traffic lights: what the free key is, in plain words
    // ---------------------------------------------------------
    private fun saveKey(raw: String) {
        // The key is cleaned first: a copy taken from a web page or a text file
        // often brings quotes, the GEMINI_API_KEY= label, a whole URL or a
        // newline with it, and Google refuses that even though the key itself
        // is fine.
        val key = CloudEye.cleanKey(raw)
        prefs.setString(Prefs.GEMINI_KEY, key)
        val hasKey = key.isNotBlank()
        // A saved key with the brain switched off would do nothing. Saving a
        // key turns AI control on; removing it turns the brain off so the app
        // does not wait for an answer it can never get.
        prefs.setBool(Prefs.GEMINI_CONTROL, hasKey)
        loadingSwitches = true
        setSwitch(R.id.swGeminiControl, hasKey)
        loadingSwitches = false

        keyVerdict = ""
        keyVerdictFor = ""
        if (::settingsGeminiKey.isInitialized) settingsGeminiKey.setText(key)
        updateGeminiStatus()
        updateDock()

        if (!hasKey) {
            cameraStatus.text = "Key removed. Vehicles and obstacles still work."
            Toast.makeText(this, "Key removed", Toast.LENGTH_SHORT).show()
            return
        }

        // "Saved" on its own told nobody whether the key works: a wrong, spent
        // or blocked key stayed a mystery until the camera went quiet. So the
        // key is tried once, now, and Google's own answer is shown.
        val checking = "Key saved. Asking Google whether it works…"
        settingsGeminiStatus.text = checking
        cameraStatus.text = checking
        Toast.makeText(this, "Key saved. Checking it…", Toast.LENGTH_SHORT).show()
        Thread {
            val verdict = CloudEye(prefs).checkKey(key)
            runOnUiThread {
                keyVerdict = verdict
                keyVerdictFor = key
                updateGeminiStatus()
                cameraStatus.text = verdict
                Toast.makeText(this, verdict, Toast.LENGTH_LONG).show()
                updateDock()
            }
        }.start()
    }

    /**
     * The one line under the key box on the Settings page, so the state is
     * never a guess: no key, key saved with AI on, or key saved but AI off.
     */
    private fun updateGeminiStatus() {
        if (!::settingsGeminiStatus.isInitialized) return
        val key = geminiKey()
        val hasKey = key.isNotBlank()
        val on = prefs.getBool(Prefs.GEMINI_CONTROL, false)
        settingsGeminiStatus.text = when {
            !hasKey ->
                "No brain key yet. The fixed commands still work without one."
            keyVerdictFor == key && keyVerdict.isNotBlank() -> keyVerdict
            on ->
                "Brain key saved. AI is on and understands commands in your own words."
            else ->
                "Brain key saved, but AI control is off. Turn it on under Commands & AI."
        }
    }

    private fun updateConnectState(connected: Boolean) {
        val text = I18n.t(if (connected) "DISCONNECT GLASSES" else "CONNECT GLASSES")
        homeConnectButton.text = text
        focusConnectButton.text = text
        homeConnectButton.setBackgroundResource(
            if (connected) R.drawable.bg_connect_on else R.drawable.bg_connect
        )
        focusConnectButton.setBackgroundResource(
            if (connected) R.drawable.bg_connect_on else R.drawable.bg_connect
        )
        homeConnectButton.setTextColor(
            if (connected) Color.parseColor("#FF182A1E") else Color.WHITE
        )
        focusConnectButton.setTextColor(
            if (connected) Color.parseColor("#FF182A1E") else Color.WHITE
        )

        homeStatus.text = I18n.t(if (connected) "Connected — you are protected" else "Not connected yet")
        focusStatus.text = I18n.t(if (connected) "Glasses connected." else "Glasses are off right now")

        if (connected) hideFocusOverlay()
    }

    // ---------------------------------------------------------
    //  Switches
    // ---------------------------------------------------------
    private fun loadSwitches() {
        loadingSwitches = true
        setSwitch(R.id.swVoiceMaster, prefs.getBool(Prefs.VOICE_MASTER, true))
        setSwitch(R.id.swSafetyVoice, prefs.getBool(Prefs.VOICE_SAFETY, true))
        setSwitch(R.id.swVoiceVehicle, prefs.getBool(Prefs.VOICE_VEHICLE, true))
        setSwitch(R.id.swVoicePerson, prefs.getBool(Prefs.VOICE_PERSON, true))
        setSwitch(R.id.swVoiceAnimal, prefs.getBool(Prefs.VOICE_ANIMAL, true))
        setSwitch(R.id.swVoiceObstacle, prefs.getBool(Prefs.VOICE_OBSTACLE, true))
        setSwitch(R.id.swVoiceLight, prefs.getBool(Prefs.VOICE_LIGHT, true))
        setSwitch(R.id.swSafetyVib, prefs.getBool(Prefs.VIB_SAFETY, true))
        setSwitch(R.id.swVoiceBattery, prefs.getBool(Prefs.VOICE_BATTERY, true))
        setSwitch(R.id.swCameraOn, prefs.getBool(Prefs.CAMERA_ON, true))
        setSwitch(R.id.swDictate, prefs.getBool(Prefs.DICTATE, false))
        setSwitch(R.id.swCloudEye, prefs.getBool(Prefs.CLOUD_ON, true))
        setSwitch(R.id.swSafeStepOn, prefs.getBool(Prefs.SAFESTEP_ON, true))
        setSwitch(R.id.swSmartLearn, prefs.getBool(Prefs.SMART_LEARN, true))
        setSwitch(R.id.swNavVoice, prefs.getBool(Prefs.VOICE_NAV, true))
        setSwitch(R.id.swNavVib, prefs.getBool(Prefs.VIB_NAV, true))
        setSwitch(R.id.swNavDistance, prefs.getBool(Prefs.VOICE_DISTANCE, false))
        setSwitch(R.id.swNavTurnAhead, prefs.getBool(Prefs.NAV_TURN_AHEAD, true))
        setSwitch(R.id.swVoiceCommands, prefs.getBool(Prefs.VOICE_COMMANDS, true))
        // The key is what switches AI on, and a fresh install has no key yet.
        setSwitch(R.id.swGeminiControl, prefs.getBool(Prefs.GEMINI_CONTROL, false))
        loadingSwitches = false
        updateCameraStatus(prefs.getBool(Prefs.CAMERA_ON, true))
    }

    private fun setSwitch(id: Int, checked: Boolean) {
        findViewById<Switch>(id).isChecked = checked
    }

    /** Put a switch back where it was, without saving anything. */
    private fun turnSwitchBack(id: Int, checked: Boolean) {
        loadingSwitches = true
        setSwitch(id, checked)
        loadingSwitches = false
    }

    private fun wireButtons() {
        homeConnectButton.setOnClickListener { onConnectTapped() }
        focusConnectButton.setOnClickListener { onConnectTapped() }
        voiceOffButton.setOnClickListener { askVoiceOff() }
        findViewById<View>(R.id.notNow).setOnClickListener { hideFocusOverlay() }

        findViewById<View>(R.id.homeOpenCamera).setOnClickListener { showPage(1) }
        findViewById<View>(R.id.homeOpenMap).setOnClickListener { showPage(2) }

        langEn.setOnClickListener { chooseLanguage(I18n.EN) }
        langHi.setOnClickListener { chooseLanguage(I18n.HI) }
        langBn.setOnClickListener { chooseLanguage(I18n.BN) }

        // The same language choice is repeated inside Settings, where a
        // person looking for a setting expects to find it.
        findViewById<Button>(R.id.setLangEn).setOnClickListener { chooseLanguage(I18n.EN) }
        findViewById<Button>(R.id.setLangHi).setOnClickListener { chooseLanguage(I18n.HI) }
        findViewById<Button>(R.id.setLangBn).setOnClickListener { chooseLanguage(I18n.BN) }

        // The Gemini brain key lives at the top of Settings. A blind user can
        // paste it with one button instead of typing a long string.
        findViewById<Button>(R.id.settingsSaveGemini).setOnClickListener {
            saveKey(settingsGeminiKey.text.toString())
        }
        findViewById<Button>(R.id.settingsPasteGemini).setOnClickListener {
            val clip = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val text = clip?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(
                    this,
                    "Nothing to paste. Copy the Gemini key first.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                settingsGeminiKey.setText(text)
                saveKey(text)
            }
        }
        findViewById<Button>(R.id.settingsClearGemini).setOnClickListener { saveKey("") }
        // The free key is only free if a person can actually find the page it
        // comes from. One tap opens it; the key is pasted back on this screen.
        findViewById<Button>(R.id.settingsGetKey).setOnClickListener {
            val opened = runCatching {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://aistudio.google.com/apikey")
                    )
                )
            }.isSuccess
            if (opened) {
                voiceStatus.text = "Opening Google. Sign in, create a key, copy it, come back."
            } else {
                speakLoud(
                    "No browser on this phone. On a computer, open a i studio dot google " +
                        "dot com slash a p i key, make a key, and paste it here."
                )
            }
        }

        // Two questions, spoken or tapped, before the whole app goes off.
        findViewById<Button>(R.id.btnShutdownApp).setOnClickListener { askShutdown() }

        // Big jump buttons: one tap takes the page to that group of settings.
        findViewById<Button>(R.id.settingsJumpManual).setOnClickListener {
            scrollSettingsTo(R.id.secManual)
        }
        findViewById<Button>(R.id.settingsJumpSafe).setOnClickListener {
            scrollSettingsTo(R.id.secSafe)
        }
        findViewById<Button>(R.id.settingsJumpFoot).setOnClickListener {
            scrollSettingsTo(R.id.secFoot)
        }
        findViewById<Button>(R.id.settingsJumpCommands).setOnClickListener {
            scrollSettingsTo(R.id.secCommands)
        }
        findViewById<Button>(R.id.settingsJumpLanguage).setOnClickListener {
            scrollSettingsTo(R.id.secLanguage)
        }

        // The map, as big as the phone will make it, and one way back.
        findViewById<Button>(R.id.mapFullButton).setOnClickListener { enterMapFullScreen() }
        findViewById<Button>(R.id.mapFullExit).setOnClickListener { exitMapFullScreen() }

        findViewById<Button>(R.id.whereAmIButton).setOnClickListener { svc()?.whereAmI() }
        findViewById<Button>(R.id.destButton).setOnClickListener { askDestination() }
        findViewById<Button>(R.id.startNavButton).setOnClickListener { startWalking() }
        findViewById<Button>(R.id.stopNavButton).setOnClickListener {
            svc()?.stopNavigation()
            updateWalkUi(false)
        }

        findViewById<Button>(R.id.accessibilityButton).setOnClickListener {
            startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        // Tapping the empty camera card asks for the camera again.
        cameraPlaceholder.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else {
                prefs.setBool(Prefs.CAMERA_ON, true)
                setSwitch(R.id.swCameraOn, true)
                attachCamera()
            }
        }

        bindSwitch(R.id.swVoiceMaster, Prefs.VOICE_MASTER)
        bindSwitch(R.id.swSafetyVoice, Prefs.VOICE_SAFETY)
        bindSwitch(R.id.swVoiceVehicle, Prefs.VOICE_VEHICLE)
        bindSwitch(R.id.swVoicePerson, Prefs.VOICE_PERSON)
        bindSwitch(R.id.swVoiceAnimal, Prefs.VOICE_ANIMAL)
        bindSwitch(R.id.swVoiceObstacle, Prefs.VOICE_OBSTACLE)
        bindSwitch(R.id.swVoiceLight, Prefs.VOICE_LIGHT)
        bindSwitch(R.id.swNavVoice, Prefs.VOICE_NAV)
        bindSwitch(R.id.swNavVib, Prefs.VIB_NAV)
        bindSwitch(R.id.swNavDistance, Prefs.VOICE_DISTANCE)
        bindSwitch(R.id.swNavTurnAhead, Prefs.NAV_TURN_AHEAD)
        bindSwitch(R.id.swVoiceBattery, Prefs.VOICE_BATTERY)
        bindSwitch(R.id.swDictate, Prefs.DICTATE)
        bindSwitch(R.id.swCloudEye, Prefs.CLOUD_ON)
        bindSwitch(R.id.swSmartLearn, Prefs.SMART_LEARN)

        // The whole system, in one slide, in one tap — but a tap, not a
        // promise: an accidental slide asks first and changes nothing until
        // the wearer answers.
        findViewById<Switch>(R.id.swSafeStepOn).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            val now = prefs.getBool(Prefs.SAFESTEP_ON, true)
            if (checked == now) return@setOnCheckedChangeListener
            loadingSwitches = true
            findViewById<Switch>(R.id.swSafeStepOn).isChecked = now
            loadingSwitches = false
            // Turning it on takes two answers; turning it off takes one. The
            // road-watch is what makes the glasses speak and buzz, so a stray
            // thumb or a misheard sentence must never start it.
            if (checked) {
                askSafeStepOn()
            } else {
                confirmThen(
                    "Should I turn SafeStep off? Nothing will buzz.",
                    onYes = { applySafetyState(false) },
                    onNo = {
                        applySafetyState(now, quiet = true)
                        speakLoud("SafeStep stays on.")
                    }
                )
            }
        }

        // Vibration master reaches both safety and navigation.
        findViewById<Switch>(R.id.swSafetyVib).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            prefs.setBool(Prefs.VIB_SAFETY, checked)
            prefs.setBool(Prefs.VIB_MASTER, checked)
        }

        // The camera is a separate service; turning it off really stops it.
        // The switch asks out loud first, so a slip of a finger is not a
        // camera that has quietly gone dark.
        findViewById<Switch>(R.id.swCameraOn).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            val now = prefs.getBool(Prefs.CAMERA_ON, true)
            if (checked == now) return@setOnCheckedChangeListener
            askCamera(checked)
        }

        findViewById<Switch>(R.id.swVoiceMaster).setOnCheckedChangeListener { _, checked ->
            prefs.setBool(Prefs.VOICE_MASTER, checked)
            svc()?.refreshVoice()
        }

        findViewById<Switch>(R.id.swNavDistance).setOnCheckedChangeListener { _, checked ->
            prefs.setBool(Prefs.VOICE_DISTANCE, checked)
        }

        // ---- the ears ----
        findViewById<Button>(R.id.micButton).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            } else if (voiceCommands?.isAvailable() != true) {
                // A tap that does nothing is the worst answer for a blind
                // wearer. Say why the ears cannot open, in words.
                voiceStatus.text = "This phone has no speech recogniser."
                speakLoud(
                    "This phone cannot hear words. Turn on the Google app or set a " +
                        "speech service in Settings, then tap the microphone again."
                )
            } else {
                // Tapping the microphone is also the way out of "stop".
                setMicOpened(true)
                prefs.setBool(Prefs.LISTEN_PAUSED, false)
                updateListenButton()
                updateDock()
                voiceCommands?.listenNow()
                speak("Listening. Say, where am I.")
            }
        }
        listenToggleButton.setOnClickListener {
            if (prefs.getBool(Prefs.LISTEN_PAUSED, false)) {
                resumeListening()
            } else {
                pauseListening()
            }
        }
        findViewById<Button>(R.id.describeButton).setOnClickListener {
            speakLoud(describeAhead())
        }
        findViewById<Switch>(R.id.swVoiceCommands).setOnCheckedChangeListener { _, checked ->
            // While every spoken word is off, this switch cannot quietly open
            // the microphone again: it asks the same yes/no question instead.
            if (voiceAllOff()) {
                if (checked && !loadingSwitches) {
                    loadingSwitches = true
                    setSwitch(R.id.swVoiceCommands, false)
                    loadingSwitches = false
                    askVoiceOff()
                }
                return@setOnCheckedChangeListener
            }
            prefs.setBool(Prefs.VOICE_COMMANDS, checked)
            if (checked) voiceCommands?.start() else voiceCommands?.stop()
        }
        // Gemini is a helper for the sentences the built-in list does not
        // know. It is off unless somebody turns it on, and when it is off no
        // request ever leaves the phone.
        findViewById<Switch>(R.id.swGeminiControl).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            if (checked == prefs.getBool(Prefs.GEMINI_CONTROL, false)) {
                return@setOnCheckedChangeListener
            }
            // The switch is only a question until both answers are yes.
            turnSwitchBack(R.id.swGeminiControl, !checked)
            if (checked) askAiOn() else askAiOff()
        }
    }

    private fun bindSwitch(id: Int, key: String) {
        val sw = findViewById<Switch>(id)
        sw.setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            prefs.setBool(key, checked)
        }
    }

    // ---------------------------------------------------------
    //  Connect / disconnect
    // ---------------------------------------------------------
    private fun onConnectTapped() {
        // The glasses speak Bluetooth, so the radio has to be on first. It is
        // not switched on behind the wearer's back: Android's own allow-window
        // is shown, and the moment it is allowed the search starts by itself.
        if (!bluetoothReady()) return

        val service = svc()
        if (service == null) {
            ensurePermissions()
            GlassesService.start(this)
            main.postDelayed({ attachService(); onConnectTapped() }, 500L)
            return
        }
        if (service.isConnected()) disconnectNow() else {
            ensurePermissions()
            service.connect()
            homeStatus.text = "Looking for the glasses…"
            focusStatus.text = "Looking for the glasses…"
        }
    }

    /**
     * Is the radio on — and if not, may it be switched on?
     *
     * Returns true only when Bluetooth is already running. Otherwise it asks
     * for the nearby-devices permission if that is missing, then opens the
     * system window that turns Bluetooth on, which is the only way an app is
     * allowed to do it on modern Android. A connect tap is remembered, so
     * allowing the window carries straight on into the search.
     */
    private fun bluetoothReady(): Boolean {
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) {
            speakLoud("This phone does not have Bluetooth.")
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) !=
                PackageManager.PERMISSION_GRANTED)
        ) {
            connectAfterBluetooth = true
            requestPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                ),
                REQ_BT_PERMISSION
            )
            speakLoud("Allow nearby devices so I can turn Bluetooth on.")
            return false
        }

        if (adapter.isEnabled) return true

        connectAfterBluetooth = true
        homeStatus.text = I18n.t("Bluetooth is off. Turn it on to connect.")
        focusStatus.text = I18n.t("Bluetooth is off. Turn it on to connect.")
        speakLoud("Bluetooth is off. Turn it on to connect your glasses.")
        try {
            startActivityForResult(
                Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                REQ_BLUETOOTH
            )
            // A few phones answer this request without ever showing the
            // window. If this screen is still in front a moment later, nothing
            // opened: show our own window instead of leaving the tap silent.
            main.postDelayed({
                if (connectAfterBluetooth && resumed && hasWindowFocus() && !bluetoothOn()) {
                    showBluetoothOffDialog()
                }
            }, 1200L)
        } catch (e: Exception) {
            connectAfterBluetooth = false
            speakLoud("Bluetooth could not be turned on. Turn it on in Settings.")
            showBluetoothOffDialog()
        }
        return false
    }

    /** Is the radio on right now? Safe even when the permission is missing. */
    private fun bluetoothOn(): Boolean = runCatching {
        (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true
    }.getOrDefault(false)

    /**
     * The last way in when the system window would not open: a plain, large
     * dialog that takes the wearer straight to the Bluetooth switch.
     */
    private fun showBluetoothOffDialog() {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(I18n.t("Bluetooth is off"))
            .setMessage(I18n.t("Turn Bluetooth on so SafeStep can look for your glasses."))
            .setPositiveButton(I18n.t("OPEN BLUETOOTH SETTINGS")) { _, _ ->
                connectAfterBluetooth = true
                runCatching {
                    startActivity(Intent(AndroidSettings.ACTION_BLUETOOTH_SETTINGS))
                }
            }
            .setNegativeButton(I18n.t("NOT NOW")) { _, _ ->
                connectAfterBluetooth = false
            }
            .show()
    }

    /**
     * Android stops showing the nearby-devices question once it has been
     * refused twice. The only way on is the app's Settings page, so say that on
     * screen instead of leaving a button that does nothing.
     */
    private fun showBluetoothPermissionDialog() {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(I18n.t("Nearby devices is off"))
            .setMessage(
                I18n.t("SafeStep needs Nearby devices to find your glasses. Open Settings and allow it.")
            )
            .setPositiveButton(I18n.t("OPEN SETTINGS")) { _, _ ->
                runCatching {
                    startActivity(
                        Intent(
                            AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
            .setNegativeButton(I18n.t("NOT NOW"), null)
            .show()
    }

    /**
     * One tap disconnects. There is no second question: the person who
     * pressed the button already told the app what they wanted.
     */
    private fun disconnectNow() {
        svc()?.disconnectGlasses()
        updateConnectState(false)
        speak("Glasses disconnected.")
    }

    // ---------------------------------------------------------
    //  Camera view
    // ---------------------------------------------------------
    /**
     * The whole system on or off — one switch, one tap, no second question.
     * It also says what it did, so the wearer knows without looking.
     */
    private fun applySafetyState(on: Boolean, quiet: Boolean = false) {
        prefs.setBool(Prefs.SAFESTEP_ON, on)
        loadingSwitches = true
        findViewById<Switch>(R.id.swSafeStepOn).isChecked = on
        loadingSwitches = false
        findViewById<TextView>(R.id.masterStateText).text = I18n.t(
            if (on) "On — watching and buzzing" else "Off — nothing will buzz"
        )
        updateDock()

        if (on) {
            statusText.text = "SafeStep is on."
            cameraTries = 0
            // Android only lets a camera service start from a screen the
            // wearer can actually see, so the camera is opened on resume.
            if (resumed) attachCamera()
        } else {
            CameraSafetyService.stop(this)
            previewAttached = false
            previewOwner = null
            cameraPreview.visibility = View.GONE
            cameraPlaceholder.visibility = View.VISIBLE
            cameraPlaceholder.text = "⏸\n\nSafeStep is off.\nSlide it back on to watch the road."
            cameraOverlay.clear()
            seenChips.visibility = View.GONE
            cameraStatus.text = "SafeStep is off."
            statusText.text = "SafeStep is off. Nothing will buzz."
        }

        // The glasses service keeps the same switch, so the voice command and
        // the slide never disagree.
        svc()?.setMaster(on)
        if (!quiet) speak(if (on) "SafeStep is on." else "SafeStep is off. Nothing will buzz.")
    }

    // ---------------------------------------------------------
    //  Spoken commands
    // ---------------------------------------------------------

    /** True when the companion switch has turned every spoken word off. */
    private fun voiceAllOff(): Boolean = prefs.getBool(Prefs.VOICE_ALL_OFF, false)

    /**
     * A call started or ended.
     *
     * Listening and speaking stop at once, so neither the wearer's call nor
     * the person on the other end is disturbed. Afterwards the ears come back
     * only if they were open before.
     */
    private fun onCallState(nowInCall: Boolean) {
        if (inCall == nowInCall) return
        inCall = nowInCall
        GlassesService.phoneInCall = nowInCall
        if (nowInCall) {
            voiceCommands?.stop()
            svc()?.stopSpeaking()
            fallbackVoice?.stop()
            voiceStatus.text = "In a call. Voice paused."
            return
        }
        updateListenButton()
        updateDock()
        if (isMicOn()) voiceCommands?.start()
        voiceStatus.text = if (isMicOn()) "Listening" else "Microphone is off."
    }

    /** The top-right button always says what it will do. */
    private fun updateVoiceOffUi() {
        if (!::voiceOffButton.isInitialized) return
        val off = voiceAllOff()
        voiceOffButton.tag = if (off) "VOICE ON" else "VOICE OFF"
        voiceOffButton.text = I18n.t(if (off) "VOICE ON" else "VOICE OFF")
        voiceOffButton.contentDescription = I18n.t(
            if (off) "Turn voice and reading aloud back on"
            else "Turn off all voice and reading aloud"
        )
    }

    /**
     * The sighted-companion switch.
     *
     * A tap only asks: a big yes/no window appears and the same question is
     * said out loud, so it can be answered by tapping or by saying yes or no.
     * Nothing is silenced until one of those answers comes.
     */
    private fun askVoiceOff() {
        if (inCall) return
        if (voiceAllOff()) {
            confirmThen(
                "Turn voice and reading aloud back on?",
                onYes = { setVoiceAllOff(false) },
                onNo = { },
                forceSpeech = true
            )
        } else {
            confirmThen(
                "Turn off all voice and reading aloud? SafeStep will stay silent " +
                    "until you turn it back on.",
                onYes = { setVoiceAllOff(true) },
                onNo = { },
                forceSpeech = true
            )
        }
    }

    private fun setVoiceAllOff(off: Boolean) {
        prefs.setBool(Prefs.VOICE_ALL_OFF, off)
        prefs.setBool(Prefs.VOICE_COMMANDS, !off)
        if (off) {
            svc()?.stopSpeaking()
            fallbackVoice?.stop()
            voiceCommands?.stop()
            prefs.setBool(Prefs.LISTEN_PAUSED, true)
            setMicOpened(false)
            voiceStatus.text = I18n.t("Voice is off.")
        } else {
            prefs.setBool(Prefs.LISTEN_PAUSED, false)
            setMicOpened(true)
            voiceCommands?.listenNow()
            voiceStatus.text = I18n.t("Listening")
        }
        loadingSwitches = true
        setSwitch(R.id.swVoiceCommands, !off)
        loadingSwitches = false
        updateVoiceOffUi()
        updateListenButton()
        updateDock()
        if (!off) speak("Voice and reading aloud are back on.")
    }

    /** Says one sentence, through the glasses service if it is up. */
    private fun speak(text: String) {
        if (text.isBlank()) return
        if (voiceAllOff() || inCall) return
        // Quiet means quiet: after "stop" the answers stay unsaid. Safety
        // warnings come from the camera service and still speak.
        if (prefs.getBool(Prefs.LISTEN_PAUSED, false)) return
        val service = svc()
        if (service != null) {
            service.speakNow(text)
            return
        }
        localVoice().say(text)
    }

    /** A voice of our own, for the start-up moments before the service is up. */
    private fun localVoice(): Voice {
        val existing = fallbackVoice
        if (existing != null) return existing
        val engine = Voice(this)
        engine.enabled = prefs.getBool(Prefs.VOICE_MASTER, true)
        engine.onSpeakingChanged = { speaking ->
            appSpeaking = speaking
            if (speaking) voiceCommands?.pause() else voiceCommands?.resume()
        }
        fallbackVoice = engine
        return engine
    }

    /** Opened by four shakes or the volume pair: greet and start listening. */
    private fun greetFromShortcut() {
        hideFocusOverlay()
        if (voiceAllOff()) return
        if (!prefs.getBool(Prefs.VOICE_COMMANDS, true)) return
        // The wearer shook the phone or pressed both volume keys: that is an
        // explicit "talk to me", so the ears open now and stay open.
        setMicOpened(true)
        prefs.setBool(Prefs.LISTEN_PAUSED, false)
        updateDock()
        updateListenButton()
        voiceCommands?.listenNow()
        speak(
            "SafeStep is open. Say, where am I. Or say, what is in front of me. " +
                "Or say, where should I go."
        )
    }

    /** What the camera can see, in words, from the same numbers the boxes use. */
    private fun describeAhead(): String {
        val cam = CameraSafetyService.get()
        if (cam == null || !cam.isReady()) {
            return "The camera is not watching. Open the camera, then ask again."
        }
        return cam.describeAhead()
    }

    /** The place name out of "take me to the market". */
    private fun placeFrom(said: String): String = I18n.placeFrom(said)

    /**
     * "Stop": silence at once, and no more acting on what is said in the room.
     *
     * The ears stay open for "start" and for the safety phrases, so the wearer
     * can wake it again without looking; everything else is somebody else's
     * conversation.
     */
    private fun pauseListening() {
        prefs.setBool(Prefs.LISTEN_PAUSED, true)
        svc()?.stopSpeaking()
        fallbackVoice?.stop()
        voiceStatus.text = "Paused. Tap 🎤 Start to wake me."
        updateListenButton()
        updateDock()
    }

    private fun resumeListening(announce: Boolean = true) {
        if (voiceAllOff()) {
            askVoiceOff()
            return
        }
        setMicOpened(true)
        prefs.setBool(Prefs.LISTEN_PAUSED, false)
        if (prefs.getBool(Prefs.VOICE_COMMANDS, true)) voiceCommands?.listenNow()
        voiceStatus.text = "Listening"
        updateListenButton()
        updateDock()
        if (announce) speak("Listening.")
    }

    /**
     * The wearer's choice about the ears, remembered on the phone.
     *
     * An opened microphone stays opened for the next launch; a "stop" or the
     * VOICE OFF switch closes it for good until it is asked for again.
     */
    private fun setMicOpened(open: Boolean) {
        micOpened = open
        prefs.setBool(Prefs.MIC_OPEN, open)
    }

    private fun isMicOn(): Boolean = micOpened &&
        !prefs.getBool(Prefs.LISTEN_PAUSED, false) &&
        !voiceAllOff() &&
        prefs.getBool(Prefs.VOICE_COMMANDS, true)

    /** The button always says what the ears are doing right now. */
    private fun updateListenButton() {
        if (!::listenToggleButton.isInitialized) return
        listenToggleButton.text = I18n.t(
            when {
                voiceAllOff() -> "🔇  VOICE IS OFF"
                prefs.getBool(Prefs.LISTEN_PAUSED, false) -> "▶  START LISTENING"
                !micOpened -> "🎤  START LISTENING"
                else -> "🎤  LISTENING"
            }
        )
    }

    // ---------------------------------------------------------
    //  The quick dock: one thumb, every page
    // ---------------------------------------------------------
    /**
     * Six buttons that never move and never need scrolling: the microphone,
     * the camera, silence, what is ahead, where I am, and where to go.
     * Each one does its thing in a single tap and says so out loud.
     */
    private fun wireDock() {
        // The assistant: one tap turns the AI's understanding of full
        // sentences on or off. The microphone itself is the big button on
        // Home, so these two never get confused.
        dockListen.setOnClickListener { toggleAi() }

        // The whole system, in one tap, exactly like the switch in Settings.
        dockCamera.setOnClickListener { toggleSafeStep() }

        // Silence, at once: the sentence stops and the room stops being heard.
        dockQuiet.setOnClickListener {
            pauseListening()
            Toast.makeText(this, "Quiet", Toast.LENGTH_SHORT).show()
        }

        // A tap is the wearer asking, so it answers even when it is quiet.
        dockAhead.setOnClickListener { speakLoud(describeAhead()) }

        dockWhere.setOnClickListener {
            showPage(2)
            val service = svc()
            if (service != null) {
                service.whereAmI()
            } else {
                ensurePermissions()
                speakLoud("SafeStep is still starting. Tap again in a moment.")
            }
        }

        // Where to? The map first, and the ears listening for the place name.
        dockGo.setOnClickListener {
            showPage(2)
            if (!isMicOn() && prefs.getBool(Prefs.VOICE_COMMANDS, true)) {
                resumeListening(announce = false)
            }
            speakLoud("Map open. Say, navigate to, and the place. Or tap the map.")
        }

        // Quick menu: turn any feature on or off with a tap. Both voice and
        // the sighted companion can use it.
        dockMenu.setOnClickListener { view ->
            PopupMenu(this, view).apply {
                menuInflater.inflate(R.menu.menu_quick, menu)
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        R.id.menu_safe_step -> {
                            if (prefs.getBool(Prefs.SAFESTEP_ON, true)) {
                                confirmThen(
                                    "Should I turn SafeStep off? Nothing will buzz.",
                                    onYes = { applySafetyState(false) },
                                    onNo = { speakLoud("SafeStep stays on.") }
                                )
                            } else {
                                askSafeStepOn()
                            }
                            true
                        }
                        R.id.menu_camera -> {
                            val now = prefs.getBool(Prefs.CAMERA_ON, true)
                            askCamera(!now)
                            true
                        }
                        R.id.menu_voice -> {
                            val now = prefs.getBool(Prefs.VOICE_SAFETY, true)
                            prefs.setBool(Prefs.VOICE_SAFETY, !now)
                            setSwitch(R.id.swSafetyVoice, !now)
                            speakLoud(
                                if (!now) "Voice warnings off. The glasses still buzz."
                                else "Voice warnings on."
                            )
                            true
                        }
                        R.id.menu_dictate -> {
                            val now = prefs.getBool(Prefs.DICTATE, true)
                            prefs.setBool(Prefs.DICTATE, !now)
                            setSwitch(R.id.swDictate, !now)
                            speakLoud(
                                if (!now) "Read aloud off."
                                else "Read aloud on. Everything within two metres is named."
                            )
                            true
                        }
                        R.id.menu_nav_voice -> {
                            val now = prefs.getBool(Prefs.VOICE_NAV, true)
                            prefs.setBool(Prefs.VOICE_NAV, !now)
                            setSwitch(R.id.swNavVoice, !now)
                            speakLoud(
                                if (!now) "Navigation voice off."
                                else "Navigation voice on."
                            )
                            true
                        }
                        R.id.menu_nav_vibrate -> {
                            val now = prefs.getBool(Prefs.VIB_NAV, true)
                            prefs.setBool(Prefs.VIB_NAV, !now)
                            setSwitch(R.id.swNavVib, !now)
                            speakLoud(
                                if (!now) "Navigation buzz off."
                                else "Navigation buzz on."
                            )
                            true
                        }
                        R.id.menu_ai -> {
                            if (aiEnabled()) askAiOff() else askAiOn()
                            true
                        }
                        else -> false
                    }
                }
            }.show()
        }
    }



    /**
     * Answers a deliberate tap, even while the app has been told to be quiet.
     *
     * The top-right VOICE OFF switch silences the app's own comments and
     * warnings, but a button the wearer actually pressed must always answer:
     * otherwise "Where am I" would do nothing at all. Only a phone call still
     * keeps it quiet.
     */
    private fun speakLoud(text: String) {
        if (text.isBlank() || inCall) return
        val service = svc()
        if (service != null) service.speakNow(text) else localVoice().say(text)
    }

    // ---------------------------------------------------------
    //  One question before a big change
    // ---------------------------------------------------------
    /**
     * A tap on something big is only a question until the wearer says yes.
     *
     * An accidental tap on the camera, the master switch or the flashlight
     * is much easier to make than to notice, so the app asks out loud and on
     * the screen at the same time, then waits. "Yes" does it, "no" leaves
     * everything exactly as it was, and silence changes nothing. The ear and
     * the two big buttons are the same answer, whichever comes first.
     */
    private data class Waiting(
        val question: String,
        val onYes: () -> Unit,
        val onNo: () -> Unit
    )

    private var waiting: Waiting? = null
    private var missedAnswers = 0

    /** The window that shows the same yes/no question as big buttons. */
    private var confirmDialog: AlertDialog? = null

    private val answerTimeout = Runnable {
        if (waiting != null) {
            waiting = null
            missedAnswers = 0
            dismissConfirmDialog()
        }
    }

    private fun confirmThen(
        question: String,
        onYes: () -> Unit,
        onNo: () -> Unit,
        forceSpeech: Boolean = false
    ) {
        main.removeCallbacks(answerTimeout)
        waiting = Waiting(question, onYes, onNo)
        missedAnswers = 0

        // The wearer touched the screen, so the ears open for the answer even
        // if the microphone was shut a moment ago.
        setMicOpened(true)
        prefs.setBool(Prefs.LISTEN_PAUSED, false)
        updateListenButton()
        updateDock()
        // Even with every spoken word turned off, this one question is said:
        // it is how the voice is turned back on. The ears listen for the
        // answer too, so a blind wearer can say yes or no.
        if (forceSpeech) localVoice().say(I18n.speak(question)) else speakLoud(question)
        showConfirmDialog(question)
        if (forceSpeech || !voiceAllOff()) voiceCommands?.listenNow()
        main.postDelayed(answerTimeout, 20_000L)
    }

    /**
     * Two questions in a row, spoken and on screen.
     *
     * Used for the changes that are hard to notice afterwards: silencing the
     * assistant, or switching off the eye that watches the road. Nothing
     * happens unless both answers are yes.
     */
    private fun confirmTwice(
        first: String,
        second: String,
        onYes: () -> Unit,
        onNo: () -> Unit
    ) {
        confirmThen(
            question = first,
            onYes = {
                // The second window waits for the first answer to be heard, so
                // the two questions are never read over each other.
                main.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    confirmThen(question = second, onYes = onYes, onNo = onNo)
                }, 700L)
            },
            onNo = onNo
        )
    }

    /**
     * The question on screen as well as in the ear.
     *
     * A sighted helper can tap while a blind wearer says "yes": both answers
     * go to the same waiting question, and whichever comes first closes the
     * window, so nothing can be answered twice or applied twice.
     */
    private fun showConfirmDialog(question: String) {
        dismissConfirmDialog()
        val density = resources.displayMetrics.density
        val pad = (22 * density).toInt()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(R.drawable.bg_card)
        }

        box.addView(TextView(this).apply {
            text = I18n.t(question)
            textSize = 21f
            setTextColor(Color.parseColor("#FF182A1E"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            // TalkBack reads the question as soon as the window opens.
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        })

        box.addView(TextView(this).apply {
            text = I18n.t("Say yes or no, or tap a button.")
            textSize = 14f
            setTextColor(Color.parseColor("#FF55685B"))
            setPadding(0, (10 * density).toInt(), 0, 0)
        })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (18 * density).toInt(), 0, 0)
        }

        // No first: the safe answer is the easy one to reach.
        row.addView(Button(this).apply {
            text = I18n.t("NO")
            isAllCaps = false
            textSize = 17f
            setTextColor(Color.parseColor("#FF182A1E"))
            setBackgroundResource(R.drawable.bg_btn_soft)
            minHeight = (64 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginEnd = (8 * density).toInt() }
            setOnClickListener { resolveAnswer(false) }
        })

        row.addView(Button(this).apply {
            text = I18n.t("YES")
            isAllCaps = false
            textSize = 17f
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_connect)
            minHeight = (64 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setOnClickListener { resolveAnswer(true) }
        })
        box.addView(row)

        val dialog = AlertDialog.Builder(this)
            .setView(box)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        // Back, or a tap outside, is a "no": nothing changes silently.
        dialog.setOnCancelListener { resolveAnswer(false) }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        confirmDialog = dialog
        dialog.show()
    }

    private fun dismissConfirmDialog() {
        val dialog = confirmDialog ?: return
        confirmDialog = null
        runCatching { dialog.dismiss() }
    }

    /** One place where either answer — spoken or tapped — is acted on once. */
    private fun resolveAnswer(yes: Boolean) {
        val question = waiting ?: return
        waiting = null
        missedAnswers = 0
        main.removeCallbacks(answerTimeout)
        dismissConfirmDialog()
        if (yes) question.onYes() else question.onNo()
        // A one-off question must not leave the microphone open when the
        // wearer has turned listening off.
        if (voiceAllOff()) voiceCommands?.stop()
    }

    /**
     * The answer to a waiting question, before any other command is read.
     * Returns null when nothing was asked.
     */
    private fun answerPending(words: Set<String>): Boolean? {
        if (waiting == null) return null

        val yes = words.any { it in YES_WORDS }
        val no = words.any { it in NO_WORDS }

        if (!yes && !no) {
            // Something was heard that is not an answer: a conversation in
            // the street, or the app's own echo. That is not a "no", so the
            // question stays open until its timeout. It used to cancel itself
            // after two stray words, which is exactly when a wearer was
            // answering a question in a noisy place.
            if (missedAnswers == 0) {
                missedAnswers = 1
                speakLoud("Say yes to confirm, or no to cancel.")
            }
            return true
        }

        resolveAnswer(yes)
        return true
    }

    // ---------------------------------------------------------
    //  Power: two questions, then a real sleep
    // ---------------------------------------------------------

    /**
     * Turning the whole app off takes two answers, spoken or tapped. The
     * first asks what will stop; the second makes sure it was not a misheard
     * command. Nothing changes until both are yes.
     */
    private fun showSleepLock() {
        if (sleepLockDialog?.isShowing == true) return
        val dialog = AlertDialog.Builder(this)
            .setTitle(I18n.t("SafeStep is asleep"))
            .setMessage(
                I18n.t(
                    "Shake the phone four times, or press Volume Up and Volume Down together, to wake it."
                )
            )
            .setPositiveButton(I18n.t("CLOSE")) { _, _ -> finish() }
            .setCancelable(false)
            .create()
        sleepLockDialog = dialog
        dialog.show()
    }

    private fun dismissSleepLock() {
        val dialog = sleepLockDialog ?: return
        sleepLockDialog = null
        runCatching { dialog.dismiss() }
    }

    private fun askShutdown() {
        confirmThen(
            question = "Turn off SafeStep? The camera, voice, walking and warnings will stop.",
            onYes = {
                confirmThen(
                    question = "Are you sure? Shake four times or press both volume keys to turn it on again.",
                    onYes = { sleepNow() },
                    onNo = { speakLoud("Cancelled. Nothing changed.") }
                )
            },
            onNo = { speakLoud("Cancelled. Nothing changed.") }
        )
    }

    /**
     * Stop every part of the app, say how to wake it, then close the screen.
     * The glasses service stays alive only to watch for four shakes; the
     * accessibility service keeps the volume pair working.
     */
    private fun sleepNow(announce: Boolean = true) {
        if (isFinishing || prefs.getBool(Prefs.SLEEPING, false)) return
        midnightPending = false
        main.removeCallbacks(midnightCheck)

        if (announce) {
            speakLoud(
                "SafeStep is going to sleep. Shake the phone four times, or press both volume keys, to wake it."
            )
        }
        // Stop the dangerous parts at once, then leave the screen up just long
        // enough for the sentence to finish. SLEEPING also keeps a stray
        // resume from turning the camera back on.
        prefs.setBool(Prefs.SLEEPING, true)
        waiting = null
        dismissConfirmDialog()
        voiceCommands?.stop()
        svc()?.stopNavigation()
        CameraSafetyService.stop(this)

        val wait = if (announce && !voiceAllOff()) 4500L else 0L
        main.removeCallbacks(finishSleep)
        main.postDelayed(finishSleep, wait)
    }

    private val midnightCheck = Runnable { onMidnight() }

    /** The last step of a shutdown; cancelled if four shakes arrive first. */
    private val finishSleep = Runnable {
        svc()?.enterSleep()
        finishAndRemoveTask()
    }

    /** Sleep at the next midnight, even if the screen has been left open. */
    private fun scheduleMidnightSleep() {
        main.removeCallbacks(midnightCheck)
        val now = Calendar.getInstance()
        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
        main.postDelayed(midnightCheck, next.timeInMillis - now.timeInMillis)
    }

    private fun onMidnight() {
        if (isFinishing || prefs.getBool(Prefs.SLEEPING, false)) return

        // Never go dark in the middle of a walk. Try again in ten minutes,
        // when the person may be standing still.
        if (svc()?.isNavigating() == true) {
            speakLoud("It is midnight. SafeStep will stay awake until this walk ends.")
            main.postDelayed(midnightCheck, 10 * 60 * 1000L)
            return
        }

        midnightPending = true
        speakLoud(
            "It is midnight. SafeStep is going to sleep in twelve seconds. Say cancel to stay awake, or shake the phone four times or press both volume keys to wake it later."
        )
        main.postDelayed({
            if (midnightPending) sleepNow(announce = false)
        }, 12_000L)
    }

    /** One tap on the dock's AI button. */
    private fun toggleAi() {
        if (aiEnabled()) {
            askAiOff()
            return
        }
        askAiOn()
    }

    private fun geminiKey(): String =
        CloudEye.cleanKey(prefs.getString(Prefs.GEMINI_KEY, ""))

    /**
     * The assistant is only really on when there is a key to talk to.
     * Without one the old default sent every unknown sentence to a request
     * that could never succeed, and answered with a complaint about the key.
     */
    private fun aiEnabled(): Boolean =
        prefs.getBool(Prefs.GEMINI_CONTROL, false) && geminiKey().isNotBlank()

    /** The one place that saves the AI switch, so every route agrees. */
    private fun setAi(on: Boolean, quiet: Boolean = false) {
        prefs.setBool(Prefs.GEMINI_CONTROL, on)
        turnSwitchBack(R.id.swGeminiControl, on)
        updateDock()
        updateGeminiStatus()
        if (quiet) return
        speakLoud(
            if (on) "AI assistant on. Say a command in your own words."
            else "AI assistant off. Only the fixed commands work."
        )
    }

    /** AI on is a privacy change: what is said may be sent to Google. */
    private fun askAiOn() {
        if (geminiKey().isBlank()) {
            speakLoud(
                "There is no Google key yet. Add it at the top of Settings, " +
                    "then turn the AI assistant on."
            )
            return
        }
        confirmTwice(
            first = "Turn the AI assistant on?",
            second = "Are you sure? Sentences it does not know may be sent to Google.",
            onYes = { setAi(true) },
            onNo = { speakLoud("AI assistant stays off. The fixed commands still work.") }
        )
    }

    private fun askAiOff() {
        confirmTwice(
            first = "Turn the AI assistant off?",
            second = "Are you sure? Only the fixed commands will work.",
            onYes = { setAi(false) },
            onNo = { speakLoud("The AI assistant stays on.") }
        )
    }

    /** One tap on the dock's SafeStep button: the same switch as in Settings. */
    private fun toggleSafeStep() {
        if (prefs.getBool(Prefs.SAFESTEP_ON, true)) {
            confirmThen(
                "Should I turn SafeStep off? Nothing will buzz.",
                onYes = { applySafetyState(false) },
                onNo = { speakLoud("SafeStep stays on.") }
            )
        } else {
            askSafeStepOn()
        }
    }

    /**
     * Two answers before the road-watch starts, whoever asked for it.
     *
     * The switch, the dock button, the voice command and the AI all arrive
     * here, so there is one door and one pair of questions. The first says
     * what will happen; the second exists only to catch a misheard "yes" or
     * a hand that slipped. Nothing starts unless both answers are yes.
     */
    private fun askSafeStepOn() {
        if (prefs.getBool(Prefs.SAFESTEP_ON, true)) {
            speakLoud("SafeStep is already on.")
            return
        }
        confirmTwice(
            first = "Turn SafeStep on? The glasses will watch the road and buzz.",
            second = "Second check. Say yes to start watching the road.",
            onYes = { applySafetyState(true) },
            onNo = { speakLoud("SafeStep stays off.") }
        )
    }

    /** The dock always shows the state it is in, in big words. */
    private fun updateDock() {
        if (!::dockListen.isInitialized) return
        val ai = aiEnabled()
        dockListen.text = I18n.t(if (ai) "🤖\nAI on" else "🤖\nAI off")
        dockListen.setBackgroundResource(
            if (ai) R.drawable.bg_connect else R.drawable.bg_btn_soft
        )
        dockListen.setTextColor(
            Color.parseColor(if (ai) "#FFFFFFFF" else "#FF55685B")
        )
        dockListen.contentDescription =
            if (ai) "The AI assistant is on. Tap to turn it off."
            else "The AI assistant is off. Tap to turn it on."

        val safeOn = prefs.getBool(Prefs.SAFESTEP_ON, true)
        dockCamera.text = I18n.t(if (safeOn) "🛡\nSafeStep on" else "🛡\nSafeStep off")
        dockCamera.setBackgroundResource(
            if (safeOn) R.drawable.bg_connect else R.drawable.bg_btn_soft
        )
        dockCamera.setTextColor(
            Color.parseColor(if (safeOn) "#FFFFFFFF" else "#FF55685B")
        )
        dockCamera.contentDescription =
            if (safeOn) "SafeStep is on. Tap to turn it off."
            else "SafeStep is off. Tap to turn it on."

        // Keep the key status line honest everywhere the AI state can change.
        updateGeminiStatus()

        // The menu button is always on the dock, on every page. Left and
        // right pages are for the app's own settings; this is for the family
        // and the sighted companion at the roadside.
        dockMenu.text = I18n.t("⋮  More")
        dockMenu.visibility = View.VISIBLE
    }

    /**
     * One spoken phrase, turned into exactly one action.
     *
     * Everything a blind person needs while standing on a pavement has a
     * sentence: where am I, what is in front of me, where should I go, start
     * walking, stop, and the whole system off with one word after "safe step".
     */
    private fun handleVoicePhrase(raw: String): Boolean {
        // The words, not the order: "camera off" and "turn off the
        // camera" are the same sentence, and "where i am" and "where am i"
        // are the same question. That is what keeps this list short.
        // Hindi and Bangla words become the English ones the matcher below
        // already knows. A place name, a shop, a street stays exactly as it
        // was said, whichever script it was said in.
        val said = I18n.toEnglish(raw)
            .replace(Regex("[^\\p{L}\\p{M}0-9]+"), " ")
            .trim()
        // A recogniser adds and drops a trailing s all the time, so
        // "safe steps on" and "safe step on" are the same words here.
        val words = buildSet {
            for (word in said.split(" ")) {
                if (word.isEmpty()) continue
                add(word)
                if (word.length > 3 && word.endsWith("s")) add(word.dropLast(1))
            }
        }
        if (words.isEmpty()) return false

        fun has(vararg wanted: String) = wanted.all { it in words }

        val service = svc()
        val asksForQuiet = words.any { it in QUIET_WORDS }
        // Every way a sentence can name the watch. These are let through while
        // the app is talking: "safe step on" changes the app, it is not an
        // answer to it, and waiting for a whole read-aloud sentence to finish
        // was most of why the command seemed not to work.
        val aboutSafe = has("safe", "step") || has("safestep") || has("safety") ||
            has("safe", "mode")
        val letThrough = asksForQuiet || aboutSafe

        // Second lock against the app answering itself: a word caught in the
        // moment the microphone was closing is still the app's own voice.
        // The speaker itself is asked, not a remembered flag: a cached
        // "speaking" left behind by a lost text-to-speech callback used to
        // swallow every command for the rest of the walk. "Stop" is let
        // through even then, because that is the word that ends a sentence.
        val speakingNow = service?.isSpeaking() == true || fallbackVoice?.speaking == true
        if (speakingNow && !letThrough) return false

        // The ears stay open while the app talks, so a phrase that is part of
        // what it just said is ignored — except the quiet words, which must
        // work at any moment.
        val spoken = service?.lastSpoken()?.lowercase(Locale.US)
            ?.replace(Regex("[^\\p{L}\\p{M}0-9]+"), " ")
            ?.trim()
        if (!letThrough && !spoken.isNullOrBlank() && spoken.contains(said)) return false

        // A tap asked a question: yes or no comes before every other command.
        answerPending(words)?.let { return it }

        // The midnight warning is the one automatic shutdown that can still
        // be called off by voice.
        if (midnightPending && words.any { it in setOf("cancel", "stay", "awake", "wait") }) {
            midnightPending = false
            speakLoud("Staying awake.")
            scheduleMidnightSleep()
            return true
        }

        // In a call the phone belongs to the conversation, not the pavement.
        if (inCall) return false

        // Everything spoken is off: a conversation in the room is not a
        // command, and only the question button above can turn it back on.
        if (voiceAllOff()) return false

        // Silence first: the one command that must never wait behind another
        // action, and it is done in one step.
        // The whole app, not just the safety warnings. It asks twice before
        // anything stops, because this is the one command that ends the walk.
        if (has("shut", "down") || has("power", "off") ||
            has("close", "app") || has("exit", "app") || has("quit", "app") ||
            has("turn", "off", "app") || has("close", "safestep")
        ) {
            askShutdown()
            return true
        }

        // Every way a sentence can name the watch, and every way it can ask
        // for it to stop or start, so "turn on safe step", "start safe step",
        // "enable safety" and "SafeStep on" all land on the same switch.
        val wantsSafeOff = (aboutSafe &&
            (has("off") || has("stop") || has("disable") || has("pause") ||
                has("shut") || has("close"))) || has("stop", "everything")
        if (wantsSafeOff) {
            if (prefs.getBool(Prefs.SAFESTEP_ON, true)) applySafetyState(false)
            else speak("SafeStep is already off.")
            return true
        }
        // Said, tapped or guessed by the AI: the watch starts only after the
        // same two answers. "Start safe step" used to fall through to "start
        // listening" and quietly do the wrong thing.
        val wantsSafeOn = aboutSafe &&
            (has("on") || has("start") || has("enable") || has("activate") ||
                has("resume") || has("run") || has("turn", "on"))
        if (wantsSafeOn) {
            if (prefs.getBool(Prefs.SAFESTEP_ON, true)) speakLoud("SafeStep is already on.")
            else askSafeStepOn()
            return true
        }

        val wake = has("start", "listening") || has("wake", "up") ||
            has("resume", "listening") || has("listen", "again") ||
            (has("start") && !has("walking") && !has("navigation") &&
                !has("navigate") && !has("destination") && !has("directions"))

        // Asleep after "stop": only waking it up, or the safety switch above,
        // does anything. A conversation in the room is not a command.
        if (prefs.getBool(Prefs.LISTEN_PAUSED, false)) {
            if (wake) resumeListening()
            return wake
        }
        if (wake) {
            resumeListening()
            return true
        }

        // "Stop" on its own: cut the sentence off and stop listening to the
        // room. "Stop walking" and "stop the camera" are left to their own
        // commands below.
        if (asksForQuiet && !has("walking") && !has("navigation") &&
            !has("camera") && !has("torch") && !has("flashlight")
        ) {
            pauseListening()
            return true
        }

        when {
            // A sentence with "go" is about the place, not about where the
            // wearer is standing.
            (has("where", "am", "i") || has("where", "are", "we") ||
                has("my", "location") || has("current", "location")) && !has("go") -> {
                showPage(2)
                if (service != null) {
                    service.whereAmI()
                } else {
                    ensurePermissions()
                    speak("Opening SafeStep. Allow the permissions, then ask again.")
                }
                return true
            }

            has("where", "go") || has("which", "way") || has("guide", "me") -> {
                showPage(2)
                if (service != null) service.whereShouldIGo()
                else speak("FootPilot is still starting. Ask again in a moment.")
                return true
            }

            has("front") || has("ahead") || has("around", "me") ||
                (has("what") && has("see")) || has("describe") || has("obstacle") -> {
                speak(describeAhead())
                return true
            }

            has("start", "walking") || has("begin", "walking") ||
                has("continue", "walking") || has("resume", "walking") ||
                has("start", "navigation") -> {
                startWalking()
                return true
            }

            has("stop", "walking") || has("stop", "navigation") ||
                has("end", "walking") || has("end", "navigation") ||
                has("pause", "walking") || has("finish", "walking") -> {
                service?.stopNavigation()
                speak("Walking stopped.")
                return true
            }

            has("connect", "glasses") || has("pair", "glasses") ||
                has("find", "glasses") || has("connect", "bluetooth") -> {
                if (svc()?.isConnected() == true) {
                    speak("The glasses are already connected.")
                } else {
                    // Bluetooth off, or permission missing: this asks for it
                    // out loud and on screen, then carries on by itself.
                    onConnectTapped()
                }
                return true
            }

            has("flashlight") || has("torch") || has("lamp") ||
                has("light", "on") || has("light", "off") -> {
                when {
                    has("off") -> setTorch(false)
                    has("on") -> setTorch(true)
                    else -> speak("Say, flashlight on, or, flashlight off.")
                }
                return true
            }

            has("camera") || has("vision") || has("watch", "road") -> {
                when {
                    has("off") -> {
                        applyCameraSwitch(false)
                        speak("The camera is off.")
                    }

                    has("on") -> {
                        applyCameraSwitch(true)
                        speak("The camera is on.")
                    }

                    else -> speak("Say, camera on, or, camera off.")
                }
                return true
            }

            has("cancel", "destination") || has("clear", "destination") ||
                has("cancel", "navigation") || has("stop", "route") -> {
                service?.stopNavigation()
                service?.clearDestination()
                destinationText.text = I18n.t("Nothing chosen yet")
                speakLoud("Destination cancelled.")
                return true
            }

            has("battery") || has("charge") || has("power", "level") -> {
                speakLoud(service?.batteryText() ?: "The phone battery is still being read.")
                return true
            }

            has("settings") -> {
                showPage(3)
                speakLoud("Settings open. Manual, SafeStep, and FootPilot settings are all here.")
                return true
            }

            has("ai", "on") || has("assistant", "on") || has("gemini", "on") ||
                has("understand", "on") || has("ai", "enable") ||
                has("turn", "on", "ai") -> {
                askAiOn()
                return true
            }

            has("ai", "off") || has("assistant", "off") || has("gemini", "off") ||
                has("understand", "off") || has("ai", "disable") ||
                has("turn", "off", "ai") -> {
                askAiOff()
                return true
            }

            has("help") || has("commands") || has("instructions") ||
                (has("what") && has("say")) -> {
                speak(
                    "You can say: where am I. What is in front of me. Where should I go. " +
                        "Navigate to, and a place. Change destination to, and a place. " +
                        "Start walking. Stop walking. Show the map. Camera on. Camera off. " +
                        "Battery. Connect the glasses. Cancel destination. Settings. " +
                        "AI on. AI off. Safe step off. Turn off the app. " +
                        "Say stop to make me quiet, and start to wake me. " +
                        "Say, voice off, to silence every spoken word."
                )
                return true
            }

            has("take", "me", "to") || has("go", "to") || has("navigate") ||
                has("destination") || has("directions") -> {
                val place = placeFrom(said)
                if (place.isBlank()) {
                    speak("Say, navigate to, and then the name of the place.")
                } else {
                    // "Navigate to …" starts the walk by itself, like a map
                    // app. "Set destination" only marks the place.
                    val startNow = has("navigate") || has("directions") || has("start")
                    showPage(2)
                    destinationText.text = "Looking for $place…"
                    speak(
                        if (startNow) "Finding $place. Starting the walk."
                        else "Looking for $place."
                    )
                    if (service != null) {
                        service.searchDestination(place, startNow)
                    } else {
                        speak("FootPilot is still starting. Ask again in a moment.")
                    }
                }
                return true
            }

            has("voice", "off") -> {
                // The spoken way to the same switch, with the same yes/no.
                askVoiceOff()
                return true
            }

            has("map") -> {
                showPage(2)
                speak("Map open. Tap the map, or say, navigate to, and the place.")
                return true
            }
        }

        // Nothing local matched. With Gemini control on, the AI maps the very
        // same sentence onto the very same actions; with it off, an unknown
        // sentence is simply not a command.
        if (aiEnabled()) {
            askGemini(said)
            return true
        }
        return false
    }

    /**
     * Hands one unknown sentence to Gemini and performs only an action the
     * app already has. The AI can mishear, but it can never do anything new.
     */
    private fun askGemini(spoken: String) {
        val key = geminiKey()
        if (key.isBlank()) {
            speak(
                "Gemini control is on, but there is no Google key yet. " +
                    "Add it at the top of Settings."
            )
            return
        }
        speak("One moment.")
        val model = prefs.getString(Prefs.GEMINI_MODEL, "")
        GeminiBrain.command(spoken, key, model) { action, place ->
            runOnUiThread { runAiAction(action, place) }
        }
    }

    /**
     * Important changes are only a question until the wearer says yes.
     *
     * Gemini can mishear a sentence, so anything that stops a warning, stops
     * a walk, cancels a destination or starts one for the wrong place is
     * confirmed out loud and in a dialog before it happens. Read-only
     * questions and reversible UI changes run straight away.
     */
    private fun runAiAction(action: String, place: String) {
        // Powering off always takes the same two questions, whichever way the
        // request arrived: spoken, tapped, or chosen by the AI.
        if (action == "app_off") {
            askShutdown()
            return
        }

        val question = when (action) {
            "safe_step_off" ->
                "Turn SafeStep off? The glasses will stop warning you."
            "camera_off" ->
                "Turn the camera off? The road will not be watched."
            "stop_walking" -> "Stop walking navigation?"
            "cancel_destination" -> "Cancel the destination and stop walking?"
            "save_destination" -> "Save this destination in memory?"
            "ai_off" -> "Turn the AI assistant off? Only the fixed commands will work."
            "start_walking" ->
                prefs.getString(Prefs.DESTINATION, "").takeIf { it.isNotBlank() }
                    ?.let { "Start walking to $it?" }
            "navigate" -> place.takeIf { it.isNotBlank() }
                ?.let { "Start walking to $it?" }
            else -> null
        }

        if (question == null) {
            performAiAction(action, place)
            return
        }
        confirmThen(
            question = question,
            onYes = { performAiAction(action, place) },
            onNo = { speakLoud("Cancelled. Nothing changed.") }
        )
    }

    private fun performAiAction(action: String, place: String) {
        when (action) {
            "where_am_i" -> {
                showPage(2)
                if (svc() != null) svc()?.whereAmI()
                else speak("Opening SafeStep. Allow the permissions, then ask again.")
            }

            "describe_ahead" -> speak(describeAhead())

            "where_should_i_go" -> {
                showPage(2)
                if (svc() != null) svc()?.whereShouldIGo()
                else speak("FootPilot is still starting. Ask again in a moment.")
            }

            "start_walking" -> startWalking()

            "stop_walking" -> {
                svc()?.stopNavigation()
                speak("Walking stopped.")
            }

            "open_map" -> {
                showPage(2)
                speak("Map open.")
            }

            "camera_on" -> {
                applyCameraSwitch(true)
                speak("The camera is on.")
            }

            "camera_off" -> {
                applyCameraSwitch(false)
                speak("The camera is off.")
            }

            "torch_on" -> setTorch(true)
            "torch_off" -> setTorch(false)

            // The AI never turns the watch on by itself: it asks the same
            // two questions a finger does.
            "safe_step_on" -> askSafeStepOn()

            "safe_step_off" -> {
                loadingSwitches = true
                setSwitch(R.id.swSafeStepOn, false)
                loadingSwitches = false
                applySafetyState(false)
                updateDock()
            }

            "cancel_destination" -> {
                svc()?.stopNavigation()
                svc()?.clearDestination()
                destinationText.text = I18n.t("Nothing chosen yet")
                updateWalkUi(false)
                speakLoud("Destination cancelled.")
            }

            "save_destination" -> {
                val name = svc()?.savedDestination()
                if (name.isNullOrBlank()) {
                    speakLoud("No destination is set yet. Say, take me to, and a place.")
                } else {
                    speakLoud("Destination saved: $name.")
                }
            }

            "ai_on" -> {
                if (geminiKey().isBlank()) {
                    speakLoud("There is no Google key yet. Add it at the top of Settings.")
                } else {
                    setAi(true)
                }
            }

            "ai_off" -> setAi(false)

            "open_settings" -> {
                showPage(3)
                speakLoud("Settings open.")
            }

            "battery" -> speak(
                svc()?.batteryText() ?: "The phone battery is still being read."
            )

            "help" -> speak(
                "You can say: where am I. What is in front of me. Where should I go. " +
                    "Navigate to, and a place. Cancel destination. Start walking. " +
                    "Stop walking. Settings. AI on. AI off. Battery. Connect the glasses. " +
                    "Turn off the app."
            )

            "connect_glasses" -> onConnectTapped()
            "silence" -> pauseListening()
            "wake" -> resumeListening()

            "navigate" -> {
                if (place.isBlank()) {
                    speakLoud("Say the name of the place.")
                } else {
                    showPage(2)
                    destinationText.text = "Looking for $place…"
                    speakLoud("Finding $place. Starting the walk.")
                    if (svc() != null) {
                        svc()?.searchDestination(place, true)
                        updateWalkUi(true)
                    } else {
                        speakLoud("FootPilot is still starting. Ask again in a moment.")
                    }
                }
            }

            else -> speak("I did not understand that. Say, help, to hear the commands.")
        }
    }

    /** The camera on or off, from the switch and from the voice command. */
    private fun applyCameraSwitch(on: Boolean) {
        prefs.setBool(Prefs.CAMERA_ON, on)
        loadingSwitches = true
        setSwitch(R.id.swCameraOn, on)
        loadingSwitches = false

        updateCameraStatus(on)

        updateDock()

        if (on) {
            cameraTries = 0
            attachCamera()
            return
        }

        CameraSafetyService.stop(this)
        previewAttached = false
        previewOwner = null
        cameraPreview.visibility = View.GONE
        cameraPlaceholder.visibility = View.VISIBLE
        cameraPlaceholder.text = "📷\n\nCamera is paused.\nTurn it on below."
        cameraStatus.text = "Camera is off."
        cameraOverlay.clear()
        seenChips.visibility = View.GONE
    }

    /**
     * "Should I turn the camera off?" — and nothing happens until answered.
     *
     * The switch is put back where it was straight away, so the screen never
     * claims a change the wearer has not agreed to.
     */
    private fun askCamera(on: Boolean) {
        val now = prefs.getBool(Prefs.CAMERA_ON, true)
        turnSwitchBack(R.id.swCameraOn, now)

        val onYes = {
            if (on && checkSelfPermission(Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else {
                applyCameraSwitch(on)
                speakLoud(if (on) "Camera on." else "Camera off.")
            }
        }

        if (on) {
            confirmThen(
                "Should I turn the camera on?",
                onYes = onYes,
                onNo = { speakLoud("The camera stays off.") }
            )
            return
        }

        // Turning the eye off is the dangerous direction, so it takes two
        // answers before the road stops being watched.
        confirmTwice(
            first = "Should I turn the camera off?",
            second = "Are you sure? The road will not be watched.",
            onYes = onYes,
            onNo = { speakLoud("The camera stays on.") }
        )
    }

    /**
     * The camera card says what the camera is doing, and nothing else.
     *
     * It is a status line, not a button: switching the eye is done on this
     * page's switch or by voice, so a blind wearer is never one stray tap
     * away from losing the camera.
     */
    private fun updateCameraStatus(on: Boolean) {
        if (!::cameraStatusBadge.isInitialized) return
        val granted = checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val watching = on && prefs.getBool(Prefs.SAFESTEP_ON, true)
        val text = when {
            watching && granted -> "📷  Camera is on"
            watching -> "📷  Camera is waiting for permission"
            else -> "📷  Camera is off"
        }
        cameraStatusBadge.text = I18n.t(text)
        cameraStatusBadge.contentDescription = I18n.t(text)
        cameraStatusBadge.setTextColor(
            Color.parseColor(
                when {
                    watching && granted -> "#FF20583A"
                    watching -> "#FF8A5A18"
                    else -> "#FF55685B"
                }
            )
        )
    }

    /** The phone light, from the switch and from the voice command alike. */
    /**
     * The flashlight always looks after itself: it comes on when the camera
     * sees real darkness and goes out when the way is bright again. There is
     * no switch to forget, and asking by voice still works.
     */
    private fun setTorch(on: Boolean) {
        prefs.setBool(Prefs.TORCH, on)
        val worked = CameraSafetyService.get()?.setTorch(on) == true
        speakLoud(
            when {
                worked && on -> "Flashlight on."
                worked -> "Flashlight off."
                else -> "The flashlight is not ready yet."
            }
        )
    }

    private fun attachCamera() {
        if (!::cameraPreview.isInitialized) return

        val wanted = prefs.getBool(Prefs.CAMERA_ON, true) &&
            prefs.getBool(Prefs.SAFESTEP_ON, true)
        val granted = checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

        if (!wanted) {
            cameraPreview.visibility = View.GONE
            cameraPlaceholder.visibility = View.VISIBLE
            cameraPlaceholder.text = "📷\n\nCamera is off.\nTurn on Watch the road."
            cameraOverlay.clear()
            seenChips.visibility = View.GONE
            cameraStatus.text = "Camera is off."
            return
        }
        if (!granted) {
            cameraPreview.visibility = View.GONE
            cameraPlaceholder.visibility = View.VISIBLE
            cameraPlaceholder.text = "📷\n\nTap here to allow the camera."
            cameraOverlay.clear()
            cameraStatus.text = "Camera: permission is needed."
            return
        }

        val cam = CameraSafetyService.get()
        if (cam == null) {
            // The service takes a moment to come up. Say so, and keep trying
            // for a while instead of leaving the old permission message on.
            cameraPreview.visibility = View.GONE
            cameraPlaceholder.visibility = View.VISIBLE
            cameraPlaceholder.text = "📷\n\nStarting the camera…"
            cameraStatus.text = "Camera: starting…"
            CameraSafetyService.start(this)
            if (cameraTries++ < 80) main.postDelayed({ attachCamera() }, 250L)
            return
        }

        // The camera service talks to this screen directly, so its messages
        // show up even when the glasses service is not running.
        cam.statusListener = { text ->
            runOnUiThread { cameraStatus.text = "Camera: $text" }
        }
        cam.seenListener = { labels ->
            runOnUiThread { showSeen(labels) }
        }
        cam.marksListener = { marks ->
            runOnUiThread { cameraOverlay.update(marks) }
        }
        // What the camera sees, said with direction and distance.
        cam.dictateListener = { text ->
            runOnUiThread { speak(text) }
        }
        // The picture box must be on screen before the camera is given to it.
        cameraPreview.visibility = View.VISIBLE

        // A hidden page cannot lay its picture out, so handing the camera a
        // surface now is what leaves the first frame black. The surface is
        // provided the moment the camera page is really shown.
        if (pageSafe.visibility != View.VISIBLE) {
            cameraStatus.text = "Camera: watching. Open the camera view to see it."
            return
        }

        // Words, not an unexplained black rectangle, until real frames come.
        cameraPlaceholder.visibility = View.VISIBLE
        cameraPlaceholder.text = "📷\n\nCamera is warming up…"

        // Attach the picture once per service. If the service was restarted,
        // its old surface is gone, so this puts the picture back.
        if (!previewAttached || previewOwner !== cam) {
            cam.attachPreview(cameraPreview.surfaceProvider)
            previewAttached = true
            previewOwner = cam
        }

        // Never say the camera works until real pictures arrive in the card.
        watchPreviewStream()

        if (cam.isReady()) {
            cameraTries = 0
            showSeen(emptyList())
        } else {
            // The service is up but the camera is still opening.
            cameraStatus.text = "Camera: starting…"
            if (cameraTries++ < 30) main.postDelayed({ attachCamera() }, 400L)
            else cameraStatus.text =
                "Camera: could not start. Close other camera apps and open SafeStep again."
        }
    }

    /**
     * Waits for the picture itself. A camera can be "ready" and still send
     * nothing to the card, which is exactly the black screen.
     */
    private fun watchPreviewStream() {
        if (previewPolling) return
        previewPolling = true
        previewPolls = 0
        pollPreviewStream()
    }

    private fun pollPreviewStream() {
        if (!::cameraPreview.isInitialized) {
            previewPolling = false
            return
        }

        if (cameraPreview.previewStreamState.value == PreviewView.StreamState.STREAMING) {
            previewPolling = false
            // Real frames are here: take the warm-up words away.
            cameraPlaceholder.visibility = View.GONE
            val cam = CameraSafetyService.get()
            cameraStatus.text = if (cam == null || cam.eyeReady()) {
                "Camera: watching the road"
            } else {
                "Camera: the picture is on, but the object detector did not load. " +
                    "Close other apps and open SafeStep again."
            }
            seenChips.visibility = View.VISIBLE
            return
        }
        if (cameraPreview.visibility != View.VISIBLE) {
            previewPolling = false
            return
        }
        if (previewPolls++ < 30) {
            cameraStatus.text = "Camera: connecting the picture…"
            main.postDelayed({ pollPreviewStream() }, 300L)
        } else {
            previewPolling = false
            // The card is on screen but nothing is painted in it.
            cameraStatus.text =
                "Camera: the picture is not showing. Tap the camera card to try again."
            // Forget the old surface so a tap binds the picture from fresh.
            previewAttached = false
        }
    }

    private fun showSeen(labels: List<String>) {
        seenChips.visibility = View.VISIBLE
        if (labels.isEmpty()) {
            seenChips.text = "👁 Nothing in the way"
            return
        }
        seenChips.text = labels.joinToString("   ") { label ->
            "${emojiFor(label)} $label"
        }
    }

    private fun emojiFor(label: String): String = when (label.lowercase()) {
        "car", "taxi", "truck", "bus", "train", "vehicle" -> "🚗"
        "bicycle", "motorcycle" -> "🏍"
        "person" -> "🚶"
        "dog", "cat", "bird", "horse", "cow", "sheep" -> "🐕"
        "chair", "bench", "sofa", "couch", "table", "dining table", "bed" -> "🪑"
        "wall" -> "🧱"
        "stairs" -> "⬆"
        "pothole" -> "🕳"
        else -> "⚠"
    }

    // ---------------------------------------------------------
    //  Map
    // ---------------------------------------------------------
    /**
     * The same map picture, on the whole screen.
     *
     * The view itself is moved, not made again: the roads already drawn, the
     * pin already dropped and the route already shown are all still there, so
     * nothing is downloaded twice and nothing jumps about.
     */
    private fun enterMapFullScreen() {
        if (mapFull) return
        mapFull = true
        startMapLive()
        runCatching {
            mapFrame.removeView(mapView)
            mapFullSlot.addView(
                mapView,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        mapFullOverlay.visibility = View.VISIBLE
        I18n.applyTo(mapFullOverlay)
        main.postDelayed({
            if (mapLoaded) mapView.evaluateJavascript("invalidate()", null)
        }, 120L)
        speakLoud("Map full screen. Tap exit, or press back, to come out.")
    }

    /** Back to the page, with the map exactly where it was. */
    private fun exitMapFullScreen() {
        if (!mapFull) return
        mapFull = false
        runCatching {
            mapFullSlot.removeView(mapView)
            mapFrame.addView(
                mapView,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        mapFullOverlay.visibility = View.GONE
        main.postDelayed({
            if (mapLoaded) mapView.evaluateJavascript("invalidate()", null)
        }, 120L)
    }

    /** Back is the way out of a full screen map, never out of the app. */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (mapFull) {
            exitMapFullScreen()
            return
        }
        super.onBackPressed()
    }

    private fun setUpMap() {
        mapView.settings.javaScriptEnabled = true
        mapView.settings.domStorageEnabled = true
        mapView.settings.allowFileAccess = true
        @Suppress("DEPRECATION")
        mapView.settings.allowUniversalAccessFromFileURLs = true
        mapView.setBackgroundColor(Color.parseColor("#FFEFF4E8"))
        mapView.addJavascriptInterface(MapBridge(), "Android")

        // A finger on the map belongs to the map. The FootPilot page is a
        // ScrollView, which otherwise takes every up-and-down drag for itself
        // and leaves the map looking frozen.
        mapView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        // Keep the map page inside the app, and never send it to a browser.
        mapView.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: android.webkit.WebResourceRequest
            ): Boolean = false
        }
        // Leaflet and the map page are inside the app, so the map opens even
        // on a slow connection; only the map squares come from the internet.
        mapView.loadUrl("file:///android_asset/map.html")
        mapLoaded = true
    }

    private inner class MapBridge {
        @JavascriptInterface
        fun pick(name: String, lat: Double, lng: Double) {
            runOnUiThread {
                destinationText.text = name
                svc()?.setDestination(name, lat, lng)
            }
        }

        @JavascriptInterface
        fun mapReady() {
            runOnUiThread {
                mapView.evaluateJavascript("setLang('${I18n.apiCode()}')", null)
                mapView.evaluateJavascript("invalidate()", null)
                pushMyLocationToMap()
                requestMapLocation()
            }
        }

        @JavascriptInterface
        fun requestMyLocation() {
            runOnUiThread { requestMapLocation() }
        }
    }

    // ---------------------------------------------------------
    //  The map starts at the phone's own position
    // ---------------------------------------------------------
    private fun bestLastLocation(): Location? {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return null
        return try {
            val gps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            val net = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            listOfNotNull(gps, net).maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
    }

    private fun pushMyLocationToMap() {
        val loc = bestLastLocation() ?: return
        pushFix(loc)
    }

    /**
     * One fresh fix on the map: where, how accurate, which way and how fast.
     *
     * The compass reading rides along, so the pointer starts out in the
     * right direction even before the next sensor event arrives.
     */
    private fun pushFix(loc: Location) {
        if (!mapLoaded) return
        val bearing = if (loc.hasBearing()) loc.bearing.toDouble() else -1.0
        val speed = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        mapView.evaluateJavascript(
            "setStart(${loc.latitude}, ${loc.longitude}, '', " +
                "${loc.accuracy.toDouble()}, $bearing, $speed, $mapHeading)",
            null
        )
        updateLiveAddress(loc)
    }

    // ---------------------------------------------------------
    //  The live address, under the map
    // ---------------------------------------------------------
    private var liveAddrAt = 0L
    private var liveAddrLat = 0.0
    private var liveAddrLng = 0.0

    /**
     * The street and area the phone is really in, refreshed as the wearer
     * walks. One lookup at a time, only after a real move, so the free map
     * service is not hammered and the line never flickers between old fixes.
     */
    private fun updateLiveAddress(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        val moved = if (liveAddrLat == 0.0 && liveAddrLng == 0.0) Double.MAX_VALUE else {
            val d = FloatArray(1)
            Location.distanceBetween(liveAddrLat, liveAddrLng, loc.latitude, loc.longitude, d)
            d[0].toDouble()
        }
        if (now - liveAddrAt < 10_000L && moved < 15.0) return
        liveAddrAt = now
        liveAddrLat = loc.latitude
        liveAddrLng = loc.longitude
        val acc = loc.accuracy.toInt()
        Thread {
            val address = reverseAddress(loc.latitude, loc.longitude)
            main.post {
                if (isFinishing || isDestroyed) return@post
                liveAddressText.text = when {
                    address != null && acc > 0 ->
                        "📍  $address · accurate to $acc m"
                    address != null -> "📍  $address"
                    acc > 0 -> "📍  Live location · accurate to $acc m"
                    else -> "📍  Live location"
                }
            }
        }.start()
    }

    /** The street name for a point, free from OpenStreetMap. */
    private fun reverseAddress(lat: Double, lng: Double): String? {
        return try {
            val url = java.net.URL(
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18" +
                    "&accept-language=${I18n.apiCode()}&lat=$lat&lon=$lng"
            )
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "SafeStep/1.6 (Android walking aid)")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val name = JSONObject(body).optString("display_name", "")
            name.split(",").take(3).joinToString(", ").trim().ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The map is on screen: the pointer turns with the phone and the picture
     * follows the walk, the way a map on a phone is expected to.
     *
     * Both are started here and stopped when the page goes away, so neither
     * the compass nor the GPS runs in a pocket.
     */
    private fun startMapLive() {
        if (!resumed) return
        startMapTracking()
        val c = compass ?: Compass(this) { degrees ->
            mapHeading = degrees
            if (mapLoaded) {
                mapView.evaluateJavascript("setHeading($degrees)", null)
            }
        }.also { compass = it }
        c.start()
    }

    private fun stopMapLive() {
        compass?.stop()
        stopMapTracking()
    }

    @SuppressLint("MissingPermission")
    private fun startMapTracking() {
        if (mapTrackListener != null) return
        if (!resumed) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = pushFix(location)
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        mapTrackListener = listener
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1500L, 1f, listener,
                    Looper.getMainLooper()
                )
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 2500L, 3f, listener,
                    Looper.getMainLooper()
                )
            }
        } catch (e: Exception) {
            mapTrackListener = null
        }
    }

    private fun stopMapTracking() {
        val listener = mapTrackListener ?: return
        mapTrackListener = null
        runCatching {
            (getSystemService(LOCATION_SERVICE) as? LocationManager)?.removeUpdates(listener)
        }
    }

    private fun requestMapLocation() {
        if (mapAskedForFix) return
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        mapAskedForFix = true
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                pushFix(location)
                stopMapFix()
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        mapFixListener = listener
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000L, 2f, listener, Looper.getMainLooper()
                )
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 1000L, 5f, listener, Looper.getMainLooper()
                )
            }
            main.postDelayed({ stopMapFix() }, 12000L)
        } catch (e: Exception) {
            stopMapFix()
        }
    }

    private fun stopMapFix() {
        mapAskedForFix = false
        val listener = mapFixListener ?: return
        mapFixListener = null
        runCatching {
            (getSystemService(LOCATION_SERVICE) as? LocationManager)?.removeUpdates(listener)
        }
    }

    private fun startWalking() {
        val service = svc()
        if (service == null) {
            homeStatus.text = "Start SafeStep first, then choose a place."
            return
        }
        if (prefs.getString(Prefs.DESTINATION, "").isBlank()) {
            destinationText.text = "Tap the map above to choose a place first"
            return
        }
        showPage(2)
        // Walking is a full-screen job: the map takes the whole phone by
        // itself, the way a navigation app does, with no extra tap.
        enterMapFullScreen()
        service.startNavigation()
        updateWalkUi(service.isNavigating())
    }

    /**
     * The Start button shows that the walk has really begun: it dims and
     * says so, instead of looking exactly as it did before the tap.
     */
    private fun updateWalkUi(walking: Boolean) {
        val start = findViewById<Button>(R.id.startNavButton)
        val stop = findViewById<Button>(R.id.stopNavButton)
        start.isEnabled = !walking
        start.alpha = if (walking) 0.45f else 1f
        start.text = I18n.t(if (walking) "✓  WALKING — STARTED" else "START WALKING")
        stop.isEnabled = walking
        stop.alpha = if (walking) 1f else 0.45f
    }

    /**
     * The phone was turned in the hand.
     *
     * Nothing is rebuilt, so the map has to be told to measure again, turn
     * itself to the new direction and put the walker back in the middle.
     * Two nudges: the first after the layout has settled, the second for
     * phones that resize their window in two steps.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!mapLoaded) return
        main.postDelayed({ mapView.evaluateJavascript("invalidate()", null) }, 200L)
        main.postDelayed({ mapView.evaluateJavascript("invalidate()", null) }, 700L)
    }

    // ---------------------------------------------------------
    //  Destination by voice
    // ---------------------------------------------------------
    private fun askDestination() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        )
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, I18n.speechTag())
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, I18n.t("Say your destination"))
        try {
            startActivityForResult(intent, REQ_SPEECH)
        } catch (e: Exception) {
            destinationText.text = "Tap the map to choose a place instead"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        // The Bluetooth window came back. Whether it was allowed, or the
        // wearer switched the radio on some other way, connect straight away.
        if (requestCode == REQ_BLUETOOTH) {
            val adapter = runCatching {
                (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            }.getOrNull()
            val on = runCatching { adapter?.isEnabled == true }.getOrDefault(false) ||
                resultCode == RESULT_OK
            val wanted = connectAfterBluetooth
            connectAfterBluetooth = false
            if (on) {
                if (wanted) {
                    speakLoud("Bluetooth is on. Looking for the glasses.")
                    main.postDelayed({ onConnectTapped() }, 600L)
                }
            } else {
                homeStatus.text = I18n.t("Not connected yet")
                focusStatus.text = I18n.t("Glasses are off right now")
                speakLoud("Bluetooth stays off. I cannot find the glasses without it.")
            }
            return
        }

        if (requestCode != REQ_SPEECH) return
        if (resultCode != RESULT_OK) return
        val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (spoken.isNullOrBlank()) return
        destinationText.text = "Looking for $spoken…"
        svc()?.searchDestination(spoken)
    }

    // ---------------------------------------------------------
    //  Permissions
    // ---------------------------------------------------------
    private fun ensurePermissions() {
        val missing = ArrayList<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) !=
                PackageManager.PERMISSION_GRANTED
            ) missing.add(Manifest.permission.BLUETOOTH_SCAN)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
            ) missing.add(Manifest.permission.BLUETOOTH_CONNECT)
        }

        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) missing.add(Manifest.permission.ACCESS_FINE_LOCATION)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) missing.add(Manifest.permission.POST_NOTIFICATIONS)

        if (checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) missing.add(Manifest.permission.CAMERA)

        // The ears need the microphone. Asked once, with everything else, so
        // a blind user is never sent hunting through Settings.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) missing.add(Manifest.permission.RECORD_AUDIO)

        if (missing.isNotEmpty()) {
            requestPermissions(missing.distinct().toTypedArray(), REQ_MAIN)
            return
        }

        // Navigation must keep working when the screen is off.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            !askedBackgroundLocation &&
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedBackgroundLocation = true
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                REQ_BACKGROUND
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_MAIN -> {
                val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
                if (fine) {
                    GlassesService.start(this)
                    attachTries = 0
                    attachService()
                    ensurePermissions()
                } else {
                    statusText.text = getString(R.string.permission_needed)
                }
                // The camera does not depend on the location answer.
                cameraTries = 0
                attachCamera()
                updateCameraStatus(prefs.getBool(Prefs.CAMERA_ON, true))
                requestMapLocation()
                // The ears come back on their own once the microphone is
                // allowed — but only if the wearer already asked for them.
                // Merely granting the permission must not open the microphone.
                if (micOpened && prefs.getBool(Prefs.VOICE_COMMANDS, true)) {
                    voiceCommands?.start()
                }
            }

            REQ_CAMERA -> {
                cameraTries = 0
                attachCamera()
                updateCameraStatus(prefs.getBool(Prefs.CAMERA_ON, true))
            }

            REQ_MIC -> {
                // The wearer tapped the microphone, so the ears may open now.
                setMicOpened(true)
                prefs.setBool(Prefs.LISTEN_PAUSED, false)
                updateListenButton()
                updateDock()
                if (prefs.getBool(Prefs.VOICE_COMMANDS, true)) voiceCommands?.start()
                voiceCommands?.listenNow()
                speak("Listening. Say, where am I.")
            }

            REQ_BACKGROUND -> {
                cameraTries = 0
                attachCamera()
            }

            REQ_BT_PERMISSION -> {
                val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                        PackageManager.PERMISSION_GRANTED &&
                        checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
                        PackageManager.PERMISSION_GRANTED)
                if (allowed && connectAfterBluetooth) {
                    // Now the system's own Bluetooth window can be opened.
                    onConnectTapped()
                } else if (!allowed) {
                    connectAfterBluetooth = false
                    homeStatus.text = I18n.t("Bluetooth permission is needed to find the glasses.")
                    speakLoud("Bluetooth permission is needed to find the glasses.")
                    // False means Android will not ask again, so the question
                    // dialog is the only thing that can still help.
                    val canAsk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_SCAN) ||
                        shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)
                    if (!canAsk) showBluetoothPermissionDialog()
                }
            }
        }
    }

    companion object {
        /** Set when the app is opened by four shakes or the volume pair. */
        const val EXTRA_FROM_TRIGGER = "from_trigger"

        /** One of these alone means "be quiet and stop listening". */
        private val QUIET_WORDS =
            setOf(
                "stop", "quiet", "silence", "shut", "enough", "pause", "mute",
                "hush", "shush", "stopit"
            )

        /** The answer to "should I …?". */
        private val YES_WORDS = setOf(
            "yes", "yeah", "yep", "ok", "okay", "sure", "confirm", "correct",
            "haan", "han", "ji", "bilkul", "sahi", "acha", "accha"
        )
        private val NO_WORDS = setOf(
            "no", "nope", "nah", "dont", "cancel", "wrong", "negative",
            "nahi", "nahin", "mat"
        )

        private const val REQ_MAIN = 201
        private const val REQ_BACKGROUND = 202
        private const val REQ_SPEECH = 203
        private const val REQ_CAMERA = 204
        private const val REQ_MIC = 205
        private const val REQ_BLUETOOTH = 206
        private const val REQ_BT_PERMISSION = 207
    }
}
