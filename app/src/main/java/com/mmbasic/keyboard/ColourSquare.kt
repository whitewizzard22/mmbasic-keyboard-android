package com.mmbasic.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View

/**
 * The colour box's two controls (3.14). SQUARE: colour (hue) left to right, paler (less saturated) downwards,
 * always drawn at full brightness like Microsoft Paint (3.20), so it never goes dark.
 * BRIGHTNESS: a tall slider from the colour at full brightness at the top to black at the bottom.
 * Dragging calls onPick with (hue, saturation) for the square, or (0, brightness) for the slider.
 */
class ColourSquare(context: Context, private val mode: Int) : View(context) {
    companion object {
        const val SQUARE = 0
        const val BRIGHTNESS = 1
        private val HUES = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
    }

    var onPick: ((Float, Float) -> Unit)? = null
    private var hue = 0f
    private var sat = 1f
    private var bri = 1f

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clip = Path()
    private val rect = RectF()

    init {
        contentDescription = if (mode == SQUARE) "Colour" else "Brightness"
    }

    fun setHsv(h: Float, s: Float, v: Float) {
        hue = h; sat = s; bri = v
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        clip.reset()
        clip.addRoundRect(rect, dp(10f), dp(10f), Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        if (mode == SQUARE) {
            fill.shader = LinearGradient(0f, 0f, w, 0f, HUES, null, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, fill)
            fill.shader = LinearGradient(0f, 0f, 0f, h, 0x00FFFFFF, 0xFFFFFFFF.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(rect, fill)
            fill.shader = null
        } else {
            val full = Color.HSVToColor(floatArrayOf(hue, sat, 1f))
            fill.shader = LinearGradient(0f, 0f, 0f, h, full, Color.BLACK, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, fill)
            fill.shader = null
        }
        canvas.restore()
        // a thin grey edge, so the square and the slider stand out on a white or a black background (3.23)
        ring.strokeWidth = dp(1.5f); ring.color = 0xFF8A939E.toInt()
        rect.set(0f, 0f, w, h)
        rect.inset(dp(0.75f), dp(0.75f))
        canvas.drawRoundRect(rect, dp(10f), dp(10f), ring)

        if (mode == SQUARE) {
            // a round marker showing the colour, with a white ring and a thin dark edge
            val x = hue / 360f * w
            val y = (1f - sat) * h
            val r = dp(11f)
            fill.color = Color.HSVToColor(floatArrayOf(hue, sat, 1f))   // the square's own colour at that point
            canvas.drawCircle(x, y, r, fill)
            ring.strokeWidth = dp(3f); ring.color = Color.WHITE
            canvas.drawCircle(x, y, r - dp(1.5f), ring)
            ring.strokeWidth = dp(1f); ring.color = 0x99000000.toInt()
            canvas.drawCircle(x, y, r + dp(0.5f), ring)
        } else {
            // a bar across the slider at the brightness
            val y = (1f - bri) * h
            val half = dp(6f)
            rect.set(dp(1f), y - half, w - dp(1f), y + half)
            ring.strokeWidth = dp(3f); ring.color = Color.WHITE
            canvas.drawRoundRect(rect, half, half, ring)
            ring.strokeWidth = dp(1f); ring.color = 0x99000000.toInt()
            rect.inset(-dp(2f), -dp(2f))
            canvas.drawRoundRect(rect, half + dp(2f), half + dp(2f), ring)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val fx = (e.x / width).coerceIn(0f, 1f)
                val fy = (e.y / height).coerceIn(0f, 1f)
                if (mode == SQUARE) {
                    hue = fx * 359.9f; sat = 1f - fy
                    onPick?.invoke(hue, sat)
                } else {
                    bri = 1f - fy
                    onPick?.invoke(0f, bri)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
