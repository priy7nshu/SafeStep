package com.safestep.app

import android.os.Build
import java.util.Locale

/**
 * The phone SafeStep is running on, and what has been learned about its camera.
 *
 * A distance from one lens is only as good as two numbers: the focal length in
 * picture pixels, and how high the camera is carried above the ground.
 *
 * The first now comes from the hardware itself — every make and model has its
 * own lens and sensor, and guessing one value for all phones was what made the
 * same chair measure differently on two of them. The second cannot be read from
 * any sensor, so it is measured while walking from the things SafeStep already
 * knows the height of, and then kept **for this exact phone only**, so a Redmi
 * and a Pixel never borrow each other's geometry.
 */
class DeviceProfile(private val prefs: Prefs) {

    val manufacturer: String =
        Build.MANUFACTURER?.trim().orEmpty().ifBlank { "unknown" }

    val model: String = Build.MODEL?.trim().orEmpty().ifBlank { "phone" }

    /** A safe SharedPreferences key for this exact manufacturer and model. */
    val key: String = (manufacturer + " " + model)
        .lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .ifBlank { "phone" }

    /** "Samsung SM-A125F", for the log and for a helper. */
    val title: String =
        manufacturer.replaceFirstChar { it.uppercase() } + " " + model

    /** How high this phone's camera is carried above the road, in metres. */
    var cameraHeight: Float
        get() = prefs.getFloat(HEIGHT + key, DEFAULT_CAMERA_HEIGHT)
        set(value) = prefs.setFloat(HEIGHT + key, value.coerceIn(MIN_HEIGHT, MAX_HEIGHT))

    /**
     * The focal length in picture pixels this exact model gave last time, and
     * the picture side it was measured against.
     *
     * A phone that will not report its lens on a later run can still use its
     * own earlier answer — scaled to the frame — instead of a guess.
     */
    var focalPx: Float
        get() = prefs.getFloat(FOCAL + key, 0f)
        set(value) {
            if (value > 1f) prefs.setFloat(FOCAL + key, value)
        }

    var focalShortSide: Float
        get() = prefs.getFloat(FOCAL_SIDE + key, 0f)
        set(value) {
            if (value > 1f) prefs.setFloat(FOCAL_SIDE + key, value)
        }

    companion object {
        /** A phone carried in a chest pocket sits about this high. */
        const val DEFAULT_CAMERA_HEIGHT = 1.30f

        /** Nobody holds a camera above their own eyes or below their knees. */
        const val MIN_HEIGHT = 0.70f
        const val MAX_HEIGHT = 1.90f

        private const val HEIGHT = "cam_height_"
        private const val FOCAL = "cam_focal_"
        private const val FOCAL_SIDE = "cam_focal_side_"
    }
}
