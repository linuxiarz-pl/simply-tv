package io.simplytv.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import io.simplytv.AutoStart
import io.simplytv.Prefs
import io.simplytv.R
import io.simplytv.ServerConfig

/**
 * Settings: OSD, player, start-up and servers. Rows on the right; the left column explains
 * the highlighted row, so the list stays short enough for a TV screen.
 */
class SettingsActivity : LookActivity() {
    /** Refreshes the value shown on each row (after changes, on return from other screens). */
    private val refreshers = ArrayList<() -> Unit>()
    private lateinit var rows: LinearLayout
    private lateinit var hint: TextView
    private var first: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        rows = findViewById(R.id.rows)
        hint = findViewById(R.id.hint)

        section(R.string.set_sec_osd)
        toggle(R.drawable.ic_info, R.string.set_osd_zap, R.string.set_osd_zap_desc, "osd_on_zap", true)
        choice(
            R.drawable.ic_guide, R.string.set_osd_seconds, R.string.set_osd_seconds_desc,
            value = { getString(R.string.set_seconds, Prefs.osdSeconds(this)) },
        ) {
            val opts = Prefs.OSD_SECONDS
            val cur = opts.indexOf(Prefs.osdSeconds(this))
            Prefs.set(this, "osd_seconds", opts[(cur + 1) % opts.size])
        }
        toggle(R.drawable.ic_antenna, R.string.set_osd_tech, R.string.set_osd_tech_desc, "osd_tech", true)
        toggle(R.drawable.ic_recordings, R.string.set_osd_desc, R.string.set_osd_desc_desc, "osd_desc", true)

        row(R.drawable.ic_info, getString(R.string.personal_osd), getString(R.string.personal_osd_entry_desc),
            value = { getString(R.string.set_choose) to null }) {
            openPersonalization("osd")
        }

        section(R.string.set_sec_player)
        toggle(R.drawable.ic_antenna, R.string.set_tuner_card, R.string.set_tuner_card_desc, "tuner_info", false)
        toggle(R.drawable.ic_tv, R.string.tunneling, R.string.set_tunneling_desc, "tunneling", true)

        row(R.drawable.ic_antenna, getString(R.string.personal_card), getString(R.string.personal_card_entry_desc),
            value = { getString(R.string.set_choose) to null }) {
            openPersonalization("card")
        }

        section(R.string.personal_remote)
        row(R.drawable.ic_settings, getString(R.string.personal_remote_settings), getString(R.string.personal_remote_entry_desc),
            value = { getString(R.string.set_choose) to null }) {
            openPersonalization("remote")
        }

        section(R.string.set_sec_look)
        row(
            R.drawable.ic_tv, getString(R.string.set_home_style), getString(R.string.set_home_style_desc),
            value = { getString(Look.homeStyle(this).name) to null },
        ) { showHomeStylePicker() }
        toggle(R.drawable.ic_tv, R.string.set_previews_enabled,
            R.string.set_previews_enabled_desc, "home_live_previews", true)
        toggle(R.drawable.ic_tv, R.string.set_preview_sound,
            R.string.set_preview_sound_desc, "home_preview_sound", false)
        row(
            R.drawable.ic_settings, getString(R.string.set_accent), getString(R.string.set_accent_desc),
            value = { getString(Look.accent(this).name) to null },
            swatch = true,
        ) {
            val i = Look.ACCENTS.indexOf(Look.accent(this))
            Look.setAccent(this, Look.ACCENTS[(i + 1) % Look.ACCENTS.size])
            rebuild()
        }
        row(
            R.drawable.ic_tv, getString(R.string.set_scale), getString(R.string.set_scale_desc),
            value = { "${Look.scale(this)} %" to null },
        ) {
            val s = Look.SCALES
            val i = s.indexOf(Look.scale(this)).coerceAtLeast(0)
            Look.setScale(this, s[(i + 1) % s.size])
            rebuild()
        }
        row(
            R.drawable.ic_info, getString(R.string.set_lang), getString(R.string.set_lang_desc),
            value = { getString(Look.LANGUAGES.first { it.first == Look.language(this) }.second) to null },
        ) {
            val l = Look.LANGUAGES
            val i = l.indexOfFirst { it.first == Look.language(this) }
            Look.setLanguage(this, l[(i + 1) % l.size].first)
            rebuild()
        }

        section(R.string.set_sec_start)
        row(
            R.drawable.ic_play, getString(R.string.autostart), getString(R.string.set_autostart_desc),
            value = {
                val on = AutoStart.enabled(this)
                (if (!on) getString(R.string.off) else if (AutoStart.allowed(this)) getString(R.string.on) else getString(R.string.autostart_needs_permission)) to on
            },
        ) { toggleAutostart() }

        section(R.string.set_sec_servers)
        row(
            R.drawable.ic_server, getString(R.string.set_servers), getString(R.string.set_servers_desc),
            value = {
                val all = ServerConfig.all(this)
                val active = ServerConfig.load(this)
                (if (all.isEmpty()) "–" else active.label + if (all.size > 1) "  +${all.size - 1}" else "") to null
            },
        ) { startActivity(Intent(this, ServersActivity::class.java)) }

        section(R.string.set_sec_about)
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
        row(R.drawable.ic_info, getString(R.string.set_version), "simply-tv $version", value = { version to null }, click = null)

        val focus = savedInstanceState?.getInt("focus", -1) ?: intent.getIntExtra("focus", -1)
        (rows.getChildAt(focus)?.takeIf { it.isFocusable } ?: first)?.requestFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("focus", rows.indexOfChild(rows.findFocus()?.let { f -> generateSequence(f) { it.parent as? View }.firstOrNull { it.parent === rows } }))
    }

    /**
     * The stock AlertDialog single-choice list can push its negative button outside the
     * visible TV area when the user has many home styles or a larger interface scale.
     * Only the list scrolls; the title and Cancel button stay in a fixed footer.
     */
    /** Name, a "live video" tag where the style opens streams, and a one-line description. */
    private fun styleLabel(style: Look.HomeStyle): CharSequence {
        val b = android.text.SpannableStringBuilder(getString(style.name))
        if (!Look.available(this, style)) {
            // tvheadend: listed so the user knows it exists, but it cannot be chosen
            val start = b.length
            b.append("   ").append(getString(R.string.style_needs_simply))
            b.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.muted)), start, b.length, 0)
            b.setSpan(android.text.style.RelativeSizeSpan(0.62f), start, b.length, 0)
        } else if (style.live) {
            val start = b.length
            b.append("   ").append(getString(R.string.style_live_tag))
            b.setSpan(android.text.style.ForegroundColorSpan(Look.color(this)), start, b.length, 0)
            b.setSpan(android.text.style.RelativeSizeSpan(0.62f), start, b.length, 0)
        }
        val start = b.length
        b.append("\n").append(getString(style.desc))
        b.setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.muted)), start, b.length, 0)
        b.setSpan(android.text.style.RelativeSizeSpan(0.72f), start, b.length, 0)
        return b
    }

    private fun showHomeStylePicker() {
        val styles = Look.HOME_STYLES
        val current = styles.indexOfFirst { it.key == Look.homeStyle(this).key }.coerceAtLeast(0)
        val dialog = Dialog(this, android.R.style.Theme_Material_Dialog_Alert)

        val heading = TextView(this).apply {
            setText(R.string.set_home_style)
            setTextAppearance(android.R.style.TextAppearance_Material_Title)
            setPadding(dp(8), dp(4), dp(8), dp(12))
        }
        val list = ListView(this).apply {
            id = View.generateViewId()
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = object : ArrayAdapter<CharSequence>(
                this@SettingsActivity,
                android.R.layout.simple_list_item_single_choice,
                styles.map { styleLabel(it) },
            ) {
                // styles the active server cannot show (simply-dvb only on a tvheadend) are greyed out
                override fun areAllItemsEnabled() = styles.all { Look.available(this@SettingsActivity, it) }
                override fun isEnabled(position: Int) = Look.available(this@SettingsActivity, styles[position])
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    super.getView(position, convertView, parent).apply { alpha = if (isEnabled(position)) 1f else 0.4f }
            }
            setItemChecked(current, true)
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            setOnItemClickListener { _, _, position, _ ->
                dialog.dismiss()
                if (position != current && Look.available(this@SettingsActivity, styles[position])) {
                    Look.setHomeStyle(this@SettingsActivity, styles[position])
                    rebuild()
                }
            }
        }
        val cancel = Button(this).apply {
            id = View.generateViewId()
            setText(R.string.cancel)
            minWidth = dp(112)
            minHeight = dp(48)
            setOnClickListener { dialog.dismiss() }
        }
        // Let DPAD_DOWN reach Cancel after the final list item, and DPAD_UP return.
        list.nextFocusDownId = cancel.id
        cancel.nextFocusUpId = list.id
        val footer = LinearLayout(this).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(4), 0)
            addView(cancel, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(heading, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            // ListView gets only the remaining height; never measure it at full content height.
            addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
            addView(View(this@SettingsActivity).apply {
                setBackgroundColor(getColor(R.color.line))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1),
            ))
            addView(footer, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }

        dialog.setContentView(panel)
        dialog.show()
        val display = resources.displayMetrics
        // Size against actual pixels, not a fixed number of visible rows: TV UI scales vary.
        val width = minOf((display.widthPixels * 0.86f).toInt(), dp(680))
        val height = minOf((display.heightPixels * 0.82f).toInt(), dp(610))
        dialog.window?.setLayout(width, height)
        list.post {
            list.setSelection(current)
            list.requestFocus()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    /** Applies a new look right away; the focus stays on the changed row. */
    private fun rebuild() = recreate()

    override fun onResume() {
        super.onResume()
        refreshers.forEach { it() }
    }

    private fun section(title: Int) {
        val d = resources.displayMetrics.density
        val tv = TextView(this, null, 0, R.style.OsdLabel).apply {
            setText(title)
            setPadding((4 * d).toInt(), ((if (rows.childCount == 0) 0 else 22) * d).toInt(), 0, (4 * d).toInt())
        }
        rows.addView(tv)
    }

    private fun toggle(icon: Int, title: Int, desc: Int, key: String, def: Boolean) =
        row(icon, getString(title), getString(desc), value = {
            val on = Prefs.bool(this, key, def)
            getString(if (on) R.string.on else R.string.off) to on
        }) { Prefs.set(this, key, !Prefs.bool(this, key, def)) }

    private fun choice(icon: Int, title: Int, desc: Int, value: () -> String, click: () -> Unit) =
        row(icon, getString(title), getString(desc), value = { value() to null }, click = click)

    /**
     * Adds a row. `value` returns the text on the right and whether it is a switch
     * (true / false: green / grey pill, null: plain value).
     */
    private fun row(icon: Int, title: String, desc: String, value: () -> Pair<String, Boolean?>, swatch: Boolean = false, click: (() -> Unit)?) {
        val v = LayoutInflater.from(this).inflate(R.layout.setting_row, rows, false)
        v.findViewById<ImageView>(R.id.s_icon).setImageResource(icon)
        v.findViewById<TextView>(R.id.s_title).text = title
        // the description is shown in the left column for the highlighted row
        v.findViewById<TextView>(R.id.s_desc).visibility = View.GONE
        val valueView = v.findViewById<TextView>(R.id.s_value)
        val refresh = {
            val (text, on) = value()
            valueView.text = text
            when (on) {
                true -> {
                    valueView.setBackgroundResource(R.drawable.pill_on)
                    valueView.setTextColor(getColor(R.color.green))
                }
                false -> {
                    valueView.setBackgroundResource(R.drawable.pill_off)
                    valueView.setTextColor(getColor(R.color.muted))
                }
                null -> if (swatch) {
                    valueView.setBackgroundResource(R.drawable.pill_active)
                    valueView.setTextColor(Look.color(this))
                } else {
                    valueView.background = null
                    valueView.setTextColor(getColor(R.color.muted))
                }
            }
        }
        refresh()
        refreshers.add(refresh)
        v.setOnFocusChangeListener { _, has ->
            if (has) {
                hint.text = desc
                // keep the section header of the first row visible when scrolling up
                if (rows.indexOfChild(v) <= 1) findViewById<View>(R.id.scroll).scrollTo(0, 0)
            }
        }
        if (click != null) {
            v.setOnClickListener {
                click()
                refresh()
            }
        } else {
            v.isClickable = false
        }
        rows.addView(v)
        if (first == null) first = v
    }

    private fun openPersonalization(page: String) {
        startActivity(Intent(this, PersonalizationActivity::class.java).putExtra("page", page))
    }

    private fun toggleAutostart() {
        val on = !AutoStart.enabled(this)
        AutoStart.setEnabled(this, on)
        if (on && !AutoStart.allowed(this)) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.autostart)
                .setMessage(getString(R.string.autostart_permission, packageName))
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    if (!AutoStart.requestPermission(this)) {
                        Toast.makeText(this, getString(R.string.autostart_no_settings), Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }
}
