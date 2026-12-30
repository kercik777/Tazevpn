/*
 * Copyright © 2026 Vitamin VPN
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package tkm.vitamin.vpn.activation

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The hint of the activation screen, drawn over it: a spotlight on the copy button, rings that pulse out of it and a
 * cartoon hand that bounces at it under a bubble that says what to do with the code. A tap anywhere puts it away, and
 * a tap on the highlighted button copies the code on the way out, so the hint costs no extra move.
 *
 * Everything is drawn on one canvas with one animator, so there are no views to lay out and nothing to inflate.
 */
class ActivationHintView(
    context: Context,
    private val anchor: View,
    private val title: String,
    private val body: String,
) : View(context) {

    private val accent = 0xFF7C6BF2.toInt()
    private val accentEnd = 0xFF4FACFE.toInt()

    private val veil = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hand = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(236, 255, 255, 255)
        typeface = Typeface.DEFAULT
    }
    private val tail = Path()

    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1900
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        isClickable = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    /** The centre of the highlighted button, in this view's own coordinates. */
    private fun anchorCentre(): Pair<Float, Float>? {
        if (anchor.width == 0 || anchor.height == 0) return null
        val from = IntArray(2)
        val to = IntArray(2)
        anchor.getLocationInWindow(from)
        getLocationInWindow(to)
        val x = from[0] - to[0] + anchor.width / 2f
        val y = from[1] - to[1] + anchor.height / 2f
        if (x <= 0f || y <= 0f) return null
        return x to y
    }

    override fun onDraw(canvas: Canvas) {
        val centre = anchorCentre() ?: return
        val cx = centre.first
        val cy = centre.second
        val base = anchor.width / 2f + dp(7)

        drawVeil(canvas, cx, cy, base)
        drawRings(canvas, cx, cy, base)
        val handY = cy + base + dp(30)
        drawHand(canvas, cx, handY)
        drawBubble(canvas, cx, handY + dp(14))
    }

    /** The screen dims, but not above the button: the veil has a hole there. */
    private fun drawVeil(canvas: Canvas, cx: Float, cy: Float, base: Float) {
        veil.shader = RadialGradient(
            cx,
            cy,
            base + dp(110),
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, 0xB8000000.toInt()),
            floatArrayOf(0f, 0.40f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), veil)
    }

    /** Two rings that grow out of the button and fade, one behind the other. */
    private fun drawRings(canvas: Canvas, cx: Float, cy: Float, base: Float) {
        glow.color = ColorUtils.setAlphaComponent(accent, 46)
        canvas.drawCircle(cx, cy, base, glow)

        ring.strokeWidth = dp(3).toFloat()
        for (offset in 0..1) {
            val moment = (phase + offset * 0.5f) % 1f
            val alpha = ((1f - moment) * 210f).toInt().coerceIn(0, 255)
            ring.color = ColorUtils.setAlphaComponent(accent, alpha)
            canvas.drawCircle(cx, cy, base + dp(34) * moment, ring)
        }
    }

    /** The cartoon finger: it bounces at the button and leans towards it. */
    private fun drawHand(canvas: Canvas, cx: Float, baseline: Float) {
        val bounce = sin(phase * 2.0 * PI).toFloat() * 0.5f + 0.5f
        hand.textSize = dp(34).toFloat()
        canvas.save()
        canvas.translate(cx + dp(2), baseline - dp(12) * bounce)
        canvas.rotate(-14f)
        canvas.drawText("👆", 0f, 0f, hand)
        canvas.restore()
    }

    /** The bubble under the hand: the two lines that say what to do with the code. */
    private fun drawBubble(canvas: Canvas, cx: Float, top: Float) {
        val bubbleWidth = min(width - dp(32), dp(330))
        if (bubbleWidth <= dp(120)) return
        val padH = dp(17)
        val padV = dp(14)
        val inner = bubbleWidth - padH * 2

        titlePaint.textSize = dp(15).toFloat()
        bodyPaint.textSize = dp(13).toFloat()
        val titleLines = wrap(title, titlePaint, inner)
        val bodyLines = wrap(body, bodyPaint, inner)
        val titleLine = lineHeight(titlePaint)
        val bodyLine = lineHeight(bodyPaint)
        val height = padV * 2 + titleLines.size * titleLine + dp(5) + bodyLines.size * bodyLine

        var left = cx - bubbleWidth / 2f
        left = left.coerceIn(dp(16).toFloat(), (width - bubbleWidth - dp(16)).toFloat())
        val right = left + bubbleWidth
        // Below the hand when it fits, lifted above it on a short screen; the tail follows whichever side it landed.
        val wanted = top + height
        val boxTop = if (wanted <= this.height - dp(16)) top else (top - dp(16) - height).coerceAtLeast(dp(16).toFloat())

        val tailX = cx.coerceIn(left + dp(26), right - dp(26))
        val tailUp = boxTop > top - dp(4)
        tail.reset()
        if (tailUp) {
            tail.moveTo(tailX - dp(9), boxTop)
            tail.lineTo(tailX + dp(9), boxTop)
            tail.lineTo(tailX, boxTop - dp(15))
        } else {
            tail.moveTo(tailX - dp(9), boxTop + height)
            tail.lineTo(tailX + dp(9), boxTop + height)
            tail.lineTo(tailX, boxTop + height + dp(15))
        }
        tail.close()
        bubble.shader = null
        bubble.color = accentEnd
        canvas.drawPath(tail, bubble)

        bubble.shader = LinearGradient(
            left, boxTop, right, boxTop + height,
            intArrayOf(accent, accentEnd),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(left, boxTop, right, boxTop + height, dp(20).toFloat(), dp(20).toFloat(), bubble)
        bubble.shader = null

        var baseline = boxTop + padV - titlePaint.fontMetrics.ascent
        for (line in titleLines) {
            canvas.drawText(line, left + padH, baseline, titlePaint)
            baseline += titleLine
        }
        baseline += dp(5) - bodyPaint.fontMetrics.ascent
        for (line in bodyLines) {
            canvas.drawText(line, left + padH, baseline, bodyPaint)
            baseline += bodyLine
        }
    }

    private fun lineHeight(paint: Paint): Float {
        val metrics = paint.fontMetrics
        return metrics.descent - metrics.ascent + dp(2)
    }

    /** Greedy wrap by measured width: the strings come from resources and differ in every language. */
    private fun wrap(text: String, paint: Paint, maxWidth: Int): List<String> {
        val lines = ArrayList<String>()
        for (paragraph in text.split('\n')) {
            var line = StringBuilder()
            for (word in paragraph.split(' ')) {
                if (word.isEmpty()) continue
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (paint.measureText(candidate) <= maxWidth || line.isEmpty()) {
                    line = StringBuilder(candidate)
                } else {
                    lines.add(line.toString())
                    line = StringBuilder(word)
                }
            }
            if (line.isNotEmpty()) lines.add(line.toString())
        }
        return lines
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // The first touch closes the hint, so a screen it covers is never blocked for longer than that one tap.
        if (event.action == MotionEvent.ACTION_DOWN) {
            val onAnchor = insideAnchor(event.x, event.y)
            dismiss()
            if (onAnchor) anchor.performClick()
        }
        return true
    }

    /** A tap on the highlighted button copies the code on the way out, so the hint costs no extra move. */
    private fun insideAnchor(x: Float, y: Float): Boolean {
        val from = IntArray(2)
        val to = IntArray(2)
        anchor.getLocationInWindow(from)
        getLocationInWindow(to)
        val left = (from[0] - to[0]).toFloat() - dp(16)
        val top = (from[1] - to[1]).toFloat() - dp(16)
        return x >= left && y >= top && x <= left + anchor.width + dp(32) &&
            y <= top + anchor.height + dp(32)
    }

    fun dismiss() {
        if (parent == null) return
        animate().cancel()
        (parent as? ViewGroup)?.removeView(this)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {

        /** Seconds the hint stays before it puts itself away. */
        private const val LIFETIME_MS = 12_000L

        /** Draws the hint over [root], pointing at [anchor]; it closes on a tap or by itself. */
        @JvmStatic
        fun show(root: ViewGroup, anchor: View, title: String, body: String) {
            for (index in 0 until root.childCount) {
                if (root.getChildAt(index) is ActivationHintView) return
            }
            val hint = ActivationHintView(root.context, anchor, title, body)
            hint.alpha = 0f
            root.addView(hint, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            hint.animate().alpha(1f).setDuration(260).start()
            hint.postDelayed({ hint.dismiss() }, LIFETIME_MS)
        }
    }
}
