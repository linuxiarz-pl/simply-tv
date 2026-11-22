package io.simplytv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import io.simplytv.R
import io.simplytv.tif.HChannel
import io.simplytv.tif.HEvent
import java.text.DateFormat
import java.util.Date

/**
 * Full-screen programme grid (channels down, time across) like the simply-dvb web panel:
 * details of the highlighted programme on top, a "now" line, recordings marked.
 * D-pad: up/down channel, left/right programme, CH+/CH- a page, OK opens the programme.
 */
class EpgGridView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    interface Listener {
        fun onEvent(ch: HChannel, e: HEvent)
        fun onChannel(ch: HChannel)
        fun onRecord(e: HEvent) {}
    }

    var listener: Listener? = null
    var isScheduled: (HEvent) -> Boolean = { false }
    var hint: String = ""

    private var channels: List<HChannel> = emptyList()
    private var events: Map<Long, List<HEvent>> = emptyMap()
    private var row = 0
    private var firstRow = 0
    private var focusTime = 0L
    private var winStart = 0L
    private val span = 150 * 60L // visible time range: 2.5 h

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val cText = ctx.getColor(R.color.text)
    private val cMuted = ctx.getColor(R.color.muted)
    private val cAccent = Look.color(ctx)
    private val cRed = ctx.getColor(R.color.red)
    private val cLine = ctx.getColor(R.color.line)

    private val pBg = Paint().apply { color = Color.parseColor("#f2060807") }
    private val pRowAlt = Paint().apply { color = Color.parseColor("#0affffff") }
    private val pCell = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1c221f") }
    private val pCellNow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#26302b") }
    private val pFocus = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cAccent }
    private val pLine = Paint().apply { color = cLine; strokeWidth = dp(1f) }
    private val pNow = Paint().apply { color = cRed; strokeWidth = dp(2f) }
    private val pDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cRed }
    private val tTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cText; textSize = sp(22f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val tInfo = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cMuted; textSize = sp(13f) }
    private val tDesc = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#c3cac5"); textSize = sp(13f) }
    private val tCell = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cText; textSize = sp(13f) }
    private val tCellSub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cMuted; textSize = sp(11f) }
    private val tNum = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cAccent; textSize = sp(13f); typeface = Typeface.MONOSPACE }
    private val tTime = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cMuted; textSize = sp(12f); typeface = Typeface.MONOSPACE }
    private val tClock = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cText; textSize = sp(20f); typeface = Typeface.MONOSPACE; textAlign = Paint.Align.RIGHT }
    private val tHint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = cMuted; textSize = sp(11f); textAlign = Paint.Align.RIGHT }

    private val padX get() = dp(32f)
    private val headH get() = dp(150f)
    private val barH get() = dp(26f)
    private val rowH get() = dp(44f)
    private val nameW get() = dp(200f)
    private val gridTop get() = headH + barH
    private val visibleRows get() = ((height - gridTop - dp(12f)) / rowH).toInt().coerceAtLeast(1)

    private val fmtTime = DateFormat.getTimeInstance(DateFormat.SHORT)
    private val fmtDay = DateFormat.getDateInstance(DateFormat.FULL)
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 30_000)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private fun now() = System.currentTimeMillis() / 1000
    private fun floor30(t: Long) = t - Math.floorMod(t, 1800L)

    fun setData(channels: List<HChannel>, events: Map<Long, List<HEvent>>, focusChannel: Int) {
        this.channels = channels
        this.events = events
        row = focusChannel.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        focusTime = now()
        winStart = floor30(focusTime)
        firstRow = 0
        post { ensureRowVisible(center = true) }
        invalidate()
    }

    /** Fresh guide data (periodic refresh): keeps the focused channel and time. */
    fun updateEvents(events: Map<Long, List<HEvent>>) {
        this.events = events
        invalidate()
    }

    /** Recordings changed: just redraw. */
    fun refresh() = invalidate()

    fun focusedChannel(): HChannel? = channels.getOrNull(row)
    fun focusedEvent(): HEvent? = channels.getOrNull(row)?.let { eventAt(it, focusTime) }

    private fun list(ch: HChannel) = events[ch.id].orEmpty()

    /** Programme on `ch` at `t`, else the next one after, else the last one before. */
    private fun eventAt(ch: HChannel, t: Long): HEvent? {
        val l = list(ch)
        return l.firstOrNull { it.start <= t && it.stop > t }
            ?: l.firstOrNull { it.start > t && it.start < winStart + span }
            ?: l.lastOrNull { it.stop <= t && it.stop > winStart }
    }

    private fun ensureRowVisible(center: Boolean = false) {
        val n = visibleRows
        if (center) firstRow = row - n / 2
        if (row < firstRow) firstRow = row
        if (row >= firstRow + n) firstRow = row - n + 1
        firstRow = firstRow.coerceIn(0, (channels.size - n).coerceAtLeast(0))
    }

    private fun focusEvent(e: HEvent) {
        val minStart = floor30(now())
        if (e.start >= winStart + span - 1800 || e.start < winStart) {
            winStart = (floor30(e.start) - if (e.start < winStart) 0 else 1800).coerceAtLeast(minStart)
        }
        focusTime = maxOf(e.start, winStart)
    }

    private fun move(dx: Int) {
        val ch = channels.getOrNull(row) ?: return
        val cur = eventAt(ch, focusTime)
        val l = list(ch)
        val next = when {
            cur == null -> null
            dx > 0 -> l.firstOrNull { it.start >= cur.stop }
            else -> l.lastOrNull { it.stop <= cur.start && it.stop > now() }
        }
        if (next != null) {
            focusEvent(next)
        } else {
            // no data in this row: step the time by half an hour
            val minStart = floor30(now())
            focusTime = (focusTime + dx * 1800L).coerceAtLeast(now())
            if (focusTime >= winStart + span - 1800) winStart += 1800
            if (focusTime < winStart) winStart = maxOf(minStart, floor30(focusTime))
        }
        invalidate()
    }

    private fun moveRow(d: Int) {
        if (channels.isEmpty()) return
        row = (row + d).coerceIn(0, channels.size - 1)
        ensureRowVisible()
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> moveRow(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> moveRow(1)
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> moveRow(-visibleRows)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> moveRow(visibleRows)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> move(1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> move(-1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                val ch = channels.getOrNull(row) ?: return true
                val e = eventAt(ch, focusTime)
                if (e != null) listener?.onEvent(ch, e) else listener?.onChannel(ch)
            }
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_MEDIA_RECORD -> focusedEvent()?.let { listener?.onRecord(it) }
            KeyEvent.KEYCODE_PROG_GREEN -> {
                // back to "now"
                focusTime = now()
                winStart = floor30(focusTime)
                invalidate()
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(tick, 30_000)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ensureRowVisible(center = true)
    }

    // ------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, pBg)
        val t = now()
        drawHeader(c, w, t)

        val gx = padX + nameW
        val gw = w - padX - gx
        val pps = gw / span
        val winEnd = winStart + span

        // time bar
        val barY = headH + barH - dp(8f)
        var s = winStart
        while (s < winEnd) {
            val x = gx + (s - winStart) * pps
            c.drawText(fmtTime.format(Date(s * 1000)), x + dp(4f), barY, tTime)
            c.drawLine(x, headH + dp(4f), x, h - dp(12f), pLine)
            s += 1800
        }
        c.drawLine(padX, gridTop, w - padX, gridTop, pLine)

        val focused = focusedEvent()
        val r = RectF()
        for (i in 0 until visibleRows) {
            val idx = firstRow + i
            val ch = channels.getOrNull(idx) ?: break
            val y = gridTop + i * rowH
            if (idx % 2 == 1) c.drawRect(padX, y, w - padX, y + rowH, pRowAlt)
            // channel column
            val cy = y + rowH / 2 + tCell.textSize / 3
            val num = ch.number.toString()
            if (idx == row) {
                r.set(padX, y + dp(3f), padX + nameW - dp(8f), y + rowH - dp(3f))
                c.drawRoundRect(r, dp(6f), dp(6f), pCellNow)
            }
            c.drawText(num, padX + dp(8f), cy, tNum)
            val nx = padX + dp(52f)
            c.drawText(TextUtils.ellipsize(ch.name, tCell, nameW - dp(64f), TextUtils.TruncateAt.END).toString(), nx, cy, tCell)
            // programmes
            val l = list(ch).filter { it.stop > winStart && it.start < winEnd }
            if (l.isEmpty()) {
                c.drawText(context.getString(R.string.no_programmes), gx + dp(10f), cy, tCellSub)
            }
            for (e in l) {
                val x1 = gx + (maxOf(e.start, winStart) - winStart) * pps
                val x2 = gx + (minOf(e.stop, winEnd) - winStart) * pps
                r.set(x1 + dp(2f), y + dp(3f), x2 - dp(2f), y + rowH - dp(3f))
                if (r.width() < dp(3f)) continue
                val isFocus = idx == row && e == focused && hasFocus()
                val airing = e.start <= t && e.stop > t
                c.drawRoundRect(r, dp(6f), dp(6f), if (isFocus) pFocus else if (airing) pCellNow else pCell)
                var tx = r.left + dp(8f)
                if (isScheduled(e)) {
                    c.drawCircle(tx + dp(4f), r.centerY(), dp(4f), pDot)
                    tx += dp(14f)
                }
                val avail = r.right - tx - dp(6f)
                if (avail > dp(14f)) {
                    val tp = if (isFocus) TextPaint(tCell).apply { color = Color.parseColor("#1a120e") } else tCell
                    val title = TextUtils.ellipsize(e.title, tp, avail, TextUtils.TruncateAt.END).toString()
                    c.drawText(title, tx, r.centerY() - dp(1f), tp)
                    val sub = TextPaint(tCellSub).apply { if (isFocus) color = Color.parseColor("#4a2f22") }
                    val time = fmtTime.format(Date(e.start * 1000)) + "–" + fmtTime.format(Date(e.stop * 1000))
                    c.drawText(TextUtils.ellipsize(time, sub, avail, TextUtils.TruncateAt.END).toString(), tx, r.centerY() + sub.textSize, sub)
                }
            }
        }
        // now line
        if (t in winStart until winEnd) {
            val x = gx + (t - winStart) * pps
            c.drawLine(x, headH + dp(2f), x, gridTop + visibleRows * rowH, pNow)
        }
        if (channels.isEmpty()) c.drawText(context.getString(R.string.no_channels), gx, gridTop + rowH, tInfo)
    }

    private fun drawHeader(c: Canvas, w: Float, t: Long) {
        val top = dp(26f)
        c.drawText(fmtTime.format(Date(t * 1000)), w - padX, top + tClock.textSize * 0.8f, tClock)
        c.drawText(fmtDay.format(Date(winStart * 1000)), w - padX, top + tClock.textSize + dp(14f), tHint)
        if (hint.isNotEmpty()) c.drawText(hint, w - padX, headH - dp(8f), tHint)
        val ch = channels.getOrNull(row) ?: return
        val e = focusedEvent()
        val textW = (w - padX * 2 - dp(260f)).toInt().coerceAtLeast(100)
        var y = top + tInfo.textSize
        val chLine = "${ch.number}  ${ch.name}"
        c.drawText(chLine, padX, y, tInfo)
        if (e == null) {
            c.drawText(context.getString(R.string.no_programmes), padX, y + dp(30f), tTitle)
            return
        }
        y += dp(8f) + tTitle.textSize
        val rec = isScheduled(e)
        var tx = padX
        if (rec) {
            c.drawCircle(tx + dp(6f), y - tTitle.textSize / 3, dp(6f), pDot)
            tx += dp(20f)
        }
        c.drawText(TextUtils.ellipsize(e.title, tTitle, textW - (tx - padX), TextUtils.TruncateAt.END).toString(), tx, y, tTitle)
        y += dp(6f) + tInfo.textSize
        val mins = (e.stop - e.start) / 60
        val whenText = buildString {
            if (e.start <= t && e.stop > t) {
                append(context.getString(R.string.now)).append(" · ")
            } else if (DateFormat.getDateInstance().format(Date(e.start * 1000)) != DateFormat.getDateInstance().format(Date(t * 1000))) {
                append(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.start * 1000))).append(" ")
            }
            append(fmtTime.format(Date(e.start * 1000))).append("–").append(fmtTime.format(Date(e.stop * 1000)))
            append(" · ").append(mins).append(" min")
            if (e.summary.isNotEmpty() && e.summary != e.title) append(" · ").append(e.summary)
        }
        c.drawText(TextUtils.ellipsize(whenText, tInfo, textW.toFloat(), TextUtils.TruncateAt.END).toString(), padX, y, tInfo)
        // progress of a running programme
        if (e.start <= t && e.stop > t) {
            val pw = dp(160f)
            val py = y + dp(6f)
            c.drawRect(padX, py, padX + pw, py + dp(3f), pLine)
            c.drawRect(padX, py, padX + pw * (t - e.start) / (e.stop - e.start).coerceAtLeast(1), py + dp(3f), pFocus)
        }
        val desc = e.description.ifEmpty { e.summary }.replace('\n', ' ')
        if (desc.isNotEmpty()) {
            val lay = StaticLayout.Builder.obtain(desc, 0, desc.length, tDesc, textW)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build()
            c.save()
            c.translate(padX, y + dp(14f))
            lay.draw(c)
            c.restore()
        }
    }
}
