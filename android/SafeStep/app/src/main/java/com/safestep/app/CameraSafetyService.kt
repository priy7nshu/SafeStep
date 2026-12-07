package com.safestep.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Keeps the camera looking at the road while the screen is off, the phone is
 * in a pocket-sized chest strap, or another app is open.
 *
 * Android only lets a camera foreground service start while the app is on
 * screen, so this service is started from the SafeStep screen (once) and then
 * stays alive until the camera switch is turned off.
 */
class CameraSafetyService : LifecycleService() {

    companion object {
        private const val TAG = "SafeStepCamera"
        private const val CHANNEL_ID = "safestep_camera"
        private const val NOTIF_ID = 43

        fun canStart(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

        /** Call only while the SafeStep screen is visible. */
        fun start(context: Context) {
            if (!canStart(context)) return
            val intent = Intent(context, CameraSafetyService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "The camera service could not start", e)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, CameraSafetyService::class.java)) }
        }

        @Volatile
        private var inst: CameraSafetyService? = null

        fun get(): CameraSafetyService? = inst
    }

    private lateinit var prefs: Prefs
    private lateinit var brain: SafetyBrain
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val started = AtomicBoolean(false)

    /** How many times the camera has been tried, so a busy camera retries. */
    private var cameraTries = 0

    /** The screen listens here to show what the camera sees. */
    var seenListener: ((List<String>) -> Unit)? = null

    /** The screen listens here to draw a box around each thing it sees. */
    var marksListener: ((List<SeenMark>) -> Unit)? = null

    /** The screen listens here for "Camera: …" messages, even with no glasses. */
    var statusListener: ((String) -> Unit)? = null

    /**
     * Where a spoken description of what the camera sees goes. The screen
     * answers when it is open; otherwise the always-on service speaks.
     */
    var dictateListener: ((String) -> Unit)? = null

    /** True once the camera is really bound and sending pictures. */
    fun isReady(): Boolean = started.get()

    /** True when the on-phone object model loaded and can see things. */
    fun eyeReady(): Boolean = runCatching { brain.eyeReady() }.getOrDefault(false)

    /**
     * What is in front of the wearer, in words, with rough metres. Used by the
     * spoken command "what is in front of me" and by the button of the same
     * name, so a sighted person standing next to the wearer gets the same
     * answer the wearer hears.
     */
    fun describeAhead(): String = runCatching { brain.describeAhead() }
        .getOrDefault("The camera is not ready yet.")

    /**
     * Turns the phone light on or off by hand.
     *
     * A person on the switch always wins: switching it off in the dark also
     * stops the automatic light from switching it straight back on.
     */
    fun setTorch(on: Boolean): Boolean {
        // Only a light switched off in the dark needs blocking; doing it in
        // daylight would quietly disable the automatic light until morning.
        autoBlocked = !on && autoTorch?.isDark() == true
        autoLit = false
        autoTries = 0
        return switchTorch(on)
    }

    private fun switchTorch(on: Boolean): Boolean {
        val current = camera ?: return false
        return try {
            current.cameraControl.enableTorch(on)
            autoTorch?.noteTorch(on)
            true
        } catch (e: Exception) {
            Log.w(TAG, "The flashlight could not be switched", e)
            false
        }
    }

    /**
     * Puts the light out even when the camera is between binds.
     *
     * A switch-off asked for while the camera was unbound used to be dropped
     * silently, and nothing ever asked again, so the LED stayed on. This tries
     * now and a few more times shortly after, then gives up.
     */
    private fun switchTorchOff(tries: Int = 0) {
        if (switchTorch(false)) return
        if (tries >= 5) return
        main.postDelayed({ switchTorchOff(tries + 1) }, 1_500L)
    }

    /**
     * Puts back the light the wearer had, on a camera that has just bound.
     *
     * A fresh bind comes back with its torch off, even when the wearer is
     * still standing in the dark, so a light that was on is lit again.
     */
    private fun restoreLights() {
        if (prefs.getBool(Prefs.TORCH, false)) {
            setTorch(true)
            return
        }
        if (!prefs.getBool(Prefs.TORCH_AUTO, false)) return
        startAutoTorch()
        if (autoLit) {
            switchTorch(true)
        } else if (autoTorch?.isDark() == true) {
            onDark(true)
        }
    }

    // ---------------------------------------------------------
    //  The light that comes on by itself
    // ---------------------------------------------------------
    /** True when the automatic light is the one that lit the torch. */
    private var autoLit = false

    /** True when the torch was switched off by hand in the dark. */
    private var autoBlocked = false

    private var autoTries = 0
    private var autoTorch: AutoTorch? = null

    /** Last time the camera's brightness was read, so it is not read per frame. */
    private var lumaAt = 0L

    /**
     * Average brightness of the frame, 0..255, sampled on a coarse grid.
     *
     * Reading a few hundred pixels is cheap enough to do while the road is
     * being watched, and it measures the light on the pavement rather than
     * the light on the phone.
     */
    private fun sampleLuma(bitmap: Bitmap) {
        val watcher = autoTorch ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lumaAt < 350L) return
        lumaAt = now

        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return

        val stepX = maxOf(1, w / 24)
        val stepY = maxOf(1, h / 18)
        var sum = 0L
        var count = 0
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val c = bitmap.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                sum += (r * 299 + g * 587 + b * 114) / 1000
                count++
                x += stepX
            }
            y += stepY
        }
        if (count > 0) watcher.onLuma(sum.toFloat() / count)
    }

    /** Called when the auto-flashlight switch on the camera page changes. */
    fun refreshAutoTorch() {
        autoTries = 0
        if (prefs.getBool(Prefs.TORCH_AUTO, false)) {
            startAutoTorch()
            return
        }
        autoTorch?.stop()
        autoTorch = null
        autoBlocked = false
        if (autoLit) {
            autoLit = false
            switchTorchOff()
        }
    }

    private fun startAutoTorch() {
        if (!prefs.getBool(Prefs.TORCH_AUTO, false)) return
        val watcher = autoTorch ?: AutoTorch { dark -> onDark(dark) }
            .also { autoTorch = it }
        watcher.noteTorch(prefs.getBool(Prefs.TORCH, false) || autoLit)
        watcher.start()
    }

    /**
     * What the camera can see has changed.
     *
     * Only a real change is acted on: a road too dark to walk by for a few
     * seconds lights the way, and a clearly bright picture for longer puts the
     * light out again. A flashlight switched on by hand stays on, and one
     * switched off by hand stays off until the picture is dark again.
     */
    private fun onDark(dark: Boolean) {
        if (!prefs.getBool(Prefs.TORCH_AUTO, false)) return

        if (!dark) {
            autoBlocked = false
            autoTries = 0
            if (autoLit) {
                autoLit = false
                if (switchTorch(false)) {
                    statusListener?.invoke("the light is back — flashlight off")
                    updateNotification("Watching the road ahead")
                } else {
                    // The camera is between binds; put it out as soon as it
                    // is back instead of leaving the LED lit for good.
                    switchTorchOff(1)
                }
            }
            return
        }

        if (autoLit || autoBlocked) return
        if (prefs.getBool(Prefs.TORCH, false)) return

        if (switchTorch(true)) {
            autoLit = true
            autoTries = 0
            statusListener?.invoke("dark here — flashlight on")
            updateNotification("Dark street — flashlight on")
            return
        }

        // The camera may still be opening. Try again while it is still dark,
        // but only for a little while: a camera that never opens must not
        // leave a timer ticking all night.
        if (autoTries >= 10) return
        autoTries++
        main.postDelayed({
            val watcher = autoTorch
            if (watcher != null && watcher.isDark() && !autoLit && !autoBlocked &&
                prefs.getBool(Prefs.TORCH_AUTO, false)
            ) {
                onDark(true)
            }
        }, 3_000L)
    }

    private var previewSurface: Preview.SurfaceProvider? = null
    private var analysis: ImageAnalysis? = null

    /**
     * The picture use case, made once and reused.
     *
     * A fresh Preview on every bind gives the screen a new surface request it
     * may never answer, which is a black card. The same object, handed the
     * screen's surface again, keeps the picture where the screen already is.
     */
    private var preview: Preview? = null

    /** True while a bind is already waiting to run. */
    private var bindPending = false
    private val main = Handler(Looper.getMainLooper())

    /** True when the current camera binding really includes the picture. */
    private var previewBound = false

    // ---- the lens itself ----
    /** Focal length of the lens, in millimetres, as the hardware reports it. */
    private var lensFocalMm = 0f
    private var sensorWidthMm = 0f
    private var sensorHeightMm = 0f
    private var focalSent = false

    /** This exact phone: its own learned geometry and last reported lens. */
    private val device by lazy { DeviceProfile(prefs) }

    private val output = object : SafetyBrain.Output {
        override fun buzz(code: String, ttlMs: Int) {
            // No glasses connected means no buzzing at all. The app stays quiet
            // and normal until the wearer connects, as agreed.
            val glasses = GlassesService.get()
            if (glasses == null || !glasses.isConnected()) return
            glasses.safetyBuzz(code, ttlMs)
        }

        override fun say(text: String, urgent: Boolean) {
            if (inCall) return
            val glasses = GlassesService.get() ?: return
            if (!glasses.isConnected()) return
            glasses.safetySay(text, urgent)
        }

        override fun status(text: String) {
            statusListener?.invoke(text.removePrefix("Camera: "))
            GlassesService.get()?.safetyStatus(text)
            updateNotification(text)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The screen looks the service up through get(); without this line the
        // camera runs but the app never finds it and waits forever.
        inst = this
        prefs = Prefs(this)

        createChannel()

        // Android kills a foreground service that never went to the
        // foreground, and used to close the whole app here when the typed
        // start was refused on Android 14. A plain start is tried instead.
        if (!goForeground()) {
            Log.w(TAG, "The camera service was not allowed to run")
            stopSelf()
            return
        }

        // Each piece can fail on its own phone; one of them failing must never
        // take the whole app down while somebody is walking.
        try {
            brain = SafetyBrain(this, prefs, output)
            brain.watcher = { labels -> seenListener?.invoke(labels) }
            brain.marker = { marks -> marksListener?.invoke(marks) }
            brain.dictateListener = { text ->
                if (!inCall) {
                    val screen = dictateListener
                    if (screen != null) {
                        screen(text)
                    } else if (!prefs.getBool(Prefs.LISTEN_PAUSED, false)) {
                        // Said "stop": the description stays silent too.
                        GlassesService.get()?.speakNow(text)
                    }
                }
            }
            brain.start()
        } catch (e: Throwable) {
            Log.w(TAG, "The safety brain could not start", e)
        }

        try {
            startCamera()
        } catch (e: Throwable) {
            Log.w(TAG, "The camera could not start", e)
        }

        if (prefs.getBool(Prefs.TORCH, false)) {
            main.postDelayed({ setTorch(true) }, 2000L)
        }
        startAutoTorch()

        // A phone call is not a walk: the lens, the light and the voice all
        // wait until it is over.
        callWatcher = CallWatcher(this) { inCall -> onCallState(inCall) }.also { it.start() }
    }

    /** True while the phone is in a call: the road can wait. */
    @Volatile
    private var inCall = false
    private var callWatcher: CallWatcher? = null

    /**
     * Pauses on a call and picks everything up again afterwards.
     *
     * Releasing the camera during the call also saves the battery and leaves
     * the lens free for a video call.
     */
    private fun onCallState(nowInCall: Boolean) {
        if (inCall == nowInCall) return
        inCall = nowInCall
        GlassesService.phoneInCall = nowInCall

        if (nowInCall) {
            runCatching { provider?.unbindAll() }
            camera = null
            started.set(false)
            autoTorch?.stop()
            if (autoLit) {
                autoLit = false
                switchTorchOff()
            }
            updateNotification("Paused during the call")
            statusListener?.invoke("in a call — watching paused")
            return
        }

        statusListener?.invoke("call ended — watching again")
        updateNotification("Watching the road ahead")
        if (camera == null) {
            if (provider == null) runCatching { startCamera() } else bindSoon()
        }
        startAutoTorch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        inst = null
        callWatcher?.stop()
        callWatcher = null
        autoTorch?.stop()
        autoTorch = null
        // The LED must not outlive the camera: put it out before releasing it.
        autoLit = false
        switchTorch(false)
        runCatching { provider?.unbindAll() }
        provider = null
        runCatching { brain.stop() }
        cameraExecutor.shutdownNow()
        super.onDestroy()
    }

    // ---------------------------------------------------------
    //  Foreground
    // ---------------------------------------------------------
    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SafeStep camera",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "Shows that the SafeStep camera is watching the road."
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("SafeStep camera")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
    }

    /**
     * True once the service is really in the foreground.
     *
     * Three tries, from the most correct to the plainest. On Android 14 a
     * typed start can be refused when the phone is locked or another app is in
     * front; that used to close the app the moment the camera was opened.
     */
    private fun goForeground(): Boolean {
        val notification = buildNotification("Watching the road ahead")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                )
                return true
            } catch (e: Throwable) {
                Log.w(TAG, "startForeground with the camera type was refused", e)
            }
        }

        return try {
            startForeground(NOTIF_ID, notification)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "startForeground was refused", e)
            false
        }
    }

    private fun updateNotification(text: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text))
        }
    }

    // ---------------------------------------------------------
    //  Camera
    // ---------------------------------------------------------
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val cameraProvider = future.get()
                provider = cameraProvider

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setTargetResolution(Size(640, 480))
                    .build()

                imageAnalysis.setAnalyzer(cameraExecutor) { proxy ->
                    // A single bad frame must never stop the camera: every
                    // step in here used to be able to throw, and a throw on
                    // this thread closed the whole app. Only ordinary
                    // failures are swallowed here; an Error (out of memory,
                    // a missing native library) still has to show itself,
                    // because a black picture that claims to be watching is
                    // worse than a crash the wearer can report.
                    try {
                        val bitmap = toBitmap(proxy)
                        try {
                            if (bitmap != null && this::brain.isInitialized) {
                                // Real lens data turns the metres from a guess
                                // into a projection.
                                passLens(proxy.width, proxy.height)
                                brain.onFrame(bitmap)
                                // What the camera can see decides the torch.
                                sampleLuma(bitmap)
                            }
                        } finally {
                            bitmap?.recycle()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "A camera frame was dropped", e)
                    } finally {
                        runCatching { proxy.close() }
                    }
                }

                this@CameraSafetyService.analysis = imageAnalysis
                bindWhenScreenIsReady(0)
            } catch (e: Exception) {
                retryCamera()
                Log.w(TAG, "Camera could not start", e)
                statusListener?.invoke(
                    "could not start. Close other camera apps and open SafeStep again."
                )
                GlassesService.get()?.safetySay(
                    "The camera could not start. Close other camera apps and open SafeStep again.",
                    false
                )
                updateNotification("Camera could not start")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * Re-binds the camera so the screen can see the picture, or not.
     *
     * Returns true only when the camera really bound. If the picture cannot be
     * added, it falls back to watching the road without it, because the
     * warnings matter more than the small live view.
     */
    private fun bindUseCases(): Boolean {
        val provider = provider ?: return false
        val analysis = analysis ?: return false
        val surface = previewSurface
        val picture = preview ?: Preview.Builder().build().also { preview = it }

        try {
            provider.unbindAll()
            if (surface != null) {
                picture.setSurfaceProvider(surface)
                camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    picture,
                    analysis
                )
                previewBound = true
            } else {
                camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                previewBound = false
            }
            started.set(true)
            readLens()
            return true
        } catch (e: Throwable) {
            Log.w(TAG, "Could not add the live picture to the camera", e)
        }

        // Second try: watch the road with no picture at all.
        previewBound = false
        return try {
            preview?.setSurfaceProvider(null)
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                analysis
            )
            started.set(true)
            readLens()
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Could not bind the camera at all", e)
            started.set(false)
            camera = null
            false
        }
    }

    /**
     * The camera was busy — another app had it, or the phone was locked. Wait
     * a moment and try again a few times, then say plainly that it did not
     * work, instead of leaving a black rectangle and a closed app.
     */
    private fun retryCamera() {
        cameraTries++
        if (cameraTries > 4) {
            started.set(false)
            statusListener?.invoke(
                "could not start. Close other camera apps and open SafeStep again."
            )
            updateNotification("Camera could not start")
            return
        }
        statusListener?.invoke("starting the camera…")
        main.postDelayed({
            val ok = if (provider == null) {
                runCatching { startCamera() }
                false
            } else {
                runCatching { bindUseCases() }.getOrDefault(false)
            }
            if (ok) {
                cameraTries = 0
                statusListener?.invoke("watching the road")
                updateNotification("Watching the road ahead")
                restoreLights()
            } else if (provider != null) {
                retryCamera()
            }
        }, 1200L * cameraTries)
    }

    // ---------------------------------------------------------
    //  The lens
    // ---------------------------------------------------------
    /**
     * Reads the real lens from the camera hardware.
     *
     * Phones differ by nearly a factor of two in field of view, so assuming
     * one value is what made the same thing measure differently on two
     * phones. With the focal length and the sensor size, the pixels a thing
     * takes up can be turned into metres honestly.
     */
    private fun readLens() {
        val bound = camera ?: return
        try {
            val info = Camera2CameraInfo.from(bound.cameraInfo)
            val focal = info
                .getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.firstOrNull()
            val size = info.getCameraCharacteristic(
                CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
            )
            if (focal != null && size != null &&
                focal > 0f && size.width > 0f && size.height > 0f
            ) {
                lensFocalMm = focal
                sensorWidthMm = size.width
                sensorHeightMm = size.height
                Log.i(
                    TAG,
                    "Device: ${device.title} (${Build.MANUFACTURER} ${Build.MODEL}), " +
                        "camera ${info.cameraId}"
                )
                Log.i(TAG, "Lens: ${focal}mm on ${size.width} x ${size.height}mm")
            } else {
                Log.i(
                    TAG,
                    "Device: ${device.title} — the hardware did not report its lens"
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "The lens size was not readable", e)
        }
    }

    /**
     * Turns millimetres into pixels for the frames the brain receives.
     *
     * Turning the picture upright does not change the focal length in pixels,
     * so this one number serves both axes. When the sensor and the frame have
     * the same shape, the two readings agree exactly.
     */
    private fun passLens(width: Int, height: Int) {
        if (focalSent) return
        if (width <= 0 || height <= 0) return

        val shortSide = minOf(width, height).toFloat()
        val reported = if (lensFocalMm > 0f && sensorWidthMm > 0f && sensorHeightMm > 0f) {
            val frameAspect = width.toFloat() / height
            val sensorAspect = sensorWidthMm / sensorHeightMm
            // The picture is cut from the middle of the sensor. Whichever side
            // has the sensor's own shape is the side that spans the whole
            // sensor, and only that side gives the true focal length in
            // pixels:
            //   wider than the sensor  -> the height was cropped;
            //   taller than the sensor -> the width was cropped.
            if (frameAspect >= sensorAspect) {
                lensFocalMm * width / sensorWidthMm
            } else {
                lensFocalMm * height / sensorHeightMm
            }
        } else 0f

        // The hardware said nothing this run: use what this same model gave
        // before, scaled to the frame the brain is actually looking at.
        val remembered = device.focalPx
        val rememberedSide = device.focalShortSide
        val focal = when {
            reported > 1f -> reported
            remembered > 1f && rememberedSide > 1f -> remembered * shortSide / rememberedSide
            else -> 0f
        }
        if (focal <= 1f) return

        brain.setFocalPx(focal)
        focalSent = true
        if (reported > 1f) {
            device.focalPx = reported
            device.focalShortSide = shortSide
        }
        Log.i(TAG, "Focal length in the picture: ${focal}px on ${device.title}")
    }

    /** Called by the screen while its camera page is really on screen. */
    fun attachPreview(surfaceProvider: Preview.SurfaceProvider) {
        val changed = previewSurface !== surfaceProvider
        previewSurface = surfaceProvider
        // No camera yet: startCamera() will bind the picture with the analysis.
        if (provider == null) return
        // Already showing a picture on this very surface: nothing to do.
        if (previewBound && !changed) return
        bindSoon()
    }

    /** The screen went away: keep watching the road, drop the picture. */
    fun detachPreview() {
        if (previewSurface == null && !previewBound) return
        previewSurface = null
        if (!previewBound) return
        bindSoon()
    }

    /**
     * Waits a moment for the screen to hand over its picture surface.
     *
     * The screen that starts the camera needs one layout pass before its
     * picture can be shown. Binding without it and unbinding again to add it
     * is exactly what leaves the very first picture black.
     */
    private fun bindWhenScreenIsReady(tries: Int) {
        if (previewSurface == null && tries < 6) {
            main.postDelayed({ bindWhenScreenIsReady(tries + 1) }, 150L)
            return
        }
        if (bindUseCases()) {
            cameraTries = 0
            statusListener?.invoke("watching the road")
            updateNotification("Watching the road ahead")
            Log.i(TAG, "Camera bound, picture=$previewBound")
            restoreLights()
        } else {
            retryCamera()
        }
    }

    /**
     * One rebind at a time, after a short breath.
     *
     * Unbinding and binding again in the same instant is what leaves some
     * phones with a black rectangle.
     */
    private fun bindSoon() {
        if (bindPending) return
        bindPending = true
        main.postDelayed(
            {
                bindPending = false
                bindUseCases()
            },
            200L
        )
    }

    /** Turns one camera frame into an upright bitmap. */
    private fun toBitmap(proxy: ImageProxy): Bitmap? {
        return try {
            val plane = proxy.planes[0]
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val width = proxy.width
            val height = proxy.height

            val rowPadding = if (pixelStride > 0) rowStride - pixelStride * width else 0
            val paddedWidth = width + if (pixelStride > 0) rowPadding / pixelStride else 0

            val raw = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(plane.buffer)

            val cropped = if (paddedWidth > width) {
                Bitmap.createBitmap(raw, 0, 0, width, height)
            } else {
                raw
            }
            if (cropped !== raw) raw.recycle()

            val degrees = proxy.imageInfo.rotationDegrees.toFloat()
            if (degrees == 0f) {
                cropped
            } else {
                val matrix = Matrix().apply { postRotate(degrees) }
                val upright = Bitmap.createBitmap(
                    cropped, 0, 0, cropped.width, cropped.height, matrix, true
                )
                if (upright !== cropped) cropped.recycle()
                upright
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read a camera frame", e)
            null
        }
    }
}
