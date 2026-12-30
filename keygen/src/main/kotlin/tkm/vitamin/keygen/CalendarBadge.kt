package tkm.vitamin.keygen

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/**
 * The calendar of the "exact term" row: a filled circle of the accent gradient with a white calendar drawn in it.
 * Drawn rather than shipped as a bitmap, so it follows the accent colours and stays crisp at any size.
 */
class CalendarBadge(context: Context, private val start: Int, private val end: Int) : View(context) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        fill.shader = LinearGradient(0f, 0f, w, h, start, end, Shader.TileMode.CLAMP)
        canvas.drawCircle(w / 2f, h / 2f, minOf(w, h) / 2f, fill)

        ink.strokeWidth = h * 0.05f
        val body = RectF(w * 0.22f, h * 0.28f, w * 0.78f, h * 0.80f)
        canvas.drawRoundRect(body, h * 0.09f, h * 0.09f, ink)
        // The two rings above the sheet and the line that separates its header.
        canvas.drawLine(w * 0.38f, h * 0.20f, w * 0.38f, h * 0.32f, ink)
        canvas.drawLine(w * 0.62f, h * 0.20f, w * 0.62f, h * 0.32f, ink)
        canvas.drawLine(body.left + h * 0.05f, h * 0.44f, body.right - h * 0.05f, h * 0.44f, ink)

        ink.style = Paint.Style.FILL
        val radius = h * 0.042f
        for (row in floatArrayOf(h * 0.58f, h * 0.70f)) {
            for (column in floatArrayOf(w * 0.35f, w * 0.50f, w * 0.65f)) canvas.drawCircle(column, row, radius, ink)
        }
    }
}
