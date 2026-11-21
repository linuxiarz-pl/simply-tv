package io.simplytv.osd

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.simplytv.R
import io.simplytv.ui.Look

/** A technical detail shown in the OSD (resolution, audio, signal, bitrate, REC). */
data class OsdChip(val text: String, val color: Int, val rec: Boolean = false)

/** What the OSD shows about the channel; times are already formatted ("20:00  Pogoda"). */
data class OsdData(
    val number: String,
    val name: String,
    val icon: String? = null,
    val title: String,
    val time: String = "",
    val desc: String = "",
    val prev: String? = null,
    val next: String? = null,
    val later: String? = null,
    /** Card style: the channels before and after this one ("2  Name · Programme"). */
    val up: String? = null,
    val down: String? = null,
)

/**
 * Renders one OSD style into [host] (a full-screen FrameLayout) and applies an [OsdLook]:
 * the player and the settings preview use the same code, so the preview is exact.
 * Every view id in the style layouts is optional; a style shows only what it has.
 */
class Osd(
    private val ctx: Context,
    private val host: FrameLayout,
    private val loadLogo: (ImageView, String?) -> Unit,
) {
    var style: OsdStyle? = null
        private set
    var look = OsdLook()
        private set
    private var root: View? = null
    private val shade = View(ctx)
    private val baseSize = HashMap<TextView, Float>()
    private val baseFace = HashMap<TextView, Typeface?>()
    private var hasNext = true
    private var nowTime = ""
    private val d = ctx.resources.displayMetrics.density

    init {
        host.addView(shade, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
    }

    private fun <T : View> v(id: Int): T? = root?.findViewById(id)

    /** Switches to [s] (inflating its layout when it changed) and applies [l]. */
    fun setStyle(s: OsdStyle, l: OsdLook) {
        if (s != style) {
            root?.let { host.removeView(it) }
            baseSize.clear()
            baseFace.clear()
            val r = LayoutInflater.from(ctx).inflate(s.layout, host, false)
            host.addView(r)
            root = r
            style = s
            walk(r) { tv ->
                baseSize[tv] = tv.textSize
                baseFace[tv] = tv.typeface
            }
        }
        look = l
        apply()
    }

    private fun walk(v: View, f: (TextView) -> Unit) {
        if (v is TextView) f(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), f)
    }

    private fun dp(x: Int) = (x * d + 0.5f).toInt()

    private fun apply() {
        val s = style ?: return
        val l = look
        val r = root ?: return
        val acc = Look.color(ctx)
        val op = l.opacity / 100f
        val full = l.detail != Detail.MINIMAL
        val ext = l.detail == Detail.FULL
        val vertical = if (l.top) Gravity.TOP else Gravity.BOTTOM

        // shading of the picture behind the OSD
        shade.visibility = if (l.gradient) View.VISIBLE else View.GONE
        shade.layoutParams = (shade.layoutParams as FrameLayout.LayoutParams).apply {
            height = dp(when (s) {
                OsdStyle.CLASSIC -> 340
                OsdStyle.DECODER -> 280
                OsdStyle.CINEMA, OsdStyle.CARD -> 380
                OsdStyle.OLED -> 300
                OsdStyle.CAPSULE -> 220
            })
            gravity = vertical
        }
        shade.background = GradientDrawable(
            if (l.top) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(alpha(0xeb, op), alpha(0xbf, op), 0),
        )

        // the block: top or bottom, width and margins
        v<View>(R.id.osd_block)?.let { b ->
            val lp = b.layoutParams as FrameLayout.LayoutParams
            lp.gravity = vertical or (lp.gravity and Gravity.HORIZONTAL_GRAVITY_MASK).let { if (it == 0) Gravity.CENTER_HORIZONTAL else it }
            when (b.tag) {
                "card" -> {
                    lp.width = dp(520 * l.width / 100)
                    lp.marginStart = dp(l.margin)
                }
                "free" -> b.setPadding(dp(l.margin), b.paddingTop, dp(l.margin), b.paddingBottom)
                else -> {
                    lp.width = if (l.width >= 100) ViewGroup.LayoutParams.MATCH_PARENT else host.width.coerceAtLeast(ctx.resources.displayMetrics.widthPixels) * l.width / 100
                    b.setPadding(dp(l.margin), b.paddingTop, dp(l.margin), b.paddingBottom)
                }
            }
            b.layoutParams = lp
        }
        // views that sit at the opposite edge (Card's clock)
        v<View>(R.id.osd_opposite)?.let { o ->
            val lp = o.layoutParams as FrameLayout.LayoutParams
            lp.gravity = (if (l.top) Gravity.BOTTOM else Gravity.TOP) or Gravity.END
            lp.marginEnd = dp(l.margin)
            o.layoutParams = lp
            o.background = panelDrawable(Panel.TRANSLUCENT, op, 999)
        }

        // panel under the text
        v<View>(R.id.osd_panel)?.let { p ->
            val pill = p.tag == "pill"
            val kind = l.panel
            p.background = if (kind == Panel.NONE) null else panelDrawable(kind, op, if (pill) 999 else l.radius)
            // rounded panels clip their content (the Decoder's number block)
            p.clipToOutline = kind != Panel.NONE && !pill
            if (p.tag == null) {
                val pad = if (kind == Panel.NONE) 0 else dp(16)
                p.setPadding(pad, pad, pad, pad)
            }
            if (p is LinearLayout && s == OsdStyle.OLED) p.gravity = if (l.extra) Gravity.CENTER_HORIZONTAL else Gravity.START
        }
        if (s == OsdStyle.OLED) {
            walk(r) { tv -> if (tv.tag == "align") tv.gravity = if (l.extra) Gravity.CENTER_HORIZONTAL else Gravity.START }
        }
        v<View>(R.id.osd_accent_line)?.setBackgroundColor(acc)
        v<View>(R.id.osd_accent_box)?.setBackgroundColor(acc)

        // what is shown
        show(R.id.o_logo, l.logo)
        show(R.id.o_clock_box, l.clock)
        show(R.id.osd_opposite, l.clock)
        listOf(R.id.o_now_label, R.id.o_now_time, R.id.o_now_left, R.id.o_now_meta).forEach { show(it, full) }
        show(R.id.o_now_desc, l.desc && full)
        show(R.id.o_more, full)
        show(R.id.o_next_box, full)
        show(R.id.o_prev_box, ext)
        show(R.id.o_later_box, ext)
        show(R.id.osd_keys, ext && l.extra)
        show(R.id.osd_bars, l.extra)
        show(R.id.osd_bar_name, l.extra)
        show(R.id.osd_inline_name, !l.extra)
        show(R.id.o_neigh_up, ext && l.extra)
        show(R.id.o_neigh_down, ext && l.extra)
        show(R.id.o_chips, l.tech && full)
        v<View>(R.id.o_progress)?.let { pv ->
            pv.visibility = if (l.bar == Bar.HIDDEN) View.GONE else View.VISIBLE
            (pv as? OsdBar)?.apply { mode = l.bar; color = acc }
            (pv as? OsdRing)?.apply { mode = l.bar; color = acc; visibility = View.VISIBLE }
        }

        // text: size, font, shadow
        for ((tv, size) in baseSize) style(tv, size)
        host.requestLayout()
    }

    private fun style(tv: TextView, base: Float) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, base * look.textScale)
        val face = baseFace[tv]
        val bold = face?.style ?: Typeface.NORMAL
        if (tv.tag != "mono") {
            tv.typeface = when (look.font) {
                Font.ROBOTO -> face
                Font.CONDENSED -> Typeface.create("sans-serif-condensed", bold)
                Font.MONO -> Typeface.create(Typeface.MONOSPACE, bold)
            }
        }
        if (look.shadow) tv.setShadowLayer(10 * d, 0f, d, 0xd9000000.toInt()) else tv.setShadowLayer(0f, 0f, 0f, 0)
    }

    private fun alpha(a: Int, op: Float) = ((a * op).toInt().coerceIn(0, 255) shl 24)

    private fun panelDrawable(kind: Panel, op: Float, radius: Int) = GradientDrawable().apply {
        val a = if (kind == Panel.SOLID) 0xf5 else 0xb8
        setColor(alpha(a, op) or 0x0b0e0d)
        cornerRadius = radius * d
        setStroke(dp(1), 0x1fffffff)
    }

    private fun show(id: Int, on: Boolean) {
        v<View>(id)?.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun text(id: Int, s: CharSequence?) {
        v<TextView>(id)?.text = s ?: ""
    }

    fun bind(data: OsdData) {
        text(R.id.o_number, data.number)
        text(R.id.o_name, if (v<TextView>(R.id.o_name)?.tag == "upper") data.name.uppercase() else data.name)
        text(R.id.osd_bar_name, "${data.number} · ${data.name.uppercase()}")
        text(R.id.osd_inline_name, "· ${data.number} · ${data.name.uppercase()}")
        v<ImageView>(R.id.o_logo)?.let { loadLogo(it, data.icon) }
        text(R.id.o_now_title, data.title)
        text(R.id.o_now_time, data.time)
        nowTime = data.time
        text(R.id.o_now_desc, data.desc)
        text(R.id.o_prev, data.prev)
        text(R.id.o_next, data.next)
        text(R.id.o_later, data.later)
        text(R.id.o_neigh_up, data.up)
        text(R.id.o_neigh_down, data.down)
        // missing programmes: the "next" row keeps its height so the OSD does not jump
        if (look.detail != Detail.MINIMAL) {
            show(R.id.o_prev_box, look.detail == Detail.FULL && data.prev != null)
            show(R.id.o_later_box, look.detail == Detail.FULL && data.later != null)
            v<View>(R.id.o_next_box)?.visibility = if (data.next != null) View.VISIBLE else View.INVISIBLE
        }
        hasNext = data.next != null
    }

    /** Programme progress (null: no programme) and the minutes left. */
    fun setProgress(fraction: Float?, left: String) {
        v<View>(R.id.o_progress)?.let { pv ->
            if (look.bar != Bar.HIDDEN) pv.visibility = if (fraction == null) View.INVISIBLE else View.VISIBLE
            (pv as? OsdBar)?.fraction = fraction ?: 0f
            (pv as? OsdRing)?.fraction = fraction ?: 0f
        }
        text(R.id.o_now_left, left)
        // Cinema / OLED / Capsule: time and minutes left on one line
        v<TextView>(R.id.o_now_meta)?.text = listOf(nowTime, left).filter { it.isNotEmpty() }.joinToString("  ·  ")
    }

    fun setClock(time: String, date: String) {
        text(R.id.o_clock, time)
        text(R.id.o_date, if (v<TextView>(R.id.o_date)?.tag == "upper") date.uppercase() else date)
    }

    /** Technical details; REC shows even when technical details are off. */
    fun setChips(chips: List<OsdChip>) {
        val box = v<View>(R.id.o_chips) ?: return
        val shown = if (look.tech && look.detail != Detail.MINIMAL) chips else chips.filter { it.rec }
        box.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        when (box) {
            is LinearLayout -> {
                box.removeAllViews()
                for (c in shown) box.addView(chipView(c, box.orientation == LinearLayout.VERTICAL))
                if (box.orientation == LinearLayout.HORIZONTAL) {
                    if (box.isLaidOut && box.width > 0) {
                        fitRow(box)
                    } else {
                        // not measured yet (first show, preview): fit once it has its width
                        box.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                                if (r - l <= 0) return
                                v.removeOnLayoutChangeListener(this)
                                v.post { fitRow(box) }
                            }
                        })
                    }
                }
            }
            is TextView -> {
                val b = SpannableStringBuilder()
                // the Capsule's one line has room for two details (REC first when recording)
                for (c in if (style == OsdStyle.CAPSULE) shown.take(2) else shown) {
                    if (b.isNotEmpty()) b.append("   ·   ")
                    val start = b.length
                    b.append(c.text)
                    b.setSpan(ForegroundColorSpan(if (c.rec) 0xffe25b45.toInt() else c.color), start, b.length, 0)
                }
                box.text = b
            }
        }
    }

    /**
     * A row of chips ends exactly at its frame: when the chips are wider than the row, their
     * text and padding shrink (down to 85 %), and a chip that still does not fit is left out
     * whole instead of being cut at the edge.
     */
    private fun fitRow(row: LinearLayout) {
        val available = row.width - row.paddingLeft - row.paddingRight
        if (available <= 0 || row.childCount == 0) return
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        fun total(): Int {
            var sum = 0
            for (i in 0 until row.childCount) {
                val c = row.getChildAt(i)
                if (c.visibility == View.GONE) continue
                c.measure(unspecified, unspecified)
                val lp = c.layoutParams as LinearLayout.LayoutParams
                sum += c.measuredWidth + lp.marginStart + lp.marginEnd
            }
            return sum
        }
        val needed = total()
        if (needed <= available) return
        val f = (available.toFloat() / needed).coerceAtLeast(0.85f)
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i) as? TextView ?: continue
            c.setTextSize(TypedValue.COMPLEX_UNIT_PX, c.textSize * f)
            c.setPadding((c.paddingLeft * f).toInt(), c.paddingTop, (c.paddingRight * f).toInt(), c.paddingBottom)
        }
        var i = row.childCount - 1
        while (total() > available && i > 0) row.getChildAt(i--).visibility = View.GONE
    }

    private fun chipView(c: OsdChip, plain: Boolean): TextView = TextView(ctx).apply {
        text = c.text
        // a chip never wraps; one that does not fit is cut at the row's end
        isSingleLine = true
        setTextColor(if (c.rec) 0xffffffff.toInt() else c.color)
        typeface = Typeface.MONOSPACE
        val square = style == OsdStyle.DECODER
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (plain) {
            // Cinema: a quiet right-aligned list
            alpha = 0.85f
            lp.bottomMargin = dp(3)
            if (c.rec) setTextColor(0xffe25b45.toInt())
        } else {
            setBackgroundResource(if (c.rec) R.drawable.chip_rec else if (square) R.drawable.osd_chip_square else R.drawable.chip)
            if (square) setPadding(dp(7), dp(3), dp(7), dp(3)) else setPadding(dp(8), dp(3), dp(8), dp(3))
            if (square) lp.marginEnd = -dp(1) else lp.marginEnd = dp(6)
        }
        layoutParams = lp
        this.tag = "mono"
        // chips are rebuilt every second: styled directly, not remembered like the layout's texts;
        // the Decoder's boxes start 5 % smaller (its row shares the width with the channel name)
        style(this, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, if (square) 10.5f else 11f, resources.displayMetrics))
    }

    /** Which way the OSD slides in. */
    val slidesFromTop get() = look.top
}
