package com.safestep.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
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
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.camera.view.PreviewView
import org.json.JSONObject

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

    private lateinit var cameraPreview: PreviewView
    private lateinit var cameraOverlay: DetectionOverlay
    private lateinit var cameraPlaceholder: TextView
    private lateinit var cameraStatus: TextView
    private lateinit var seenChips: TextView

    private lateinit var mapView: WebView
    private lateinit var destinationText: TextView
    private lateinit var geminiField: EditText
    private lateinit var shortcutStatus: TextView

    private lateinit var navHome: View
    private lateinit var navSafe: View
    private lateinit var navFoot: View
    private lateinit var pageHome: View
    private lateinit var pageSafe: View
    private lateinit var pageFoot: View

    private val main = Handler(Looper.getMainLooper())
    private var attachTries = 0
    private var cameraTries = 0
    private var loadingSwitches = false
    private var previewAttached = false
    private var previewOwner: CameraSafetyService? = null
    private var previewPolls = 0
    private var previewPolling = false
    private var askedBackgroundLocation = false
    private var mapLoaded = false
    private var mapAskedForFix = false
    private var mapFixListener: LocationListener? = null
    private var lastVolUpAt = 0L
    private var lastVolDownAt = 0L
    private var revertingMaster = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        appContent = findViewById(R.id.appContent)
        focusOverlay = findViewById(R.id.focusOverlay)
        focusStatus = findViewById(R.id.focusStatus)
        focusConnectButton = findViewById(R.id.focusConnectButton)

        statusText = findViewById(R.id.statusText)
        homeStatus = findViewById(R.id.homeStatus)
        homeConnectButton = findViewById(R.id.homeConnectButton)

        cameraPreview = findViewById(R.id.cameraPreview)
        cameraOverlay = findViewById(R.id.cameraOverlay)
        cameraPlaceholder = findViewById(R.id.cameraPlaceholder)
        cameraStatus = findViewById(R.id.cameraStatus)
        seenChips = findViewById(R.id.seenChips)

        mapView = findViewById(R.id.mapView)
        destinationText = findViewById(R.id.destinationText)
        geminiField = findViewById(R.id.geminiField)
        shortcutStatus = findViewById(R.id.shortcutStatus)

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
        pageHome = findViewById(R.id.pageHome)
        pageSafe = findViewById(R.id.pageSafe)
        pageFoot = findViewById(R.id.pageFoot)

        geminiField.setText(prefs.getString(Prefs.GEMINI_KEY, ""))

        loadSwitches()
        wireNavigation()
        wireButtons()
        setUpMap()

        showPage(0)
        showFocusOverlay()

        // The master slide is remembered, and it really silences everything.
        applySafetyState(prefs.getBool(Prefs.SAFESTEP_ON, true))

        GlassesService.start(this)

        val saved = prefs.getString(Prefs.DESTINATION, "")
        if (saved.isNotBlank()) destinationText.text = saved
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // Opened again by the volume shortcut or four shakes.
        hideFocusOverlay()
        attachTries = 0
        attachService()
    }

    override fun onResume() {
        super.onResume()
        attachTries = 0
        cameraTries = 0
        attachService()
        ensurePermissions()
        if (GlassesService.canRun(this)) GlassesService.start(this)
        attachCamera()
        updateShortcutStatus()
        if (mapLoaded) {
            mapView.onResume()
            pushMyLocationToMap()
        }
    }

    override fun onPause() {
        super.onPause()
        val s = GlassesService.get()
        s?.statusListener = null
        s?.connectedListener = null
        s?.routeListener = null
        s?.mapPointListener = null
        val cam = CameraSafetyService.get()
        cam?.seenListener = null
        cam?.marksListener = null
        if (::cameraOverlay.isInitialized) cameraOverlay.clear()
        if (previewAttached) {
            cam?.detachPreview()
            previewAttached = false
            previewOwner = null
        }
        stopMapFix()
        if (mapLoaded) mapView.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
    }

    // ---------------------------------------------------------
    //  Tabs
    // ---------------------------------------------------------
    private fun wireNavigation() {
        navHome.setOnClickListener { showPage(0) }
        navSafe.setOnClickListener { showPage(1) }
        navFoot.setOnClickListener { showPage(2) }
    }

    private fun showPage(index: Int) {
        pageHome.visibility = if (index == 0) View.VISIBLE else View.GONE
        pageSafe.visibility = if (index == 1) View.VISIBLE else View.GONE
        pageFoot.visibility = if (index == 2) View.VISIBLE else View.GONE

        styleTab(navHome, index == 0)
        styleTab(navSafe, index == 1)
        styleTab(navFoot, index == 2)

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
        label.setTextColor(Color.parseColor(if (active) "#FF4A2FA8" else "#FF6E6790"))
        label.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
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

        updateConnectState(service.isConnected())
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
        shortcutStatus.text = if (isAccessibilityOn()) {
            "Ready: press Volume Up and Volume Down together."
        } else {
            "Not active yet. Tap the button below, then turn SafeStep on in the list."
        }
    }

    /** Volume Up + Volume Down, while this screen is open. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!prefs.getBool(Prefs.TRIGGER_VOLUME, true)) {
                return super.onKeyDown(keyCode, event)
            }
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
        if (service != null && service.isConnected()) {
            showPage(2)
            service.whereAmI()
            return
        }
        homeStatus.text = "Looking for the glasses…"
        focusStatus.text = "Looking for the glasses…"
        ensurePermissions()
        GlassesService.start(this)
        main.postDelayed({
            attachService()
            svc()?.connect()
        }, 500L)
    }

    // ---------------------------------------------------------
    //  Traffic lights: what the free key is, in plain words
    // ---------------------------------------------------------
    private fun saveKey(raw: String) {
        val key = raw.trim()
        prefs.setString(Prefs.GEMINI_KEY, key)
        geminiField.setText(key)
        cameraStatus.text = if (key.isBlank()) {
            "Key removed. Vehicles and obstacles still work."
        } else {
            "Key saved. Traffic lights start within a minute."
        }
        Toast.makeText(
            this,
            if (key.isBlank()) "Key removed" else "Key saved",
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * A big, simple window for the key: it opens over the page, so the box and
     * the keyboard are always reachable, however far the page is scrolled.
     */
    private fun showKeyDialog() {
        val pad = (16 * resources.displayMetrics.density).toInt()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }

        box.addView(TextView(this).apply {
            text = "Vehicles, people and animals work without a key. Traffic lights, " +
                "potholes, walls and steps need a free key from Google.\n\n" +
                "1. Tap “Get a free key from Google”.\n" +
                "2. Sign in with any Google account.\n" +
                "3. Tap “Create API key”, then copy it.\n" +
                "4. Come back, tap “Paste key”, then Save."
            textSize = 14f
            setTextColor(Color.parseColor("#FF3B3355"))
        })

        val field = EditText(this).apply {
            hint = "Your key goes here"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(prefs.getString(Prefs.GEMINI_KEY, ""))
            setSelection(text.length)
            minHeight = (56 * resources.displayMetrics.density).toInt()
        }
        box.addView(field)

        box.addView(Button(this).apply {
            text = "Paste key"
            isAllCaps = false
            setOnClickListener {
                val clip = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val text = clip?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()?.trim().orEmpty()
                if (text.isBlank()) {
                    Toast.makeText(
                        this@MainActivity,
                        "Nothing to paste yet. Copy the key first.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    field.setText(text)
                    field.setSelection(text.length)
                }
            }
        })

        box.addView(Button(this).apply {
            text = "Get a free key from Google"
            isAllCaps = false
            setOnClickListener {
                runCatching {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://aistudio.google.com/apikey")
                        )
                    )
                }
            }
        })

        AlertDialog.Builder(this)
            .setTitle("Google key (optional)")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ -> saveKey(field.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showKeyGuide() {
        AlertDialog.Builder(this)
            .setTitle("Traffic lights and potholes")
            .setMessage(
                "Vehicles and obstacles already work by themselves, with no key " +
                    "and no internet.\n\n" +
                    "Reading light colours, potholes, walls and steps needs a free " +
                    "key from Google. It costs nothing.\n\n" +
                    "1. Tap “Get the free key”.\n" +
                    "2. Sign in with any Google account.\n" +
                    "3. Tap “Create API key”.\n" +
                    "4. Copy the long text it shows.\n" +
                    "5. Paste it in the box and tap Save key.\n\n" +
                    "Everything else keeps working without it."
            )
            .setPositiveButton("Get the free key") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://aistudio.google.com/apikey")
                        )
                    )
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun updateConnectState(connected: Boolean) {
        val text = if (connected) "DISCONNECT GLASSES" else "CONNECT GLASSES"
        homeConnectButton.text = text
        focusConnectButton.text = text
        homeConnectButton.setBackgroundResource(
            if (connected) R.drawable.bg_connect_on else R.drawable.bg_connect
        )
        focusConnectButton.setBackgroundResource(
            if (connected) R.drawable.bg_connect_on else R.drawable.bg_connect
        )
        homeConnectButton.setTextColor(
            if (connected) Color.parseColor("#FF241C3B") else Color.WHITE
        )
        focusConnectButton.setTextColor(
            if (connected) Color.parseColor("#FF241C3B") else Color.WHITE
        )

        homeStatus.text = if (connected) "Connected — you are protected" else "Not connected yet"
        focusStatus.text = if (connected) "Glasses connected." else "Glasses are off right now"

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
        setSwitch(R.id.swCloudEye, prefs.getBool(Prefs.CLOUD_ON, true))
        setSwitch(R.id.swSafeStepOn, prefs.getBool(Prefs.SAFESTEP_ON, true))
        setSwitch(R.id.swSmartLearn, prefs.getBool(Prefs.SMART_LEARN, true))
        setSwitch(R.id.swNavVoice, prefs.getBool(Prefs.VOICE_NAV, true))
        setSwitch(R.id.swNavVib, prefs.getBool(Prefs.VIB_NAV, true))
        setSwitch(R.id.swNavDistance, prefs.getBool(Prefs.VOICE_DISTANCE, false))
        setSwitch(R.id.swTriggerVolume, prefs.getBool(Prefs.TRIGGER_VOLUME, true))
        setSwitch(R.id.swTriggerShake, prefs.getBool(Prefs.TRIGGER_SHAKE, true))
        loadingSwitches = false
    }

    private fun setSwitch(id: Int, checked: Boolean) {
        findViewById<Switch>(id).isChecked = checked
    }

    private fun wireButtons() {
        homeConnectButton.setOnClickListener { onConnectTapped() }
        focusConnectButton.setOnClickListener { onConnectTapped() }
        findViewById<View>(R.id.notNow).setOnClickListener { hideFocusOverlay() }

        findViewById<View>(R.id.homeOpenCamera).setOnClickListener { showPage(1) }
        findViewById<View>(R.id.homeOpenMap).setOnClickListener { showPage(2) }

        findViewById<Button>(R.id.whereAmIButton).setOnClickListener { svc()?.whereAmI() }
        findViewById<Button>(R.id.destButton).setOnClickListener { askDestination() }
        findViewById<Button>(R.id.startNavButton).setOnClickListener { startWalking() }
        findViewById<Button>(R.id.stopNavButton).setOnClickListener { svc()?.stopNavigation() }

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

        findViewById<Button>(R.id.saveGeminiButton).setOnClickListener {
            saveKey(geminiField.text.toString())
        }

        findViewById<Button>(R.id.geminiHelpButton).setOnClickListener { showKeyGuide() }

        // One big button right under the camera card, so the key can be added
        // without hunting and scrolling for a small box.
        findViewById<Button>(R.id.keyButton).setOnClickListener { showKeyDialog() }

        // Copying a key on a phone is hard: one tap pastes and saves it.
        findViewById<Button>(R.id.pasteGeminiButton).setOnClickListener {
            val clip = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val text = clip?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (text.isBlank()) {
                cameraStatus.text = "Copy your key first, then tap Paste key."
            } else {
                saveKey(text)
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
        bindSwitch(R.id.swVoiceBattery, Prefs.VOICE_BATTERY)
        bindSwitch(R.id.swCloudEye, Prefs.CLOUD_ON)
        bindSwitch(R.id.swSmartLearn, Prefs.SMART_LEARN)
        bindSwitch(R.id.swTriggerVolume, Prefs.TRIGGER_VOLUME)

        // The whole system, in one slide. Turning it off asks first, the same
        // way disconnecting the glasses does.
        findViewById<Switch>(R.id.swSafeStepOn).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches || revertingMaster) return@setOnCheckedChangeListener
            if (checked) applySafetyState(true) else askBeforeTurningOff()
        }

        // Vibration master reaches both safety and navigation.
        findViewById<Switch>(R.id.swSafetyVib).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            prefs.setBool(Prefs.VIB_SAFETY, checked)
            prefs.setBool(Prefs.VIB_MASTER, checked)
        }

        // The camera is a separate service; turning it off really stops it.
        findViewById<Switch>(R.id.swCameraOn).setOnCheckedChangeListener { _, checked ->
            if (loadingSwitches) return@setOnCheckedChangeListener
            prefs.setBool(Prefs.CAMERA_ON, checked)
            if (checked) {
                attachCamera()
            } else {
                CameraSafetyService.stop(this)
                previewAttached = false
                cameraPreview.visibility = View.GONE
                cameraPlaceholder.visibility = View.VISIBLE
                cameraPlaceholder.text = "📷\n\nCamera is paused.\nTurn it on below."
                cameraStatus.text = "Camera is off."
                cameraOverlay.clear()
                seenChips.visibility = View.GONE
            }
        }

        findViewById<Switch>(R.id.swVoiceMaster).setOnCheckedChangeListener { _, checked ->
            prefs.setBool(Prefs.VOICE_MASTER, checked)
            svc()?.refreshVoice()
        }

        findViewById<Switch>(R.id.swTriggerShake).setOnCheckedChangeListener { _, checked ->
            prefs.setBool(Prefs.TRIGGER_SHAKE, checked)
            svc()?.restartShakeWatch()
        }

        findViewById<Switch>(R.id.swNavDistance).setOnCheckedChangeListener { _, checked ->
            prefs.setBool(Prefs.VOICE_DISTANCE, checked)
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
        val service = svc()
        if (service == null) {
            ensurePermissions()
            GlassesService.start(this)
            main.postDelayed({ attachService(); onConnectTapped() }, 500L)
            return
        }
        if (service.isConnected()) confirmDisconnect() else {
            ensurePermissions()
            service.connect()
            homeStatus.text = "Looking for the glasses…"
            focusStatus.text = "Looking for the glasses…"
        }
    }

    private fun confirmDisconnect() {
        AlertDialog.Builder(this)
            .setTitle("Disconnect the glasses?")
            .setMessage("SafeStep will stop warning you until you connect again.")
            .setPositiveButton("Disconnect") { _, _ ->
                svc()?.disconnectGlasses()
                updateConnectState(false)
            }
            .setNegativeButton("Cancel") { _, _ -> }
            .show()
    }

    // ---------------------------------------------------------
    //  Camera view
    // ---------------------------------------------------------
    /**
     * The master slide. On: the camera watches and the glasses buzz. Off:
     * everything stops at once — camera analysis, buzzes and voice warnings —
     * so the wearer gets silence without hunting through the settings.
     */
    /** Off is a big step, so it is asked for in two taps, like disconnecting. */
    private fun askBeforeTurningOff() {
        AlertDialog.Builder(this)
            .setTitle("Turn SafeStep off?")
            .setMessage(
                "The camera stops, and nothing buzzes or speaks until you turn it " +
                    "back on.\n\nFootPilot keeps working if you start a walk."
            )
            .setPositiveButton("Turn it off") { _, _ -> applySafetyState(false) }
            .setNegativeButton("Keep it on") { _, _ -> revertMasterSwitch() }
            .setOnCancelListener { revertMasterSwitch() }
            .show()
    }

    private fun revertMasterSwitch() {
        revertingMaster = true
        findViewById<Switch>(R.id.swSafeStepOn).isChecked = true
        revertingMaster = false
    }

    private fun applySafetyState(on: Boolean) {
        prefs.setBool(Prefs.SAFESTEP_ON, on)
        findViewById<Switch>(R.id.swSafeStepOn).isChecked = on
        findViewById<TextView>(R.id.masterStateText).text =
            if (on) "On — watching and buzzing" else "Off — nothing will buzz"

        if (on) {
            statusText.text = "SafeStep is on."
            cameraTries = 0
            attachCamera()
            return
        }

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
        // The picture box must be on screen before the camera is given to it.
        cameraPreview.visibility = View.VISIBLE
        cameraPlaceholder.visibility = View.GONE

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
    private fun setUpMap() {
        mapView.settings.javaScriptEnabled = true
        mapView.settings.domStorageEnabled = true
        mapView.settings.allowFileAccess = true
        @Suppress("DEPRECATION")
        mapView.settings.allowUniversalAccessFromFileURLs = true
        mapView.setBackgroundColor(Color.parseColor("#FFEFF4E8"))
        mapView.addJavascriptInterface(MapBridge(), "Android")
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
        if (!mapLoaded) return
        val loc = bestLastLocation() ?: return
        mapView.evaluateJavascript(
            "setStart(${loc.latitude}, ${loc.longitude}, 'You are here')", null
        )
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
                mapView.evaluateJavascript(
                    "setStart(${location.latitude}, ${location.longitude}, 'You are here')",
                    null
                )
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
        service.startNavigation()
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
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Say your destination")
        try {
            startActivityForResult(intent, REQ_SPEECH)
        } catch (e: Exception) {
            destinationText.text = "Tap the map to choose a place instead"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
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
                requestMapLocation()
            }

            REQ_CAMERA -> {
                cameraTries = 0
                attachCamera()
            }

            REQ_BACKGROUND -> {
                cameraTries = 0
                attachCamera()
            }
        }
    }

    companion object {
        private const val REQ_MAIN = 201
        private const val REQ_BACKGROUND = 202
        private const val REQ_SPEECH = 203
        private const val REQ_CAMERA = 204
    }
}
