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
import io.simplytv.player.PlaybackLog
import io.simplytv.tif.SyncWorker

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

        row(R.drawable.ic_info, getString(R.string.osd_look), getString(R.string.osd_look_desc),
            value = {
                val s = io.simplytv.osd.OsdPrefs.style(this)
                (if (io.simplytv.osd.OsdPrefs.choice(this) == io.simplytv.osd.OsdPrefs.AUTO) getString(R.string.osd_style_auto_value, getString(s.title))
                else getString(s.title)) to null
            }) {
            startActivity(Intent(this, OsdLookActivity::class.java))
        }

        section(R.string.set_sec_player)
        toggle(R.drawable.ic_antenna, R.string.set_tuner_card, R.string.set_tuner_card_desc, "tuner_info", false)
        toggle(R.drawable.ic_tv, R.string.tunneling, R.string.set_tunneling_desc, "tunneling", true)

        row(R.drawable.ic_antenna, getString(R.string.card_look), getString(R.string.card_look_desc),
            value = {
                val s = io.simplytv.card.CardPrefs.style(this)
                (if (io.simplytv.card.CardPrefs.choice(this) == io.simplytv.card.CardPrefs.AUTO) getString(R.string.osd_style_auto_value, getString(s.title))
                else getString(s.title)) to null
            }) {
            startActivity(Intent(this, CardLookActivity::class.java))
        }

        section(R.string.set_sec_tif)
        toggle(R.drawable.ic_tv, R.string.tunneling, R.string.set_tif_tunneling_desc, "tif_tunneling", true)
        choice(
            R.drawable.ic_antenna, R.string.set_tif_buffer, R.string.set_tif_buffer_desc,
            value = { getString(R.string.set_seconds_f, Prefs.tifBufferMs(this) / 1000f) },
        ) {
            val o = Prefs.TIF_BUFFERS
            Prefs.set(this, "tif_buffer_ms", o[(o.indexOf(Prefs.tifBufferMs(this)) + 1) % o.size])
        }
        row(R.drawable.ic_logo, getString(R.string.set_tif_logos), logoDesc(), value = {
            val on = Prefs.tifLogos(this)
            getString(if (on) R.string.on else R.string.off) to on
        }) { Prefs.set(this, "tif_logos", !Prefs.tifLogos(this)); resync() }
        choice(
            R.drawable.ic_guide, R.string.set_tif_epg, R.string.set_tif_epg_desc,
            value = { Prefs.tifEpgDays(this).let { if (it == 0) getString(R.string.off) else getString(R.string.set_days, it) } },
        ) {
            val o = Prefs.TIF_EPG_DAYS
            Prefs.set(this, "tif_epg_days", o[(o.indexOf(Prefs.tifEpgDays(this)) + 1) % o.size])
            resync()
        }
        row(R.drawable.ic_antenna, getString(R.string.set_tif_radio), getString(R.string.set_tif_radio_desc), value = {
            val on = Prefs.tifRadio(this)
            getString(if (on) R.string.on else R.string.off) to on
        }) { Prefs.set(this, "tif_radio", !Prefs.tifRadio(this)); resync() }
        row(R.drawable.ic_recordings, getString(R.string.set_tif_recordings), getString(R.string.set_tif_recordings_desc), value = {
            val on = Prefs.tifRecordings(this)
            getString(if (on) R.string.on else R.string.off) to on
        }) { Prefs.set(this, "tif_recordings", !Prefs.tifRecordings(this)); resync() }
        choice(
            R.drawable.ic_sync, R.string.set_sync_every, R.string.set_sync_every_desc,
            value = { getString(R.string.set_hours, Prefs.syncHours(this)) },
        ) {
            val o = Prefs.SYNC_HOURS
            Prefs.set(this, "sync_hours", o[(o.indexOf(Prefs.syncHours(this)) + 1) % o.size])
            SyncWorker.schedule(this)
        }
        row(R.drawable.ic_sync, getString(R.string.set_sync_now), getString(R.string.set_sync_now_desc), value = { lastSync() to null }) {
            SyncWorker.now(this)
            Toast.makeText(this, R.string.set_sync_started, Toast.LENGTH_SHORT).show()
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
        ) { startActivity(Intent(this, HomeLookActivity::class.java)) }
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
            R.drawable.ic_play, getString(R.string.launch_action), getString(R.string.launch_action_desc),
            value = { getString(if (Prefs.launchLive(this)) R.string.launch_live else R.string.launch_home) to null },
        ) {
            Prefs.set(this, "launch_live", !Prefs.launchLive(this))
            rebuild()
        }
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

        row(R.drawable.ic_antenna, getString(R.string.diag_title), getString(R.string.diag_desc),
            value = { PlaybackLog.list(this).size.let { if (it == 0) "–" else it.toString() } to null }) { showDiagnostics() }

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
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    /** Applies a new look right away; the focus stays on the changed row. */
    private fun rebuild() = recreate()

    /** Settings that change what is handed to the TV app take effect with a sync. */
    private fun resync() = SyncWorker.now(this)

    private fun syncPrefs() = getSharedPreferences("sync", MODE_PRIVATE)

    private fun lastSync(): String {
        val p = syncPrefs()
        val at = p.getLong("last", 0)
        if (at == 0L) return "–"
        val t = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(at))
        return if (p.getString("error", null) != null) getString(R.string.set_sync_last_err, t) else t
    }

    /** Description of the logo row with the result of the last sync. */
    private fun logoDesc(): String {
        val p = syncPrefs()
        val sb = StringBuilder(getString(R.string.set_tif_logos_desc))
        if (p.contains("logos_ok")) {
            sb.append("\n\n").append(getString(R.string.set_tif_logos_status, p.getInt("logos_ok", 0), p.getInt("logos_total", 0)))
            p.getString("logos_error", null)?.let { sb.append("\n").append(getString(R.string.set_tif_logos_error, it)) }
        }
        return sb.toString()
    }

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

    /** The last playback problems, one focusable entry each (so the remote can scroll them). */
    private fun showDiagnostics() {
        val fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM)
        val items = PlaybackLog.list(this).map { e ->
            fmt.format(java.util.Date(e.at)) + "  ·  " + e.where + (if (e.count > 1) "  ·  ×${e.count}" else "") + "\n" + e.key
        }
        val b = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.diag_title)
            .setNegativeButton(R.string.close, null)
        if (items.isEmpty()) {
            b.setMessage(R.string.diag_empty)
        } else {
            b.setItems(items.toTypedArray(), null)
            b.setNeutralButton(R.string.diag_clear) { _, _ ->
                PlaybackLog.clear(this)
                refreshers.forEach { it() }
            }
        }
        b.show()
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
