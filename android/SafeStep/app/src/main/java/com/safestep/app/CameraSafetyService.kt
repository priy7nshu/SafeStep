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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    private val started = AtomicBoolean(false)

    /** The screen listens here to show what the camera sees. */
    var seenListener: ((List<String>) -> Unit)? = null

    /** The screen listens here to draw a box around each thing it sees. */
    var marksListener: ((List<SeenMark>) -> Unit)? = null

    /** The screen listens here for "Camera: …" messages, even with no glasses. */
    var statusListener: ((String) -> Unit)? = null

    /** True once the camera is really bound and sending pictures. */
    fun isReady(): Boolean = started.get()

    /** True when the on-phone object model loaded and can see things. */
    fun eyeReady(): Boolean = runCatching { brain.eyeReady() }.getOrDefault(false)

    private var previewSurface: Preview.SurfaceProvider? = null
    private var analysis: ImageAnalysis? = null
    private val main = Handler(Looper.getMainLooper())

    /** True when the current camera binding really includes the picture. */
    private var previewBound = false

    private val output = object : SafetyBrain.Output {
        override fun buzz(code: String, ttlMs: Int) {
            // No glasses connected means no buzzing at all. The app stays quiet
            // and normal until the wearer connects, as agreed.
            val glasses = GlassesService.get()
            if (glasses == null || !glasses.isConnected()) return
            glasses.safetyBuzz(code, ttlMs)
        }

        override fun say(text: String, urgent: Boolean) {
            val glasses = GlassesService.get() ?: return
            if (!glasses.isConnected()) return
            glasses.safetySay(text, urgent)
        }

        override fun status(text: String) {
            statusListener?.invoke(text.removePrefix("Camera: "))
            GlassesService.get()?.safetyStatus(text)
            updateNotification(text)
        }

        override fun phoneVibrate() {
            // Only while the glasses are connected, never on a disconnected phone.
            val glasses = GlassesService.get()
            if (glasses == null || !glasses.isConnected()) return
            PhoneAlert.alarm(this@CameraSafetyService)
        }

        /**
         * A real danger is in front of the wearer right now.
         *
         * When the vest is connected the motors do the buzzing, so the phone
         * stays still. When the vest is not connected the phone hums by
         * itself for as long as the danger lasts, so the warning is never
         * lost — and it stops the moment the danger is gone.
         */
        override fun phoneDanger(on: Boolean) {
            if (!prefs.getBool(Prefs.SAFESTEP_ON, true)) {
                PhoneAlert.stop(this@CameraSafetyService)
                return
            }
            val glasses = GlassesService.get()
            if (glasses != null && glasses.isConnected()) {
                PhoneAlert.stop(this@CameraSafetyService)
                return
            }
            if (on) PhoneAlert.hold(this@CameraSafetyService)
            else PhoneAlert.stop(this@CameraSafetyService)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The screen looks the service up through get(); without this line the
        // camera runs but the app never finds it and waits forever.
        inst = this
        prefs = Prefs(this)
        brain = SafetyBrain(this, prefs, output)

        createChannel()
        goForeground()
        brain.watcher = { labels -> seenListener?.invoke(labels) }
        brain.marker = { marks -> marksListener?.invoke(marks) }
        brain.start()
        startCamera()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        inst = null
        // Never leave the phone humming after the camera stops.
        PhoneAlert.stop(this)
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

    private fun goForeground() {
        val notification = buildNotification("Watching the road ahead")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground with the camera type failed", e)
            runCatching { startForeground(NOTIF_ID, notification) }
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
                    val bitmap = toBitmap(proxy)
                    proxy.close()
                    if (bitmap != null) {
                        brain.onFrame(bitmap)
                        bitmap.recycle()
                    }
                }

                this@CameraSafetyService.analysis = imageAnalysis
                val bound = bindUseCases()
                if (bound) {
                    statusListener?.invoke("watching the road")
                    updateNotification("Watching the road ahead")
                    Log.i(TAG, "Camera bound, picture=$previewBound")
                } else {
                    statusListener?.invoke(
                        "could not open the camera. Close other camera apps and open SafeStep again."
                    )
                    updateNotification("Camera could not start")
                }
            } catch (e: Exception) {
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

        try {
            provider.unbindAll()
            if (surface != null) {
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(surface)
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                previewBound = true
            } else {
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                previewBound = false
            }
            started.set(true)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Could not add the live picture to the camera", e)
        }

        // Second try: watch the road with no picture at all.
        previewBound = false
        return try {
            provider.unbindAll()
            provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                analysis
            )
            started.set(true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not bind the camera at all", e)
            started.set(false)
            false
        }
    }

    /** Called by the screen while it is visible. */
    fun attachPreview(surfaceProvider: Preview.SurfaceProvider) {
        previewSurface = surfaceProvider
        // No camera yet: startCamera() will bind the picture with the analysis.
        if (provider == null) return
        // Already showing a picture: nothing to do.
        if (previewBound) return
        // Unbinding and binding again in the same instant is what leaves some
        // phones with a black rectangle. A short breath in between fixes it.
        main.postDelayed({ bindUseCases() }, 150L)
    }

    /** The screen went away: keep watching the road, drop the picture. */
    fun detachPreview() {
        previewSurface = null
        if (!previewBound) return
        main.postDelayed({ bindUseCases() }, 150L)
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
