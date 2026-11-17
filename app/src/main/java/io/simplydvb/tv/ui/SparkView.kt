package io.simplydvb.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Tiny line chart for the tuner card. Each series has its own colour and scale
 * (`max` > 0: fixed 0..max, `max` = 0: scaled to the largest visible value).
 * By default: SNR (0–35 dB) and signal (0–100 %).
 */
class SparkView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private class Series(val paint: Paint, val max: Float, val fill: Boolean) {
        val v = ArrayList<Float>()
    }

    private val keep = 90
    private var series = listOf(
        Series(stroke("#7aa7ff", 3f), 35f, false),
        Series(stroke("#bdd293", 2f).apply { alpha = 170 }, 100f, false),
    )
    private val pGrid = Paint().apply { color = Color.parseColor("#22ffffff"); strokeWidth = 1f }

    private fun stroke(c: String, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(c)
        strokeWidth = w
        style = Paint.Style.STROKE
    }

    /** Replaces the series: (colour, max, filled area). */
    fun setup(vararg s: Triple<String, Float, Boolean>) {
        series = s.mapIndexed { i, (c, m, f) -> Series(stroke(c, if (i == 0) 2.5f else 1.8f), m, f) }
        invalidate()
    }

    fun clear() {
        series.forEach { it.v.clear() }
        invalidate()
    }

    /** One value per series (null draws 0). */
    fun push(vararg values: Float?) {
        series.forEachIndexed { i, s ->
            s.v.add(values.getOrNull(i) ?: 0f)
            while (s.v.size > keep) s.v.removeAt(0)
        }
        invalidate()
    }

    /** Compatibility: SNR (dB) and signal (%). */
    fun add(snrDb: Float?, signalPct: Float?) = push(snrDb, signalPct)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 1..3) c.drawLine(0f, h * i / 4, w, h * i / 4, pGrid)
        for (s in series.asReversed()) line(c, s, w, h)
    }

    private fun line(c: Canvas, s: Series, w: Float, h: Float) {
        val v = s.v
        if (v.size < 2) return
        val top = if (s.max > 0) s.max else (v.maxOrNull() ?: 0f).coerceAtLeast(1e-6f) * 1.15f
        val step = w / (keep - 1)
        val x0 = w - (v.size - 1) * step
        val path = Path()
        v.forEachIndexed { i, y ->
            val px = x0 + i * step
            val py = h - 2 - (y / top).coerceIn(0f, 1f) * (h - 4)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        if (s.fill) {
            val area = Path(path)
            area.lineTo(w, h)
            area.lineTo(x0, h)
            area.close()
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.paint.color; alpha = 45; style = Paint.Style.FILL }
            c.drawPath(area, p)
        }
        c.drawPath(path, s.paint)
    }
}
