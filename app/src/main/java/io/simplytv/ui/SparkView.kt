package io.simplytv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Tiny time-based line chart for the tuner card: points carry their own time (unix seconds)
 * and the chart shows the last [window] seconds, so history loaded from the server and
 * points added live line up, and sparse or missing samples stay where they belong in time.
 * Each series has its own colour and scale (`max` > 0: fixed 0..max, `max` = 0: scaled to
 * the largest visible value). By default: SNR (0–35 dB) and signal (0–100 %).
 */
class SparkView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private class Series(val paint: Paint, val max: Float, val fill: Boolean)

    private class Point(val t: Long, val v: FloatArray)

    /** Visible time range, seconds. */
    var window = 180L

    /** A gap longer than this (seconds) breaks the line. */
    var maxGap = 15L

    private val points = ArrayList<Point>()
    private fun defaultSignalSeries() = listOf(
        Series(stroke("#7aa7ff", 3f), 35f, false),
        Series(stroke("#bdd293", 2f).apply { alpha = 170 }, 100f, false),
    )
    private var series = defaultSignalSeries()
    private val pGrid = Paint().apply { color = Color.parseColor("#22ffffff"); strokeWidth = 1f }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun stroke(c: String, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(c)
        strokeWidth = w
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    /** Replaces the series: (colour, max, filled area). */
    fun setup(vararg s: Triple<String, Float, Boolean>) {
        series = s.mapIndexed { i, (c, m, f) -> Series(stroke(c, if (i == 0) 2.5f else 1.8f), m, f) }
        invalidate()
    }

    /** Restore the exact original SNR/signal paint widths and translucency. */
    fun restoreSignalDefaults() {
        series = defaultSignalSeries()
        invalidate()
    }

    fun clear() {
        points.clear()
        invalidate()
    }

    /** Newest point's time, or 0. */
    fun lastTime(): Long = points.lastOrNull()?.t ?: 0

    /** Adds a point at unix time `t` (seconds); one value per series, null draws 0. */
    fun add(t: Long, vararg values: Float?) {
        if (points.isNotEmpty() && t <= points.last().t) {
            if (t == points.last().t) return
            // out of order (history after live points): insert in place
            val i = points.indexOfFirst { it.t >= t }
            if (i >= 0 && points[i].t == t) return
            points.add(if (i < 0) points.size else i, Point(t, FloatArray(series.size) { values.getOrNull(it) ?: 0f }))
        } else {
            points.add(Point(t, FloatArray(series.size) { values.getOrNull(it) ?: 0f }))
        }
        val cut = points.last().t - window - maxGap
        while (points.isNotEmpty() && points.first().t < cut) points.removeAt(0)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 1..3) c.drawLine(0f, h * i / 4, w, h * i / 4, pGrid)
        if (points.size < 2) return
        val now = System.currentTimeMillis() / 1000
        val end = maxOf(now, points.last().t)
        for (si in series.indices.reversed()) line(c, si, w, h, end)
    }

    private fun line(c: Canvas, si: Int, w: Float, h: Float, end: Long) {
        val s = series[si]
        val from = end - window
        val visible = points.filter { it.t >= from - maxGap }
        if (visible.size < 2) return
        val top = if (s.max > 0) s.max else (visible.maxOfOrNull { it.v[si] } ?: 0f).coerceAtLeast(1e-6f) * 1.15f
        fun x(t: Long) = w - (end - t).toFloat() / window * w
        fun y(v: Float) = h - 2 - (v / top).coerceIn(0f, 1f) * (h - 4)
        val path = Path()
        val area = Path()
        var open = false
        var startX = 0f
        var lastX = 0f
        var prevT = 0L
        for (p in visible) {
            val px = x(p.t)
            val py = y(p.v[si])
            if (!open || p.t - prevT > maxGap) {
                if (open && s.fill) closeArea(area, lastX, startX, h)
                path.moveTo(px, py)
                if (s.fill) area.moveTo(px, py)
                startX = px
                open = true
            } else {
                path.lineTo(px, py)
                if (s.fill) area.lineTo(px, py)
            }
            lastX = px
            prevT = p.t
        }
        if (s.fill) {
            closeArea(area, lastX, startX, h)
            pFill.color = s.paint.color
            pFill.alpha = 45
            c.save()
            c.clipRect(0f, 0f, w, h)
            c.drawPath(area, pFill)
            c.restore()
        }
        c.save()
        c.clipRect(0f, 0f, w, h)
        c.drawPath(path, s.paint)
        c.restore()
    }

    private fun closeArea(area: Path, lastX: Float, startX: Float, h: Float) {
        area.lineTo(lastX, h)
        area.lineTo(startX, h)
        area.close()
    }
}
