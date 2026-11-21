package io.simplytv.osd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Programme progress drawn as a line, a thick bar or segments (or not at all). */
class OsdBar @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var mode = Bar.THICK
        set(v) { field = v; requestLayout(); invalidate() }
    var color = 0xfff69b74.toInt()
        set(v) { field = v; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val d = resources.displayMetrics.density

    private fun barHeight() = when (mode) {
        Bar.LINE -> 2 * d
        Bar.THICK -> 5 * d
        Bar.SEGMENTS -> 6 * d
        Bar.HIDDEN -> 0f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), (barHeight() + 0.5f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (mode == Bar.HIDDEN) return
        val w = width.toFloat()
        val h = barHeight()
        if (mode == Bar.SEGMENTS) {
            val n = 25
            val gap = 2.5f * d
            val seg = (w - gap * (n - 1)) / n
            val lit = (fraction * n + 0.5f).toInt()
            for (i in 0 until n) {
                paint.color = if (i < lit) color else 0x29ffffff
                val x = i * (seg + gap)
                canvas.drawRect(x, 0f, x + seg, h, paint)
            }
            return
        }
        val r = h / 2
        paint.color = 0x33ffffff
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.color = color
        rect.set(0f, 0f, w * fraction, h)
        canvas.drawRoundRect(rect, r, r, paint)
    }
}

/** Progress as a ring around the channel number (Capsule style). */
class OsdRing @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var mode = Bar.THICK
        set(v) { field = v; invalidate() }
    var color = 0xfff69b74.toInt()
        set(v) { field = v; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        if (mode == Bar.HIDDEN) return
        val stroke = (if (mode == Bar.LINE) 2f else 3.5f) * d
        val inset = stroke / 2 + d
        rect.set(inset, inset, width - inset, height - inset)
        paint.strokeWidth = stroke
        paint.strokeCap = if (mode == Bar.SEGMENTS) Paint.Cap.BUTT else Paint.Cap.ROUND
        paint.color = 0x24ffffff
        canvas.drawArc(rect, 0f, 360f, false, paint)
        paint.color = color
        if (mode == Bar.SEGMENTS) {
            val n = 24
            val lit = (fraction * n + 0.5f).toInt()
            for (i in 0 until lit) canvas.drawArc(rect, -90f + i * 15f + 2f, 11f, false, paint)
        } else {
            canvas.drawArc(rect, -90f, 360f * fraction, false, paint)
        }
    }
}
