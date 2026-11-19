package io.simplytv.ui

import android.app.AlertDialog
import android.app.Dialog
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import io.simplytv.Customization as Cfg
import io.simplytv.Prefs
import io.simplytv.R

/** TV-remote friendly submenus: one configurable property per focusable row. */
class PersonalizationActivity : LookActivity() {
    private lateinit var rows: LinearLayout
    private lateinit var hint: TextView
    private val refreshers = ArrayList<() -> Unit>()
    private var first: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        rows = findViewById(R.id.rows)
        hint = findViewById(R.id.hint)
        when (intent.getStringExtra("page")) {
            "osd" -> osdSettings()
            "card" -> cardSettings()
            "remote" -> remoteSettings()
            else -> { finish(); return }
        }
        val index = savedInstanceState?.getInt("focus", -1) ?: -1
        (rows.getChildAt(index)?.takeIf { it.isFocusable } ?: first)?.requestFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val selected = rows.findFocus()
        val direct = selected?.let { focus ->
            generateSequence(focus) { it.parent as? View }.firstOrNull { it.parent === rows }
        }
        outState.putInt("focus", rows.indexOfChild(direct))
    }

    private fun osdSettings() {
        title(R.string.personal_osd)
        option(R.string.personal_osd_mode, R.string.personal_osd_mode_desc, "personal_osd_mode", Cfg.OSD_MODES, Cfg::osdMode) {
            when (it) {
                Cfg.OSD_MINIMAL -> getString(R.string.personal_osd_minimal)
                Cfg.OSD_STANDARD -> getString(R.string.personal_osd_standard)
                else -> getString(R.string.personal_osd_expanded)
            }
        }
        option(R.string.personal_opacity, R.string.personal_osd_opacity_desc, "personal_osd_opacity", Cfg.OSD_OPACITIES, Cfg::osdOpacity) { "$it %" }
        option(R.string.personal_osd_width, R.string.personal_osd_width_desc, "personal_osd_width", Cfg.OSD_WIDTHS, Cfg::osdWidth) { "$it %" }
        option(R.string.personal_osd_position, R.string.personal_osd_position_desc, "personal_osd_position", Cfg.OSD_POSITIONS, Cfg::osdPosition) {
            getString(if (it == 0) R.string.personal_bottom else R.string.personal_top)
        }
        option(R.string.personal_osd_padding, R.string.personal_osd_padding_desc, "personal_osd_padding", Cfg.OSD_PADDINGS, Cfg::osdPadding) { "$it dp" }
        option(R.string.personal_osd_gap, R.string.personal_osd_gap_desc, "personal_osd_gap", Cfg.OSD_GAPS, Cfg::osdGap) { "$it dp" }
        option(R.string.personal_osd_title, R.string.personal_osd_title_desc, "personal_osd_title", Cfg.OSD_TITLES, Cfg::osdTitle) { "$it sp" }
        option(R.string.personal_osd_epg, R.string.personal_osd_epg_desc, "personal_osd_epg", Cfg.OSD_EPG_SIZES, Cfg::osdEpgSize) { "$it sp" }
        toggle(R.string.personal_osd_clock, R.string.personal_osd_clock_desc, "personal_osd_clock", true)
        toggle(R.string.personal_osd_later, R.string.personal_osd_later_desc, "personal_osd_later", true)
        reset(R.string.personal_osd) { Cfg.resetOsd(this) }
    }

    private fun cardSettings() {
        title(R.string.personal_card)
        option(R.string.personal_card_window, R.string.personal_card_window_desc, "personal_card_window", Cfg.CARD_WINDOWS, Cfg::cardWindow) { getString(R.string.personal_seconds, it) }
        option(R.string.personal_card_width, R.string.personal_card_width_desc, "personal_card_width", Cfg.CARD_WIDTHS, Cfg::cardWidth) { "$it dp" }
        option(R.string.personal_opacity, R.string.personal_card_opacity_desc, "personal_card_opacity", Cfg.CARD_OPACITIES, Cfg::cardOpacity) { "$it %" }
        option(R.string.personal_card_palette, R.string.personal_card_palette_desc, "personal_card_palette", Cfg.CARD_PALETTES, Cfg::cardPalette) {
            getString(when (it) {
                1 -> R.string.personal_palette_warm
                2 -> R.string.personal_palette_mono
                else -> R.string.personal_palette_original
            })
        }
        toggle(R.string.personal_card_signal, R.string.personal_card_signal_desc, "personal_card_signal", true)
        toggle(R.string.personal_card_cpu, R.string.personal_card_cpu_desc, "personal_card_cpu", true)
        toggle(R.string.personal_card_rate, R.string.personal_card_rate_desc, "personal_card_rate", true)
        toggle(R.string.personal_card_video, R.string.personal_card_video_desc, "personal_card_video", true)
        toggle(R.string.personal_card_details, R.string.personal_card_details_desc, "personal_card_details", true)
        reset(R.string.personal_card) { Cfg.resetCard(this) }
    }

    private fun remoteSettings() {
        title(R.string.personal_remote)
        binding(R.string.personal_long_ok, R.string.personal_long_ok_desc, Cfg.LONG_OK, Cfg.LONG_ACTIONS)
        binding(R.string.personal_long_left, R.string.personal_long_left_desc, Cfg.LONG_LEFT, Cfg.LONG_ACTIONS)
        binding(R.string.personal_long_right, R.string.personal_long_right_desc, Cfg.LONG_RIGHT, Cfg.LONG_ACTIONS)
        binding(R.string.personal_green, R.string.personal_green_desc, Cfg.GREEN, Cfg.COLOUR_ACTIONS)
        binding(R.string.personal_yellow, R.string.personal_yellow_desc, Cfg.YELLOW, Cfg.COLOUR_ACTIONS)
        binding(R.string.personal_blue, R.string.personal_blue_desc, Cfg.BLUE, Cfg.COLOUR_ACTIONS)
        reset(R.string.personal_remote) { Cfg.resetRemote(this) }
    }

    private fun title(resource: Int) {
        findViewById<TextView>(R.id.settings_title).setText(resource)
        hint.setText(R.string.personal_tip)
    }

    private fun option(title: Int, desc: Int, key: String, options: IntArray, read: (android.content.Context) -> Int, display: (Int) -> String) {
        item(title, desc, { display(read(this)) }) {
            val index = options.indexOf(read(this)).coerceAtLeast(0)
            Prefs.set(this, key, options[(index + 1) % options.size])
        }
    }

    private fun toggle(title: Int, desc: Int, key: String, def: Boolean) {
        item(title, desc, { getString(if (Prefs.bool(this, key, def)) R.string.on else R.string.off) }) {
            Prefs.set(this, key, !Prefs.bool(this, key, def))
        }
    }

    private fun binding(title: Int, desc: Int, key: String, actions: IntArray) {
        item(title, desc, { actionName(Cfg.binding(this, key)) }) {
            showBindingDialog(title, key, actions)
        }
    }

    /** Keep the title and close button visible while D-pad navigation scrolls every action. */
    private fun showBindingDialog(title: Int, key: String, actions: IntArray) {
        val names = actions.map(::actionName)
        val position = actions.indexOf(Cfg.binding(this, key)).coerceAtLeast(0)
        val dialog = Dialog(this, android.R.style.Theme_Material_Dialog_Alert)

        val list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = ArrayAdapter(
                this@PersonalizationActivity,
                android.R.layout.simple_list_item_single_choice,
                names,
            )
            setItemChecked(position, true)
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            setOnItemClickListener { _, _, which, _ ->
                Prefs.set(this@PersonalizationActivity, key, actions[which])
                dialog.dismiss()
                refreshers.forEach { it() }
            }
        }
        val close = Button(this).apply {
            setText(R.string.close)
            setOnClickListener { dialog.dismiss() }
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            setPadding(0, dp(8), dp(8), 0)
            addView(close, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val heading = TextView(this).apply {
            setText(title)
            setTextAppearance(android.R.style.TextAppearance_Material_Title)
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(heading, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            // Only this region scrolls; the header and footer never move off-screen.
            addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
            addView(buttons, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }

        dialog.setContentView(panel)
        dialog.show()
        val display = resources.displayMetrics
        val width = minOf((display.widthPixels * 0.85f).toInt(), dp(680))
        val height = minOf((display.heightPixels * 0.82f).toInt(), dp(120 + names.size * 56))
        dialog.window?.setLayout(width, height)
        // Starting on the current binding also works when its row is initially off-screen.
        list.post {
            list.setSelection(position)
            list.requestFocus()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun actionName(action: Int): String = getString(when (action) {
        Cfg.NONE -> R.string.personal_none
        Cfg.ORIGINAL -> R.string.personal_original
        Cfg.SHOW_OSD -> R.string.personal_action_osd
        Cfg.SHOW_CARD -> R.string.personal_action_card
        Cfg.OPEN_LIST -> R.string.personal_action_list
        Cfg.OPEN_GUIDE -> R.string.personal_action_guide
        Cfg.CHOOSE_SERVER -> R.string.personal_action_server
        Cfg.LAST_CHANNEL -> R.string.personal_action_last
        Cfg.AUDIO -> R.string.personal_action_audio
        Cfg.SUBTITLES -> R.string.personal_action_subs
        else -> R.string.personal_action_rec
    })

    private fun reset(pageTitle: Int, clear: () -> Unit) {
        item(R.string.personal_reset, R.string.personal_reset_desc, { "" }) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.personal_reset)
                .setMessage(getString(R.string.personal_reset_confirm, getString(pageTitle)))
                .setNegativeButton(R.string.close, null)
                .setPositiveButton(R.string.personal_reset) { _, _ ->
                    clear()
                    refreshers.forEach { it() }
                }.show()
        }
    }

    private fun item(title: Int, desc: Int, value: () -> String, click: () -> Unit) {
        val v = LayoutInflater.from(this).inflate(R.layout.setting_row, rows, false)
        v.findViewById<ImageView>(R.id.s_icon).setImageResource(R.drawable.ic_settings)
        v.findViewById<TextView>(R.id.s_title).setText(title)
        v.findViewById<TextView>(R.id.s_desc).visibility = View.GONE
        val label = v.findViewById<TextView>(R.id.s_value)
        label.setTextColor(getColor(R.color.muted))
        label.background = null
        val refresh = { label.text = value() }
        refresh()
        refreshers.add(refresh)
        v.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) hint.setText(desc) }
        v.setOnClickListener { click(); refresh() }
        rows.addView(v)
        if (first == null) first = v
    }
}
