package com.safestep.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * The boxes on the live picture: violet far away, amber near, red close.
 *
 * Every box is one thing the phone found, drawn in colour only: no words and
 * no numbers on the picture. The box turns amber as the thing gets close and
 * red when it is very close, so the screen agrees with the buzz without ever
 * claiming a measurement it cannot make.
 *
 * The boxes arrive in picture coordinates (640 x 480, upright). The picture is
 * shown with fitCenter, so the whole frame is on screen, letterboxed, and the
 * same mapping is used here to line the boxes up with it.
 */
private const val HALO = 0x66000000

class DetectionOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var marks: List<SeenMark> = emptyList()
    private var imageWidth = 640
    private var imageHeight = 480

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.8f)
        strokeJoin = Paint.Join.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(5.5f)
        color = HALO
        strokeJoin = Paint.Join.ROUND
    }

    // Made once, not on every frame: parsing a colour string for every box on
    // every redraw is wasted work on a phone that has to last a whole day.
    private val dangerColour = Color.parseColor("#FFF04438")
    private val closeColour = Color.parseColor("#FFF5A524")
    private val farColour = Color.parseColor("#FFA78BFA")

    /** New boxes, or an empty list when nothing is in front of the camera. */
    fun update(newMarks: List<SeenMark>) {
        marks = newMarks
        val first = newMarks.firstOrNull()
        if (first != null && first.imageWidth > 0 && first.imageHeight > 0) {
            imageWidth = first.imageWidth
            imageHeight = first.imageHeight
        }
        invalidate()
    }

    fun clear() {
        if (marks.isEmpty()) return
        marks = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val marks = marks
        if (marks.isEmpty()) return

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // The same fit the camera picture uses (PreviewView fitCenter):
        // everything the camera sees is on screen, never cropped sideways.
        val scale = min(w / imageWidth, h / imageHeight)
        val dx = (w - imageWidth * scale) / 2f
        val dy = (h - imageHeight * scale) / 2f

        for (mark in marks) {
            var left = mark.left * scale + dx
            var top = mark.top * scale + dy
            var right = mark.right * scale + dx
            var bottom = mark.bottom * scale + dy

            // Keep small boxes readable and inside the card.
            if (right - left < dp(26f)) {
                val grow = (dp(26f) - (right - left)) / 2f
                left -= grow
                right += grow
            }
            if (bottom - top < dp(26f)) {
                val grow = (dp(26f) - (bottom - top)) / 2f
                top -= grow
                bottom += grow
            }
            left = left.coerceIn(0f, w)
            top = top.coerceIn(0f, h)
            right = right.coerceIn(0f, w)
            bottom = bottom.coerceIn(0f, h)
            if (right <= left || bottom <= top) continue

            val color = when (mark.level) {
                2 -> dangerColour      // danger close
                1 -> closeColour       // getting close
                else -> farColour      // far / safe
            }

            // A dark halo first, so a box still shows on a white wall.
            canvas.drawRoundRect(left, top, right, bottom, dp(9f), dp(9f), haloPaint)
            boxPaint.color = color
            canvas.drawRoundRect(left, top, right, bottom, dp(9f), dp(9f), boxPaint)

        }
    }
}
