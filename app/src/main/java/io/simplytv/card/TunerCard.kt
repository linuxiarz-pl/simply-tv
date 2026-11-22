package io.simplytv.card

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.simplytv.R
import io.simplytv.osd.Bar
import io.simplytv.osd.OsdRing
import io.simplytv.osd.Panel
import io.simplytv.ui.Look
import io.simplytv.ui.SparkView
import java.util.Locale

/** What the card knows about the tuner; null = not reported (yet). */
class CardState {
    var loading = true
    var locked = true
    var name = ""
    var stream = ""
    var sig: Double? = null
    var snr: Double? = null
    var dbm: Double? = null
    var cpu: Double? = null
    var proc: Double? = null
    var temp: Double? = null
    var rate: Double? = null
    var mux: Long? = null
    var video = ""
    var videoBad = false
    var modulation: String? = null
    var fec: String? = null
    var gi: String? = null
    var ber: Double? = null
    var unc = 0L
    var cc = 0L
    var tei = 0L
    var subs = 0
    var statusMs: Long? = null
    var gapMs: Long? = null
}

/**
 * Renders the tuner card in one of the [CardStyle]s into [host] (a full-screen FrameLayout).
 * The player and the settings preview use the same code. The three charts are kept across
 * style changes, so switching styles never loses their history.
 */
class TunerCard(private val ctx: Context, private val host: FrameLayout) {
    val state = CardState()
    /** SNR (dB) and signal (%). */
    val sig = SparkView(ctx)
    /** Server CPU and the DVB process. */
    val cpu = SparkView(ctx)
    /** Received bitrate. */
    val rate = SparkView(ctx)

    var style = CardStyle.CLASSIC
        private set
    var look = CardLook()
        private set
    private var root: View? = null
    private val updates = ArrayList<() -> Unit>()
    private val d = ctx.resources.displayMetrics.density
    private var sc = 1f

    // palette
    private var cSig = 0
    private var cSnr = 0
    private var cCpu = 0
    private var cRate = 0
    private var acc = 0
    private val cText = ctx.getColor(R.color.text)
    private val cSoft = ctx.getColor(R.color.text_soft)
    private val cMuted = ctx.getColor(R.color.muted)
    private val cDim = 0xff5d655e.toInt()
    private val cGreen = ctx.getColor(R.color.green)
    private val cRed = ctx.getColor(R.color.red)
    private val cLine = 0x1fffffff

    private fun dp(v: Float) = (v * d + 0.5f).toInt()
    private fun dp(v: Int) = dp(v.toFloat())

    /** Builds [s] with [l]. Call [refresh] (or any setter) to fill in the values. */
    fun apply(s: CardStyle, l: CardLook) {
        style = s
        look = l
        sc = l.textScale
        acc = CardLook.ACCENTS[l.accent].takeIf { it != 0 } ?: Look.color(ctx)
        when (l.palette) {
            1 -> { cSig = 0xffffb36c.toInt(); cSnr = 0xffffdf93.toInt(); cCpu = 0xffff8673.toInt(); cRate = 0xffffcf67.toInt() }
            2 -> { cSig = 0xffd5dad6.toInt(); cSnr = 0xff89938f.toInt(); cCpu = 0xffd5dad6.toInt(); cRate = 0xffd5dad6.toInt() }
            else -> { cSig = cGreen; cSnr = cText; cCpu = acc; cRate = ctx.getColor(R.color.blue) }
        }
        for (sp in listOf(sig, cpu, rate)) {
            (sp.parent as? ViewGroup)?.removeView(sp)
            sp.window = l.window.toLong()
        }
        if (l.palette == 0) {
            // the original chart paints
            sig.restoreSignalDefaults()
            cpu.setup(Triple(Look.hex(cCpu), 100f, true), Triple("#e8ece9", 100f, false))
            rate.setup(Triple(Look.hex(cRate), 0f, true))
        } else {
            sig.setup(Triple(Look.hex(cSig), 35f, false), Triple(Look.hex(cSnr), 100f, false))
            cpu.setup(Triple(Look.hex(cCpu), 100f, true), Triple("#e8ece9", 100f, false))
            rate.setup(Triple(Look.hex(cRate), 0f, true))
        }
        root?.let { host.removeView(it) }
        updates.clear()
        val r = when (s) {
            CardStyle.CLASSIC -> classic()
            CardStyle.METER -> meter()
            CardStyle.GAUGES -> gauges()
            CardStyle.CHARTS -> charts()
            CardStyle.OLED -> oled()
            CardStyle.CAPSULE -> capsule()
        }
        val width = if (s == CardStyle.CAPSULE) ViewGroup.LayoutParams.WRAP_CONTENT
        else dp(CardLook.WIDTHS[l.width] * s.widthFactor)
        host.addView(r, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = (if (l.top) Gravity.TOP else Gravity.BOTTOM) or (if (l.right) Gravity.END else Gravity.START)
            setMargins(dp(20), dp(20), dp(20), dp(20))
        })
        root = r
        refresh()
    }

    /** Writes the current [state] into the views. */
    fun refresh() = updates.forEach { it() }

    // ------------------------------------------------------------ formatting

    private fun pct(v: Double?) = v?.let { "%.0f%%".format(Locale.ROOT, it) } ?: "–"
    private fun db(v: Double?) = v?.let { "%.0f".format(Locale.ROOT, it) } ?: "–"
    private fun mbit(bps: Double?) = when {
        bps == null -> "–"
        bps >= 1e6 -> "%.1f Mb/s".format(Locale.ROOT, bps / 1e6)
        else -> "%.0f kb/s".format(Locale.ROOT, bps / 1e3)
    }
    private fun dbm() = state.dbm?.let { "%.1f dBm".format(Locale.ROOT, it) }
    private fun cpuSub() = listOfNotNull(
        state.proc?.let { "dvb %.1f%%".format(Locale.ROOT, it) },
        state.temp?.let { "%.0f°C".format(Locale.ROOT, it) },
    ).joinToString(" ")
    private fun muxText() = state.mux?.takeIf { it > 0 }?.let { "MUX " + mbit(it.toDouble()) } ?: ""
    private fun ber() = state.ber?.let { "%.1e".format(Locale.ROOT, it) } ?: "–"

    /** The original three detail lines. */
    private fun detailLines(): List<String> {
        val st = state
        val lines = ArrayList<String>()
        listOfNotNull(st.modulation, st.fec?.let { "FEC $it" }, st.gi?.let { "GI $it" }, dbm())
            .takeIf { it.isNotEmpty() }?.let { lines.add(it.joinToString(" · ")) }
        lines.add(listOfNotNull(st.ber?.let { "BER " + ber() }, "UNC ${st.unc}", "CC ${st.cc}", "TEI ${st.tei}", "${st.subs} cl.").joinToString(" · "))
        if (st.gapMs != null) lines.add("stats ${st.statusMs ?: 0} ms · gap ${st.gapMs} ms")
        return lines
    }

    private fun errorsLine() = "BER ${ber()} · UNC ${state.unc} · CC ${state.cc} · TEI ${state.tei}"

    /** "0" for "DVB-T2 #0 …" style names, else the first number, else a dot. */
    private fun tunerNumber(): String {
        val n = state.name
        return Regex("#\\s*(\\d+)").find(n)?.groupValues?.get(1)
            ?: Regex("(\\d+)").find(n)?.groupValues?.get(1) ?: "•"
    }

    private fun nameOrLoading() = if (state.loading) ctx.getString(R.string.loading) else state.name

    // ------------------------------------------------------------ building blocks

    private val shadow get() = look.panel == Panel.NONE

    private fun tv(sp: Float, color: Int, mono: Boolean = false, weight: Int = 0, condensed: Boolean = false): TextView =
        TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * sc * when (style) {
                CardStyle.CLASSIC -> 1f
                CardStyle.METER -> 1.1f
                CardStyle.GAUGES -> 1.15f
                else -> 4f / 3f
            })
            setTextColor(color)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            typeface = when {
                mono -> Typeface.MONOSPACE
                condensed -> Typeface.create("sans-serif-condensed", if (weight >= 700) Typeface.BOLD else Typeface.NORMAL)
                weight >= 700 -> Typeface.create("sans-serif", Typeface.BOLD)
                weight == 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                weight in 1..299 -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
                weight in 300..399 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                else -> Typeface.DEFAULT
            }
            if (shadow) setShadowLayer(6 * d, 0f, d, 0xe6000000.toInt())
        }

    private fun TextView.bind(f: TextView.() -> Unit): TextView {
        updates.add { f() }
        return this
    }

    private fun vbox(gap: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        if (gap > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(1, dp(gap)) }
        }
    }

    private fun hbox(gap: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (gap > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(dp(gap), 1) }
        }
    }

    private fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun fill() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun weight(w: Float = 1f, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) = LinearLayout.LayoutParams(0, h, w)

    private fun ViewGroup.add(v: View, lp: ViewGroup.LayoutParams = (v.layoutParams as? LinearLayout.LayoutParams) ?: fill(), top: Int = 0): View {
        if (top != 0 && lp is ViewGroup.MarginLayoutParams) lp.topMargin = dp(top)
        addView(v, lp)
        return v
    }

    /** The panel behind the card: none, translucent or solid, with the chosen opacity and corners. */
    private fun panelBg(stroke: Boolean = true, radius: Float = look.radius.toFloat()): GradientDrawable? {
        if (look.panel == Panel.NONE) return null
        val a = (if (look.panel == Panel.SOLID) 0.94f else 0.70f) * look.opacity / 100f
        return GradientDrawable().apply {
            setColor(((a * 255).toInt() shl 24) or 0x050605)
            cornerRadius = radius * d
            if (stroke) setStroke(dp(1), 0x33ffffff)
        }
    }

    private fun dot(color: () -> Int) = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        updates.add { (background as GradientDrawable).setColor(color()) }
    }

    private fun lockColor() = if (state.locked) cGreen else cRed

    private fun line() = View(ctx).apply { setBackgroundColor(cLine) }

    private fun chart(sp: SparkView, h: Float) = sp.also {
        it.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h * sc))
    }

    private fun visible(v: View, on: Boolean) {
        v.visibility = if (on) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------ A · classic

    /** The original card, pixel for pixel at the default settings. */
    private fun classic(): View {
        val c = vbox().apply { background = panelBg(); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        val head = hbox()
        head.add(dot(::lockColor), LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) })
        head.add(tv(12f, cText, weight = 500).bind { text = nameOrLoading() }, weight())
        c.add(head)
        c.add(tv(9f, cMuted, mono = true).bind { text = if (state.loading) "" else state.stream })
        fun row(label: Int, on: Boolean, value: TextView, sub: TextView?, sp: SparkView) {
            if (!on) return
            val r = hbox()
            val col = vbox()
            col.add(tv(9f, cMuted).apply { setText(label) }, wrap())
            col.add(value, wrap())
            sub?.let { col.add(it, wrap()) }
            r.add(col, LinearLayout.LayoutParams(dp(96 * sc), ViewGroup.LayoutParams.WRAP_CONTENT))
            if (look.charts) r.add(sp, weight(1f, dp(30 * sc)))
            c.add(r, top = 6)
        }
        row(R.string.t_signal_snr, look.signal,
            tv(14f, cSig, mono = true).bind { text = pct(state.sig) + " " + (state.snr?.let { db(it) + "dB" } ?: "") }, null, sig)
        row(R.string.t_cpu, look.cpu, tv(14f, cCpu, mono = true).bind { text = pct(state.cpu) },
            tv(9f, cMuted, mono = true).bind { text = cpuSub() }, cpu)
        row(R.string.t_stream_rate, look.rate, tv(14f, cRate, mono = true).bind { text = mbit(state.rate) },
            tv(9f, cMuted, mono = true).bind { text = muxText() }, rate)
        if (look.video) c.add(tv(9f, cText, mono = true).bind { text = state.video; setTextColor(if (state.videoBad) cRed else cText) }, top = 5)
        if (look.details) c.add(tv(9f, cMuted, mono = true).apply { isSingleLine = false; setLineSpacing(d, 1f) }
            .bind { text = detailLines().joinToString("\n") }, top = 5)
        return c
    }

    // ------------------------------------------------------------ B · meter

    /** Segment meters like an antenna meter, a stats strip and the video line (Decoder). */
    private fun meter(): View {
        val c = vbox().apply {
            background = panelBg(stroke = false)
            clipToOutline = true
        }
        c.add(View(ctx).apply { setBackgroundColor(acc) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))
        val head = hbox().apply { gravity = Gravity.NO_GRAVITY }
        val block = vbox().apply {
            setBackgroundColor(acc)
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(6), dp(11), dp(6))
        }
        block.add(tv(7f, 0xff14100d.toInt(), weight = 700, condensed = true).apply { text = "TUNER"; letterSpacing = 0.2f; shadow0() }, wrap())
        block.add(tv(18f, 0xff14100d.toInt(), mono = true).apply { shadow0(); gravity = Gravity.CENTER }.bind { text = tunerNumber() }, wrap())
        head.add(block, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val title = vbox().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(6)) }
        title.add(tv(10f, cText, weight = 500, condensed = true).apply { letterSpacing = 0.06f }.bind {
            val b = SpannableStringBuilder(nameOrLoading().uppercase(Locale.getDefault()))
            if (!state.loading) {
                val s = b.length
                b.append(if (state.locked) "  ● LOCK" else "  ● NO LOCK")
                b.setSpan(ForegroundColorSpan(lockColor()), s, b.length, 0)
            }
            text = b
        })
        title.add(tv(7f, cMuted, mono = true).bind { text = if (state.loading) "" else state.stream }, top = 2)
        head.add(title, weight(1f, ViewGroup.LayoutParams.MATCH_PARENT))
        c.add(head)

        if (look.signal) {
            c.add(line(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            val box = vbox(5).apply { setPadding(dp(10), dp(7), dp(10), dp(2)) }
            fun meterRow(label: Int, color: Int, warn: Boolean, frac: () -> Float, value: TextView) {
                val r = hbox(9)
                r.add(tv(7.5f, cMuted, weight = 700, condensed = true).apply { setText(label); letterSpacing = 0.1f },
                    LinearLayout.LayoutParams(dp(57 * sc), ViewGroup.LayoutParams.WRAP_CONTENT))
                val m = CardMeter(ctx).apply { this.color = color; this.warn = if (warn) 0xffe7c45c.toInt() else 0 }
                updates.add { m.fraction = frac() }
                r.add(m, weight(1f, dp(7 * sc)))
                r.add(value.apply { gravity = Gravity.END }, LinearLayout.LayoutParams(dp(86 * sc), ViewGroup.LayoutParams.WRAP_CONTENT))
                box.add(r)
            }
            meterRow(R.string.card_strength, cSig, false, { ((state.sig ?: 0.0) / 100).toFloat() },
                tv(10f, cSig, mono = true).bind {
                    val b = SpannableStringBuilder(pct(state.sig))
                    dbm()?.let { v ->
                        val s = b.length
                        b.append(" ").append(v)
                        b.setSpan(ForegroundColorSpan(cMuted), s, b.length, 0)
                        b.setSpan(RelativeSizeSpan(0.7f), s, b.length, 0)
                    }
                    text = b
                })
            meterRow(R.string.card_quality, cSig, true, { ((state.snr ?: 0.0) / 40).toFloat() },
                tv(10f, cSnr, mono = true).bind { text = "SNR " + db(state.snr) + " dB" })
            if (look.charts) box.add(chart(sig, 14f))
            c.add(box)
        }
        val strip = hbox().apply { gravity = Gravity.NO_GRAVITY }
        fun cell(label: String, value: TextView, w: Float, sp: SparkView? = null) {
            if (strip.childCount > 0) strip.add(line(), LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT))
            val cl = vbox().apply { setPadding(dp(10), dp(5), dp(10), dp(5)) }
            cl.add(tv(7f, cMuted, mono = true).apply { text = label })
            cl.add(value, top = 1)
            if (sp != null && look.charts) cl.add(chart(sp, 14f), top = 3)
            strip.add(cl, weight(w))
        }
        if (look.cpu) cell(ctx.getString(R.string.card_cpu_short), tv(10.5f, cCpu, mono = true).bind {
            val b = SpannableStringBuilder(pct(state.cpu))
            state.temp?.let { t ->
                val s = b.length
                b.append(" %.0f°C".format(Locale.ROOT, t))
                b.setSpan(ForegroundColorSpan(cMuted), s, b.length, 0)
                b.setSpan(RelativeSizeSpan(0.7f), s, b.length, 0)
            }
            text = b
        }, 1f, cpu)
        if (look.rate) cell(ctx.getString(R.string.card_stream_short), tv(10.5f, cRate, mono = true).bind { text = mbit(state.rate) }, 1f, rate)
        cell("BER · UNC · CC", tv(8.5f, cSoft, mono = true).bind { text = "${ber()} · ${state.unc} · ${state.cc}" }, 1.4f)
        c.add(line(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)), top = 6)
        c.add(strip)
        if (look.details) {
            c.add(line(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            c.add(tv(7f, cMuted, mono = true).apply { isSingleLine = false; setPadding(dp(10), dp(4), dp(10), dp(4)) }
                .bind { text = detailLines().filterIndexed { i, _ -> i != 1 }.joinToString("\n") })
        }
        if (look.video) c.add(tv(7f, cSoft, condensed = true).apply {
            setBackgroundColor(0x59000000)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }.bind { text = state.video; setTextColor(if (state.videoBad) cRed else cSoft) })
        return c
    }

    private fun TextView.shadow0() = setShadowLayer(0f, 0f, 0f, 0)

    // ------------------------------------------------------------ C · gauges

    private fun gauges(): View {
        val c = vbox().apply { background = panelBg(); val p = dp(10); setPadding(p, p, p, p) }
        c.add(header(windowLabel = true))
        val row = hbox().apply { gravity = Gravity.CENTER }
        fun gauge(label: Int, color: Int, frac: () -> Float, value: () -> String, unit: String) {
            val cell = vbox().apply { gravity = Gravity.CENTER_HORIZONTAL }
            val size = dp(54 * sc)
            val f = FrameLayout(ctx)
            val g = CardGauge(ctx).apply { this.color = color }
            updates.add { g.fraction = frac() }
            f.addView(g, FrameLayout.LayoutParams(size, size))
            val mid = vbox().apply { gravity = Gravity.CENTER }
            mid.add(tv(11f, cText, mono = true).apply { gravity = Gravity.CENTER }.bind { text = value() }, wrap())
            mid.add(tv(7f, cMuted).apply { text = unit; gravity = Gravity.CENTER }, wrap())
            f.addView(mid, FrameLayout.LayoutParams(size, size))
            cell.add(f, wrap())
            cell.add(tv(7f, cMuted).apply { setText(label); letterSpacing = 0.08f }, wrap(), top = 2)
            row.add(cell, weight())
        }
        if (look.signal) {
            gauge(R.string.card_signal_short, cSig, { ((state.sig ?: 0.0) / 100).toFloat() }, { state.sig?.let { "%.0f".format(Locale.ROOT, it) } ?: "–" }, "%")
            gauge(R.string.card_snr_short, cSnr, { ((state.snr ?: 0.0) / 40).toFloat() }, { db(state.snr) }, "dB")
        }
        if (look.cpu) gauge(R.string.card_cpu_short, cCpu, { ((state.cpu ?: 0.0) / 100).toFloat() }, { state.cpu?.let { "%.0f".format(Locale.ROOT, it) } ?: "–" }, "%")
        if (look.rate) gauge(R.string.card_stream_short, cRate, {
            val top = maxOf(15e6, state.mux?.toDouble() ?: 0.0)
            ((state.rate ?: 0.0) / top).toFloat()
        }, { state.rate?.let { "%.1f".format(Locale.ROOT, it / 1e6) } ?: "–" }, "Mb/s")
        if (row.childCount > 0) c.add(row, top = 8)
        if (look.charts) {
            // one small chart under each gauge group: signal + SNR share theirs
            val charts = hbox(8)
            if (look.signal) charts.add(sig, weight(2f, dp(16 * sc)))
            if (look.cpu) charts.add(cpu, weight(1f, dp(16 * sc)))
            if (look.rate) charts.add(rate, weight(1f, dp(16 * sc)))
            if (charts.childCount > 0) c.add(charts, top = 6)
        }
        c.add(tv(7.5f, cMuted).bind { text = if (state.loading) "" else state.stream }, top = 7)
        if (look.video) c.add(tv(8f, cSoft).bind { text = state.video; setTextColor(if (state.videoBad) cRed else cSoft) }, top = 4)
        if (look.details) c.add(tv(7.5f, cMuted).apply { isSingleLine = false; setLineSpacing(d, 1f) }
            .bind { text = detailLines().take(2).joinToString("\n") }, top = 4)
        return c
    }

    /** Lock dot, tuner name (and stream), optionally the chart window as a pill. */
    private fun header(windowLabel: Boolean = false, withStream: Boolean = false): View {
        val h = hbox(7)
        h.add(dot(::lockColor), LinearLayout.LayoutParams(dp(8 * sc), dp(8 * sc)))
        if (withStream) {
            val col = vbox()
            col.add(tv(10f, cText, weight = 500).bind { text = nameOrLoading() })
            col.add(tv(7.5f, cMuted).bind { text = if (state.loading) "" else state.stream }, top = 1)
            h.add(col, weight())
        } else {
            h.add(tv(10f, cText, weight = 500).bind { text = nameOrLoading() }, weight())
        }
        if (windowLabel) {
            val label = windowText()
            h.add(tv(7.5f, cSoft).apply {
                text = if (withStream) ctx.getString(R.string.card_last, label) else label
                if (withStream) {
                    background = GradientDrawable().apply { setColor(0x14ffffff); cornerRadius = 10 * d }
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                }
            }, wrap())
        }
        return h
    }

    private fun windowText() = look.window.let { if (it % 60 == 0) "${it / 60} min" else "$it s" }

    // ------------------------------------------------------------ D · charts

    private fun charts(): View {
        val c = vbox().apply { background = panelBg(); val p = dp(10); setPadding(p, p, p, p) }
        c.add(header(windowLabel = true, withStream = true))
        fun block(label: Int, color: Int, value: TextView, sp: SparkView, hi: String, lo: String) {
            val b = vbox()
            val top = hbox(8)
            top.add(tv(7f, cMuted).apply { setText(label); letterSpacing = 0.08f }, weight())
            top.add(value.apply { setTextColor(color) }, wrap())
            b.add(top)
            if (look.charts) {
                val f = FrameLayout(ctx).apply {
                    background = GradientDrawable().apply { setColor(0x0affffff); setStroke(dp(1), 0x1fffffff) }
                }
                f.addView(sp, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                f.addView(tv(6f, cDim, mono = true).apply { text = hi }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(2), dp(3), 0) })
                f.addView(tv(6f, cDim, mono = true).apply { text = lo }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(3), dp(2)) })
                b.add(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46 * sc)), top = 3)
            }
            c.add(b, top = 8)
        }
        if (look.signal) block(R.string.t_signal_snr, cSig, tv(10.5f, cSig, mono = true).bind {
            text = pct(state.sig) + " · " + db(state.snr) + " dB"
        }, sig, "35 dB", "0")
        if (look.rate) block(R.string.t_stream_rate, cRate, tv(10.5f, cRate, mono = true).bind { text = mbit(state.rate) }, rate, "max", "0")
        if (look.cpu) block(R.string.t_cpu, cCpu, tv(10.5f, cCpu, mono = true).bind {
            text = pct(state.cpu) + (state.temp?.let { " · %.0f°C".format(Locale.ROOT, it) } ?: "")
        }, cpu, "100%", "0")
        if (look.details) {
            c.add(line(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)), top = 8)
            val grid = vbox(3)
            val cells: List<Pair<String, () -> String>> = listOf(
                ctx.getString(R.string.card_modulation) to { state.modulation ?: "–" },
                "FEC" to { state.fec ?: "–" },
                "GI" to { state.gi ?: "–" },
                ctx.getString(R.string.card_power) to { dbm() ?: "–" },
                "BER" to { ber() },
                "UNC · CC · TEI" to { "${state.unc} · ${state.cc} · ${state.tei}" },
                ctx.getString(R.string.card_clients) to { state.subs.toString() },
                "stats · gap" to { if (state.gapMs != null) "${state.statusMs ?: 0} · ${state.gapMs} ms" else "–" },
            )
            cells.chunked(2).forEach { pair ->
                val r = hbox(12)
                pair.forEach { (k, v) ->
                    val cell = hbox()
                    cell.add(tv(7f, cMuted, mono = true).apply { text = k }, weight())
                    cell.add(tv(7f, cSoft, mono = true).bind { text = v() }, wrap())
                    r.add(cell, weight())
                }
                grid.add(r)
            }
            c.add(grid, top = 6)
        }
        if (look.video) c.add(tv(8f, cSoft).bind { text = state.video; setTextColor(if (state.videoBad) cRed else cSoft) }, top = 6)
        return c
    }

    // ------------------------------------------------------------ E · OLED

    private fun oled(): View {
        val c = vbox().apply {
            background = panelBg()
            gravity = if (look.right) Gravity.END else Gravity.START
            val p = if (look.panel == Panel.NONE) 0 else dp(10)
            setPadding(p, p, p, p)
        }
        val g = if (look.right) Gravity.END else Gravity.START
        fun TextView.al() = apply { gravity = g }
        c.add(tv(7.5f, cMuted, weight = 300).al().apply { letterSpacing = 0.3f }.bind {
            val b = SpannableStringBuilder(if (state.loading) ctx.getString(R.string.loading) else "TUNER ${tunerNumber()} · ")
            if (!state.loading) {
                val s = b.length
                b.append(if (state.locked) "LOCK" else "NO LOCK")
                b.setSpan(ForegroundColorSpan(lockColor()), s, b.length, 0)
            }
            text = b
        })
        if (look.signal) {
            c.add(tv(23f, cText, weight = 100).al().bind {
                val b = SpannableStringBuilder(db(state.snr))
                val s = b.length
                b.append(" dB SNR")
                b.setSpan(ForegroundColorSpan(cMuted), s, b.length, 0)
                b.setSpan(RelativeSizeSpan(0.42f), s, b.length, 0)
                text = b
            }, top = 3)
            if (look.charts) c.add(sig, LinearLayout.LayoutParams(dp(165 * sc), dp(18 * sc)), top = 3)
            c.add(tv(8f, cMuted, weight = 300).al().bind { text = listOfNotNull(pct(state.sig), dbm()).joinToString("  ·  ") }, top = 2)
        }
        if (look.rate) c.add(tv(10f, cSoft, weight = 300).al().bind {
            val b = SpannableStringBuilder(state.rate?.let { "%.1f".format(Locale.ROOT, it / 1e6) } ?: "–")
            val s = b.length
            b.append(" Mb/s")
            b.setSpan(ForegroundColorSpan(cMuted), s, b.length, 0)
            text = b
        }, top = 8)
        if (look.cpu) c.add(tv(8f, cMuted, weight = 300).al().bind {
            text = "CPU " + pct(state.cpu) + (state.temp?.let { "  ·  %.0f °C".format(Locale.ROOT, it) } ?: "")
        }, top = 2)
        if (look.video) c.add(tv(7f, cMuted, weight = 300).al().bind { text = state.video; setTextColor(if (state.videoBad) cRed else cMuted) }, top = 8)
        if (look.details) c.add(tv(7f, cMuted, weight = 300).al().bind { text = errorsLine() }, top = 2)
        return c
    }

    // ------------------------------------------------------------ F · capsule

    private fun capsule(): View {
        val c = vbox(6).apply { gravity = if (look.right) Gravity.END else Gravity.START }
        val pill = hbox(10).apply {
            background = panelBg(stroke = false, radius = 999f)?.apply { setStroke(dp(2), (acc and 0xffffff) or 0x40000000) }
            setPadding(dp(7), dp(6), dp(15), dp(6))
        }
        val ringSize = dp(33 * sc)
        val ringBox = FrameLayout(ctx)
        val ring = OsdRing(ctx).apply { mode = Bar.LINE; color = cSig }
        updates.add { ring.fraction = ((state.sig ?: 0.0) / 100).toFloat(); ring.color = lockColor().takeIf { !state.locked } ?: cSig }
        ringBox.addView(ring, FrameLayout.LayoutParams(ringSize, ringSize))
        ringBox.addView(tv(9f, cSig, mono = true).apply { gravity = Gravity.CENTER }.bind {
            text = state.sig?.let { "%.0f".format(Locale.ROOT, it) } ?: "–"
        }, FrameLayout.LayoutParams(ringSize, ringSize))
        pill.add(ringBox, wrap())
        if (look.signal) pill.add(tv(8.5f, cSnr, mono = true).bind { text = db(state.snr) + " dB" }, wrap())
        if (look.charts && look.rate) pill.add(rate, LinearLayout.LayoutParams(dp(52 * sc), dp(15 * sc)))
        if (look.rate) pill.add(tv(8.5f, cRate, mono = true).bind { text = mbit(state.rate) }, wrap())
        if (look.cpu) pill.add(tv(8.5f, cMuted, mono = true).bind {
            val b = SpannableStringBuilder("CPU ")
            val s = b.length
            b.append(pct(state.cpu))
            b.setSpan(ForegroundColorSpan(cCpu), s, b.length, 0)
            text = b
        }, wrap())
        c.add(pill, wrap())
        fun soft(color: Int, mono: Boolean, f: TextView.() -> Unit) = tv(7f, color, mono = mono).apply {
            background = panelBg(stroke = false, radius = 999f)?.apply { alpha = 170 }
            setPadding(dp(9), dp(3), dp(9), dp(3))
        }.bind(f)
        if (look.video) c.add(soft(cSoft, false) { text = state.video; setTextColor(if (state.videoBad) cRed else cSoft) }, wrap())
        if (look.details) c.add(soft(cMuted, true) { text = errorsLine() }, wrap())
        return c
    }
}

/** Segment meter (Meter card): [fraction] of 20 segments lit, the first ones in [warn] when set. */
class CardMeter(ctx: Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var color = 0xffbdd293.toInt()
    var warn = 0
    private val paint = Paint()
    private val d = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val n = 20
        val gap = 2 * d
        val seg = (width - gap * (n - 1)) / n
        val lit = (fraction * n + 0.5f).toInt()
        for (i in 0 until n) {
            paint.color = when {
                i >= lit -> 0x1fffffff
                warn != 0 && i < 6 -> warn
                else -> color
            }
            val x = i * (seg + gap)
            c.drawRect(x, 0f, x + seg, height.toFloat(), paint)
        }
    }
}

/** 270° arc gauge (Gauges card). */
class CardGauge(ctx: Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var color = 0xffbdd293.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    private val d = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val stroke = 4 * d
        paint.strokeWidth = stroke
        val inset = stroke / 2 + d
        rect.set(inset, inset, width - inset, height - inset)
        paint.color = 0x24ffffff
        c.drawArc(rect, 135f, 270f, false, paint)
        if (fraction > 0f) {
            paint.color = color
            c.drawArc(rect, 135f, 270f * fraction, false, paint)
        }
    }
}
