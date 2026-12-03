package com.safestep.app

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.task.vision.detector.ObjectDetector

/**
 * The on-phone eye.
 *
 * A small object detector that runs entirely on the phone with no internet.
 * It knows 80 everyday things (people, cars, bikes, buses, dogs, cats, ...),
 * which is enough to warn about traffic and animals even in a dead zone.
 *
 * It cannot see potholes, walls or traffic light colours: that is the job of
 * the Google AI part (CloudEye).
 */
class ObstacleDetector(private val context: Context) {

    /** One thing the phone thinks it saw, in picture coordinates. */
    data class Seen(
        val label: String,
        val score: Float,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val width: Int,
        val height: Int,
        /**
         * A distance worked out somewhere else (a wall the phone cannot
         * measure, or the internet eye). Null when the metres must come from
         * the size of the box.
         */
        val fixedDistanceM: Float? = null
    )

    private var detector: ObjectDetector? = null

    /** Returns true when the model is ready. Called once, at startup. */
    fun load(): Boolean {
        if (detector != null) return true
        return try {
            val options = ObjectDetector.ObjectDetectorOptions.builder()
                .setMaxResults(20)
                // A shade more sensitive than before: a chair across a room
                // was being missed, and the warning rules still need a real
                // distance before anything buzzes.
                .setScoreThreshold(0.30f)
                .build()

            // The model lives in assets/efficientdet_lite0.tflite
            detector = ObjectDetector.createFromFileAndOptions(context, MODEL, options)
            Log.i(TAG, "Phone model loaded")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not load the phone model", e)
            false
        }
    }

    fun detect(bitmap: Bitmap): List<Seen> {
        val engine = detector ?: return emptyList()
        return try {
            val image = TensorImage.fromBitmap(bitmap)
            val found = ArrayList<Seen>()
            for (one in engine.detect(image)) {
                val box = one.boundingBox ?: continue
                val best = one.categories.firstOrNull() ?: continue
                found.add(
                    Seen(
                        label = best.label ?: "",
                        score = best.score,
                        left = box.left.toInt(),
                        top = box.top.toInt(),
                        right = box.right.toInt(),
                        bottom = box.bottom.toInt(),
                        width = bitmap.width,
                        height = bitmap.height
                    )
                )
            }
            found
        } catch (e: Exception) {
            Log.w(TAG, "Detection failed", e)
            emptyList()
        }
    }

    fun close() {
        runCatching { detector?.close() }
        detector = null
    }

    companion object {
        private const val TAG = "SafeStepEye"
        const val MODEL = "efficientdet_lite0.tflite"
    }
}
