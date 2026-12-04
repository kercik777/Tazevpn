package tkm.vitamin.keygen

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/**
 * The time left of a key as a rounded bar, the one the app draws on its own card: a soft track and a gradient fill.
 * A key about to end keeps a round dot at the start of the bar rather than a sliver.
 */
class TimeLeftBar(context: Context) : View(context) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private var fraction = 0f
    private var startColor = 0xFF7C6BF2.toInt()
    private var endColor = 0xFF4FACFE.toInt()

    /** The colour of the empty part of the bar. */
    var trackColor: Int = 0x1A808080
        set(value) {
            field = value
            invalidate()
        }

    /** The colours of the fill, from its start to its end. */
    fun setColors(start: Int, end: Int) {
        if (startColor == start && endColor == end) return
        startColor = start
        endColor = end
        invalidate()
    }

    /** [value] in 0..1. */
    fun setProgress(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (fraction == next) return
        fraction = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        if (width <= 0f || height <= 0f) return
        val radius = height / 2f
        track.color = trackColor
        box.set(0f, 0f, width, height)
        canvas.drawRoundRect(box, radius, radius, track)
        if (fraction <= 0f) return
        box.set(0f, 0f, (width * fraction).coerceAtLeast(height), height)
        fill.shader = LinearGradient(0f, 0f, width, 0f, startColor, endColor, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, radius, radius, fill)
    }
}
