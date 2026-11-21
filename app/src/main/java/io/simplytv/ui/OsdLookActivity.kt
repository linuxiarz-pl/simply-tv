package io.simplytv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.simplytv.R
import io.simplytv.osd.Bar
import io.simplytv.osd.Detail
import io.simplytv.osd.Font
import io.simplytv.osd.Osd
import io.simplytv.osd.OsdChip
import io.simplytv.osd.OsdData
import io.simplytv.osd.OsdLook
import io.simplytv.osd.OsdPrefs
import io.simplytv.osd.OsdStyle
import io.simplytv.osd.Panel
import java.text.DateFormat
import java.util.Date

/**
 * OSD appearance: every option of the selected OSD style in one list, and the OSD itself on
 * the right, re-rendered on every change (the same renderer as the player uses). Left/right
 * change a value, OK steps to the next one; each style keeps its own settings.
 */
class OsdLookActivity : LookActivity() {
    private lateinit var rows: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var host: FrameLayout
    private lateinit var bg: ImageView
    private lateinit var osd: Osd
    private var style = OsdStyle.CLASSIC
    private var look = OsdLook()
    private var light = false
    private var fullScreen = false

    /** One option: its values as text, the current index and what choosing an index does. */
    private class Opt(val title: String, val values: List<String>, val index: Int, val section: Int = 0, val pick: (Int) -> Unit)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_osd_look)
        OsdPrefs.migrate(this)
        rows = findViewById(R.id.look_rows)
        frame = findViewById(R.id.look_frame)
        host = findViewById(R.id.look_host)
        bg = findViewById(R.id.look_bg)
        osd = Osd(this, host) { view, _ -> view.setImageResource(R.drawable.ic_logo) }
        load()
        build(0)
        // sized after the columns are laid out (never from inside a layout pass)
        findViewById<View>(R.id.look_right).addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) frame.post { placePreview() }
        }
    }

    private fun load() {
        style = OsdPrefs.style(this)
        look = OsdPrefs.look(this, style)
    }

    private fun onOff(b: Boolean) = getString(if (b) R.string.on else R.string.off)

    private fun options(): List<Opt> {
        val styles = OsdStyle.entries
        val choice = OsdPrefs.choice(this)
        val auto = getString(R.string.osd_style_auto_value, getString(OsdStyle.forHome(Look.homeStyle(this).key).title))
        val l = look
        val list = ArrayList<Opt>()
        list += Opt(getString(R.string.osd_opt_style), listOf(auto) + styles.map { getString(it.title) },
            if (choice == OsdPrefs.AUTO) 0 else styles.indexOf(style) + 1, R.string.osd_sec_style) { i ->
            OsdPrefs.setChoice(this, if (i == 0) OsdPrefs.AUTO else styles[i - 1].key)
            load()
        }
        list += Opt(getString(R.string.osd_opt_detail),
            listOf(R.string.osd_detail_min, R.string.osd_detail_std, R.string.osd_detail_full).map(::getString),
            l.detail.ordinal) { look = look.copy(detail = Detail.entries[it]) }
        list += Opt(getString(R.string.osd_opt_size), OsdLook.SIZE_NAMES.toList(), l.size, R.string.osd_sec_text) { look = look.copy(size = it) }
        list += Opt(getString(R.string.osd_opt_font), listOf("Roboto", "Roboto Condensed", "Roboto Mono"), l.font.ordinal) { look = look.copy(font = Font.entries[it]) }
        list += Opt(getString(R.string.osd_opt_shadow), listOf(onOff(false), onOff(true)), if (l.shadow) 1 else 0) { look = look.copy(shadow = it == 1) }
        list += Opt(getString(R.string.osd_opt_gradient), listOf(onOff(false), onOff(true)), if (l.gradient) 1 else 0, R.string.osd_sec_background) { look = look.copy(gradient = it == 1) }
        list += Opt(getString(R.string.osd_opt_panel),
            listOf(R.string.osd_panel_none, R.string.osd_panel_translucent, R.string.osd_panel_solid).map(::getString),
            l.panel.ordinal) { look = look.copy(panel = Panel.entries[it]) }
        list += Opt(getString(R.string.osd_opt_opacity), OsdLook.OPACITIES.map { "$it %" },
            OsdLook.OPACITIES.indexOf(l.opacity).coerceAtLeast(0)) { look = look.copy(opacity = OsdLook.OPACITIES[it]) }
        list += Opt(getString(R.string.osd_opt_logo), listOf(onOff(false), onOff(true)), if (l.logo) 1 else 0, R.string.osd_sec_elements) { look = look.copy(logo = it == 1) }
        list += Opt(getString(R.string.osd_opt_tech), listOf(onOff(false), onOff(true)), if (l.tech) 1 else 0) { look = look.copy(tech = it == 1) }
        list += Opt(getString(R.string.osd_opt_desc), listOf(onOff(false), onOff(true)), if (l.desc) 1 else 0) { look = look.copy(desc = it == 1) }
        list += Opt(getString(R.string.osd_opt_clock), listOf(onOff(false), onOff(true)), if (l.clock) 1 else 0) { look = look.copy(clock = it == 1) }
        list += Opt(getString(R.string.osd_opt_bar),
            listOf(R.string.osd_bar_line, R.string.osd_bar_thick, R.string.osd_bar_segments, R.string.osd_bar_hidden).map(::getString),
            l.bar.ordinal) { look = look.copy(bar = Bar.entries[it]) }
        if (style.extraName != 0) {
            list += Opt(getString(style.extraName), listOf(onOff(false), onOff(true)), if (l.extra) 1 else 0) { look = look.copy(extra = it == 1) }
        }
        list += Opt(getString(R.string.osd_opt_position), listOf(getString(R.string.personal_bottom), getString(R.string.personal_top)),
            if (l.top) 1 else 0, R.string.osd_sec_layout) { look = look.copy(top = it == 1) }
        list += Opt(getString(R.string.osd_opt_width), OsdLook.WIDTHS.map { "$it %" },
            OsdLook.WIDTHS.indexOf(l.width).coerceAtLeast(0)) { look = look.copy(width = OsdLook.WIDTHS[it]) }
        list += Opt(getString(R.string.osd_opt_margin), OsdLook.MARGINS.map { "$it dp" },
            OsdLook.MARGINS.indexOf(l.margin).coerceAtLeast(0)) { look = look.copy(margin = OsdLook.MARGINS[it]) }
        list += Opt(getString(R.string.osd_opt_radius), OsdLook.RADII.map { "$it dp" },
            OsdLook.RADII.indexOf(l.radius).coerceAtLeast(0)) { look = look.copy(radius = OsdLook.RADII[it]) }
        list += Opt(getString(R.string.osd_opt_bg), listOf(getString(R.string.osd_bg_dark), getString(R.string.osd_bg_light)),
            if (light) 1 else 0) { light = it == 1 }
        return list
    }

    /** (Re)builds the rows; [focus] is the row index to focus afterwards. */
    private fun build(focus: Int) {
        rows.removeAllViews()
        val opts = options()
        var focusView: View? = null
        opts.forEachIndexed { i, o ->
            if (o.section != 0) rows.addView(header(o.section))
            val row = optionRow(o, i)
            rows.addView(row)
            if (i == focus) focusView = row
        }
        rows.addView(actionRow(getString(R.string.osd_preview_full)) { setFullScreen(true) })
        rows.addView(actionRow(getString(R.string.osd_reset, getString(style.title))) {
            OsdPrefs.reset(this, style)
            look = OsdPrefs.look(this, style)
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

    private fun optionRow(o: Opt, index: Int): View {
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
            setTextColor(Look.color(this@OsdLookActivity))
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
            if (index > 0) OsdPrefs.save(this, style, look)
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

    /** Draws the OSD with sample data, exactly as the player would. */
    private fun render() {
        findViewById<TextView>(R.id.look_note).text = getString(style.title) +
            if (OsdPrefs.choice(this) == OsdPrefs.AUTO) "  ·  " + getString(Look.homeStyle(this).name) else ""
        findViewById<TextView>(R.id.look_style_desc).setText(style.desc)
        bg.setImageResource(if (light) R.drawable.osd_preview_day else R.drawable.osd_preview_dusk)
        osd.setStyle(style, look)
        osd.bind(OsdData(
            number = "3",
            name = getString(R.string.osd_sample_name),
            title = getString(R.string.osd_sample_title),
            time = "19:30–20:00",
            desc = getString(R.string.osd_sample_desc),
            prev = "19:15  " + getString(R.string.osd_sample_prev),
            next = "20:00  " + getString(R.string.osd_sample_next),
            later = "20:10  " + getString(R.string.osd_sample_later),
            up = "2  " + getString(R.string.osd_sample_up),
            down = "4  " + getString(R.string.osd_sample_down),
        ))
        osd.setProgress(0.4f, getString(R.string.osd_left, 18))
        val now = Date()
        osd.setClock(DateFormat.getTimeInstance(DateFormat.SHORT).format(now), android.text.format.DateFormat.format("EEE d MMM", now).toString())
        val text = getColor(R.color.text)
        osd.setChips(listOf(
            OsdChip("Full HD  1920×1080 50 fps", text),
            OsdChip("AC-3 5.1", text),
            OsdChip("SNR 31 dB", getColor(R.color.green)),
            OsdChip("8.4 Mb/s", getColor(R.color.blue)),
        ))
        frame.post { placePreview() }
    }

    /** The preview is a screen-sized OSD, scaled into the right column (or full screen). */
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

    /** Full screen: the hidden list gets no keys; BACK or OK returns to the settings. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!fullScreen) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && event.keyCode in intArrayOf(
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) {
            setFullScreen(false)
        }
        return true
    }
}
