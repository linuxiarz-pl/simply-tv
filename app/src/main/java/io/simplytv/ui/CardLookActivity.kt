package io.simplytv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.simplytv.R
import io.simplytv.card.CardLook
import io.simplytv.card.CardPrefs
import io.simplytv.card.CardStyle
import io.simplytv.card.TunerCard
import io.simplytv.osd.OsdPrefs
import io.simplytv.osd.Panel
import kotlin.math.sin

/**
 * Tuner card appearance: every option of the selected card style in one list, and the card
 * itself on the right with sample values (the same renderer as the player uses). Left/right
 * change a value, OK steps to the next one; each style keeps its own settings.
 */
class CardLookActivity : LookActivity() {
    private lateinit var rows: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var host: FrameLayout
    private lateinit var bg: ImageView
    private lateinit var card: TunerCard
    private var style = CardStyle.CLASSIC
    private var look = CardLook()
    private var light = false
    private var fullScreen = false

    private class Opt(val title: String, val values: List<String>, val index: Int, val section: Int = 0, val pick: (Int) -> Unit)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_osd_look)
        CardPrefs.migrate(this)
        findViewById<TextView>(R.id.look_title).setText(R.string.card_look)
        findViewById<TextView>(R.id.look_hint).setText(R.string.card_look_hint)
        rows = findViewById(R.id.look_rows)
        frame = findViewById(R.id.look_frame)
        host = findViewById(R.id.look_host)
        bg = findViewById(R.id.look_bg)
        card = TunerCard(this, host)
        sample()
        load()
        build(0)
        findViewById<View>(R.id.look_right).addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) frame.post { placePreview() }
        }
    }

    private fun load() {
        style = CardPrefs.style(this)
        look = CardPrefs.look(this, style)
    }

    private fun onOff(b: Boolean) = getString(if (b) R.string.on else R.string.off)
    private fun bool(title: Int, v: Boolean, section: Int = 0, set: (Boolean) -> Unit) =
        Opt(getString(title), listOf(onOff(false), onOff(true)), if (v) 1 else 0, section) { set(it == 1) }

    private fun options(): List<Opt> {
        val styles = CardStyle.entries
        val choice = CardPrefs.choice(this)
        val auto = getString(R.string.osd_style_auto_value, getString(CardStyle.forOsd(OsdPrefs.style(this)).title))
        val l = look
        val list = ArrayList<Opt>()
        list += Opt(getString(R.string.card_opt_style), listOf(auto) + styles.map { getString(it.title) },
            if (choice == CardPrefs.AUTO) 0 else styles.indexOf(style) + 1, R.string.osd_sec_style) { i ->
            CardPrefs.setChoice(this, if (i == 0) CardPrefs.AUTO else styles[i - 1].key)
            load()
        }
        list += bool(R.string.card_opt_signal, l.signal, R.string.osd_sec_elements) { look = look.copy(signal = it) }
        list += bool(R.string.card_opt_cpu, l.cpu) { look = look.copy(cpu = it) }
        list += bool(R.string.card_opt_rate, l.rate) { look = look.copy(rate = it) }
        list += bool(R.string.card_opt_video, l.video) { look = look.copy(video = it) }
        list += bool(R.string.card_opt_details, l.details) { look = look.copy(details = it) }
        list += bool(R.string.card_opt_charts, l.charts) { look = look.copy(charts = it) }
        list += Opt(getString(R.string.card_opt_window), CardLook.WINDOWS.map { if (it % 60 == 0) "${it / 60} min" else "$it s" },
            CardLook.WINDOWS.indexOf(l.window).coerceAtLeast(0)) { look = look.copy(window = CardLook.WINDOWS[it]) }
        list += Opt(getString(R.string.osd_opt_panel),
            listOf(R.string.osd_panel_none, R.string.osd_panel_translucent, R.string.osd_panel_solid).map(::getString),
            l.panel.ordinal, R.string.osd_sec_background) { look = look.copy(panel = Panel.entries[it]) }
        list += Opt(getString(R.string.osd_opt_opacity), CardLook.OPACITIES.map { "$it %" },
            CardLook.OPACITIES.indexOf(l.opacity).coerceAtLeast(0)) { look = look.copy(opacity = CardLook.OPACITIES[it]) }
        list += Opt(getString(R.string.osd_opt_size), CardLook.SIZE_NAMES.toList(), l.size, R.string.osd_sec_text) { look = look.copy(size = it) }
        list += Opt(getString(R.string.card_opt_palette),
            listOf(R.string.personal_palette_original, R.string.personal_palette_warm, R.string.personal_palette_mono).map(::getString),
            l.palette) { look = look.copy(palette = it) }
        list += Opt(getString(R.string.card_opt_accent),
            listOf(R.string.card_accent_app, R.string.card_accent_coral, R.string.card_accent_gold, R.string.card_accent_teal, R.string.card_accent_blue).map(::getString),
            l.accent) { look = look.copy(accent = it) }
        list += Opt(getString(R.string.osd_opt_position),
            listOf(R.string.card_corner_tr, R.string.card_corner_tl, R.string.card_corner_br, R.string.card_corner_bl).map(::getString),
            l.corner, R.string.osd_sec_layout) { look = look.copy(corner = it) }
        list += Opt(getString(R.string.osd_opt_width),
            listOf(R.string.card_width_narrow, R.string.card_width_normal, R.string.card_width_wide).map(::getString),
            l.width) { look = look.copy(width = it) }
        list += Opt(getString(R.string.osd_opt_radius), CardLook.RADII.map { "$it dp" },
            CardLook.RADII.indexOf(l.radius).coerceAtLeast(0)) { look = look.copy(radius = CardLook.RADII[it]) }
        list += Opt(getString(R.string.osd_opt_bg), listOf(getString(R.string.osd_bg_dark), getString(R.string.osd_bg_light)),
            if (light) 1 else 0) { light = it == 1 }
        return list
    }

    private fun build(focus: Int) {
        rows.removeAllViews()
        val opts = options()
        var focusView: View? = null
        opts.forEachIndexed { i, o ->
            if (o.section != 0) rows.addView(header(o.section))
            val row = optionRow(o, i, i == opts.lastIndex)
            rows.addView(row)
            if (i == focus) focusView = row
        }
        rows.addView(actionRow(getString(R.string.osd_preview_full)) { setFullScreen(true) })
        rows.addView(actionRow(getString(R.string.osd_reset, getString(style.title))) {
            CardPrefs.reset(this, style)
            look = CardPrefs.look(this, style)
            build(0)
        })
        (focusView ?: rows.getChildAt(1))?.requestFocus()
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun header(title: Int) = TextView(this, null, 0, R.style.OsdLabel).apply {
        setText(title)
        setPadding(dp(10), dp(14), 0, dp(4))
    }

    private fun optionRow(o: Opt, index: Int, previewOnly: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.setting_row)
            isFocusable = true
            isClickable = true
            setPadding(dp(12), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(3) }
        }
        val label = TextView(this).apply {
            text = o.title
            textSize = 14f
            setTextColor(getColor(R.color.text))
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun arrow(t: String) = TextView(this).apply {
            text = t
            textSize = 12f
            setTextColor(Look.color(this@CardLookActivity))
            visibility = View.INVISIBLE
        }
        val left = arrow("◂")
        val right = arrow("▸")
        val value = TextView(this).apply {
            text = o.values[o.index.coerceIn(0, o.values.lastIndex)]
            textSize = 13f
            setTextColor(getColor(R.color.text_soft))
            gravity = android.view.Gravity.CENTER
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(label)
        row.addView(left)
        row.addView(value)
        row.addView(right)
        row.setOnFocusChangeListener { _, has ->
            left.visibility = if (has) View.VISIBLE else View.INVISIBLE
            right.visibility = if (has) View.VISIBLE else View.INVISIBLE
        }
        fun step(delta: Int) {
            val n = o.values.size
            o.pick(((o.index + delta) % n + n) % n)
            if (index > 0 && !previewOnly) CardPrefs.save(this, style, look)
            build(index)
        }
        row.setOnClickListener { step(1) }
        row.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { step(-1); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { step(1); true }
                else -> false
            }
        }
        return row
    }

    private fun actionRow(title: String, click: () -> Unit) = TextView(this).apply {
        text = title
        textSize = 14f
        setTextColor(getColor(R.color.text_soft))
        gravity = android.view.Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.setting_row)
        isFocusable = true
        isClickable = true
        setPadding(dp(12), 0, dp(12), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(10) }
        setOnClickListener { click() }
    }

    /** Sample tuner values and a few minutes of chart history. */
    private fun sample() {
        card.state.apply {
            loading = false
            locked = true
            name = "DVB-T2 #0 · Si2168"
            stream = "MUX 3 · 538 MHz · 8 MHz · DVB-T2"
            sig = 78.0; snr = 31.0; dbm = -54.2
            cpu = 12.0; proc = 3.4; temp = 52.0
            rate = 8.4e6; mux = 24_100_000L
            video = "1920x1080 50fps · 50/s · buf 2.1s · h264"
            modulation = "256-QAM"; fec = "2/3"; gi = "1/128"
            ber = 2.1e-6; unc = 0; cc = 0; tei = 0; subs = 2
            statusMs = 12; gapMs = 40
        }
    }

    private fun fillCharts() {
        card.sig.clear(); card.cpu.clear(); card.rate.clear()
        val now = System.currentTimeMillis() / 1000
        val n = look.window / 2
        for (i in 0..n) {
            val t = now - look.window + i * 2L
            val x = i.toDouble()
            card.sig.add(t, (30.5 + 1.5 * sin(x / 9 + 1.4) + 0.6 * sin(x * 1.7)).toFloat(), (77 + 3 * sin(x / 11) + sin(x * 1.3)).toFloat())
            card.cpu.add(t, (12 + 6 * sin(x / 7 + 2.1) + 2 * sin(x * 1.9)).toFloat(), (3.4 + sin(x / 5)).toFloat())
            card.rate.add(t, ((8.4 + 1.6 * sin(x / 6 + 3.3) + 0.5 * sin(x * 2.3)) * 1e6).toFloat())
        }
    }

    private fun render() {
        findViewById<TextView>(R.id.look_note).text = getString(style.title) +
            if (CardPrefs.choice(this) == CardPrefs.AUTO) "  ·  " + getString(R.string.osd_look) + ": " + getString(OsdPrefs.style(this).title) else ""
        findViewById<TextView>(R.id.look_style_desc).setText(style.desc)
        bg.setImageResource(if (light) R.drawable.osd_preview_day else R.drawable.osd_preview_dusk)
        card.apply(style, look)
        fillCharts()
        frame.post { placePreview() }
    }

    private fun placePreview() {
        val dm = resources.displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels
        host.layoutParams = (host.layoutParams as FrameLayout.LayoutParams).apply { width = sw; height = sh }
        host.pivotX = 0f
        host.pivotY = 0f
        val right = findViewById<View>(R.id.look_right)
        val desc = findViewById<View>(R.id.look_style_desc)
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        if (fullScreen) {
            lp.width = sw; lp.height = sh; lp.leftMargin = 0; lp.topMargin = 0
            host.scaleX = 1f; host.scaleY = 1f
        } else {
            if (right.width == 0) return
            val w = right.width - right.paddingLeft - right.paddingRight
            val scale = w.toFloat() / sw
            lp.width = w
            lp.height = (sh * scale).toInt()
            lp.leftMargin = right.left + right.paddingLeft
            lp.topMargin = desc.bottom + dp(12)
            host.scaleX = scale
            host.scaleY = scale
        }
        frame.layoutParams = lp
    }

    private fun setFullScreen(on: Boolean) {
        fullScreen = on
        findViewById<View>(R.id.look_left).visibility = if (on) View.INVISIBLE else View.VISIBLE
        frame.post { placePreview() }
        if (!on) rows.getChildAt(1)?.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!fullScreen) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && event.keyCode in intArrayOf(
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) {
            setFullScreen(false)
        }
        return true
    }
}
