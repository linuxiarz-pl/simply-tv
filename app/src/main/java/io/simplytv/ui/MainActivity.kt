package io.simplytv.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.media.tv.TvContract
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import io.simplytv.AutoStart
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.tif.EpgSync
import io.simplytv.tif.SyncWorker
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/**
 * Start screen: the player first (focused, OK opens it on the last channel, with what is on
 * there right now from the server), shortcuts, the server's state and the remote's keys.
 */
class MainActivity : LookActivity() {
    private var askedSetup = false
    private var homePreviews: HomePreviews? = null
    private val main = Handler(Looper.getMainLooper())
    private val time = DateFormat.getTimeInstance(DateFormat.SHORT)

    /** The programme now on the last channel, as the server reported it. */
    private data class NowOn(val title: String, val start: Long, val stop: Long)

    private var nowOn: NowOn? = null
    private var channelLabel: String? = null
    private var nowError: String? = null
    private var fetchedAt = 0L
    private var fetching = false

    /** Server id → reachable (missing: not checked yet), and its version or error. */
    private val online = HashMap<String, Boolean>()
    private val onlineInfo = HashMap<String, String>()
    private var checkedAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            showClock()
            val t = System.currentTimeMillis() / 1000
            // ask again when the programme ended, and every 5 minutes anyway
            val stale = nowOn?.let { t >= it.stop } ?: true
            if ((stale && System.currentTimeMillis() - fetchedAt > 30_000) || System.currentTimeMillis() - fetchedAt > 300_000) {
                loadNowOn()
            } else {
                showNowOn()
            }
            // is each server there? every minute while this screen is open
            if (System.currentTimeMillis() - checkedAt > 60_000) checkServers()
            main.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(Look.homeStyle(this).layout)
        fitMultiviewOnSmallScreens()
        findViewById<LinearLayout>(R.id.preview_grid)?.let { homePreviews = HomePreviews(this, it) }
        // Shared home controls take the corner treatment of the selected style.
        val syncBackground = when (Look.homeStyle(this).key) {
            "minimal" -> R.drawable.minimal_tile_bg
            "sharp", "broadcast", "multiview", "matrix" -> R.drawable.sharp_tile_bg
            "studio" -> R.drawable.studio_tile_bg
            "netflix" -> R.drawable.cinema_tile_bg
            else -> R.drawable.small_button
        }
        findViewById<View>(R.id.sync)?.setBackgroundResource(syncBackground)
        findViewById<View>(R.id.live)?.setOnClickListener { startActivity(Intent(this, LiveActivity::class.java)) }
        findViewById<View>(R.id.guide)?.setOnClickListener { startActivity(Intent(this, GuideActivity::class.java)) }
        findViewById<View>(R.id.recordings)?.setOnClickListener { startActivity(Intent(this, RecordingsActivity::class.java)) }
        findViewById<View>(R.id.watch)?.setOnClickListener { openTvApp() }
        findViewById<View>(R.id.settings)?.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.sync)?.setOnClickListener {
            SyncWorker.now(this)
            Toast.makeText(this, R.string.sync_started, Toast.LENGTH_SHORT).show()
        }
        AutoStart.apply(this)
        SyncWorker.schedule(this)
        findViewById<View>(R.id.live)?.requestFocus()
    }

    /**
     * A 540dp-high TV screen (or large accessibility text) has less vertical space than
     * a 720p preview. Preserve both video windows and all four shortcuts, but let their
     * secondary lines yield to the server list rather than getting clipped.
     */
    private fun fitMultiviewOnSmallScreens() {
        val row = findViewById<View>(R.id.m_multiview_row) ?: return
        val screenHeightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        val previewHeightDp = (216f - (600f - screenHeightDp).coerceAtLeast(0f) * 0.55f)
            .toInt().coerceIn(156, 216)
        if (previewHeightDp < 216) {
            row.layoutParams = row.layoutParams.apply {
                height = (previewHeightDp * resources.displayMetrics.density + 0.5f).toInt()
            }
        }
        if (previewHeightDp < 204 || resources.configuration.fontScale > 1.25f) {
            for (id in intArrayOf(R.id.guide_sub, R.id.recordings_sub, R.id.watch_sub, R.id.settings_sub)) {
                findViewById<View>(id)?.visibility = View.GONE
            }
        }
        if (screenHeightDp < 570f) {
            findViewById<View>(R.id.live)?.let { hero ->
                hero.layoutParams = hero.layoutParams.apply {
                    height = (76 * resources.displayMetrics.density + 0.5f).toInt()
                }
            }
            // The programme title is still readable, without forcing the progress bar off-screen.
            findViewById<TextView>(R.id.m_now)?.maxLines = 1
        }
    }

    override fun onResume() {
        super.onResume()
        if (ServerConfig.all(this).isEmpty() && !askedSetup) {
            askedSetup = true
            startActivity(Intent(this, SetupActivity::class.java))
        }
        showServer()
        homePreviews?.start()
        // back from the player or another server: what is on may have changed
        fetchedAt = 0
        checkedAt = 0
        main.removeCallbacks(tick)
        main.post(tick)
    }

    override fun onPause() {
        homePreviews?.stop()
        main.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        homePreviews?.close()
        super.onDestroy()
    }

    private fun showClock() {
        val now = Date()
        findViewById<TextView>(R.id.m_clock)?.text = time.format(now)
        findViewById<TextView>(R.id.m_date)?.text = DateFormat.getDateInstance(DateFormat.FULL).format(now)
    }

    // ------------------------------------------------------------ what is on

    /** The channel the player opens: last one watched on the active server. */
    private fun lastChannel(): Triple<Long, Int, String>? {
        val sid = ServerConfig.activeId(this) ?: return null
        val p = getSharedPreferences("live", Context.MODE_PRIVATE)
        val id = p.getLong("last_channel_$sid", -1)
        if (id < 0) return null
        return Triple(id, p.getInt("last_channel_${sid}_number", 0), p.getString("last_channel_${sid}_name", null) ?: "")
    }

    /** The server's channel UUID (the same derivation as simply-dvb's `Channel::uuid`). */
    private fun channelUuid(id: Long): String =
        MessageDigest.getInstance("SHA-256").digest("simple-dvbt/channel/$id".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }

    private fun loadNowOn() {
        if (fetching) return
        val last = lastChannel()
        val srv = ServerConfig.load(this)
        if (last == null || !srv.configured) {
            nowOn = null
            channelLabel = null
            nowError = null
            fetchedAt = System.currentTimeMillis()
            showNowOn()
            return
        }
        if (nowOn == null && nowError == null) findViewById<TextView>(R.id.m_now)?.text = getString(R.string.m_loading)
        fetching = true
        thread(name = "now-on") {
            var on: NowOn? = null
            var label: String? = last.third.takeIf { it.isNotEmpty() }?.let { if (last.second > 0) "${last.second} · $it" else it }
            var err: String? = null
            try {
                val j = Server.getJson(this, "/api/epg/events/grid?channel=${channelUuid(last.first)}&limit=2", srv)
                val t = System.currentTimeMillis() / 1000
                val entries = j.optJSONArray("entries")
                for (i in 0 until (entries?.length() ?: 0)) {
                    val e = entries!!.getJSONObject(i)
                    if (label == null) {
                        val n = e.optInt("channelNumber")
                        label = (if (n > 0) "$n · " else "") + e.optString("channelName")
                    }
                    val start = e.optLong("start")
                    val stop = e.optLong("stop")
                    if (start <= t && stop > t) {
                        on = NowOn(e.optString("title"), start, stop)
                        break
                    }
                }
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            main.post {
                fetching = false
                fetchedAt = System.currentTimeMillis()
                nowOn = on
                channelLabel = label
                nowError = err
                showNowOn()
            }
        }
    }

    private fun showNowOn() {
        val text = findViewById<TextView>(R.id.m_now) ?: return
        val bar = findViewById<ProgressBar>(R.id.m_progress)
        val t = System.currentTimeMillis() / 1000
        val on = nowOn?.takeIf { t < it.stop }
        text.setTextColor(getColor(if (nowError != null) R.color.red else R.color.text_soft))
        when {
            nowError != null -> {
                text.text = getString(R.string.m_unreachable, nowError)
                bar?.visibility = View.INVISIBLE
            }
            channelLabel == null && lastChannel() == null -> {
                text.text = getString(R.string.m_first)
                bar?.visibility = View.INVISIBLE
            }
            on == null -> {
                text.text = getString(R.string.m_resume, channelLabel ?: "") + "  ·  " + getString(R.string.m_no_epg)
                bar?.visibility = View.INVISIBLE
            }
            else -> {
                val span = time.format(Date(on.start * 1000)) + "–" + time.format(Date(on.stop * 1000))
                text.text = getString(R.string.m_resume, channelLabel ?: "") + "  ·  " + getString(R.string.m_now_on, on.title, span)
                bar?.progress = ((t - on.start) * 1000 / (on.stop - on.start).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                bar?.visibility = View.VISIBLE
            }
        }
    }

    // ------------------------------------------------------------ server state, tiles

    private fun showServer() {
        val p = getSharedPreferences("sync", Context.MODE_PRIVATE)
        findViewById<TextView>(R.id.guide_sub)?.text = getString(R.string.sub_guide)
        findViewById<TextView>(R.id.recordings_sub)?.text = getString(R.string.sub_recordings, p.getInt("recordings", 0))
        findViewById<TextView>(R.id.watch_sub)?.text = getString(R.string.sub_tv_app)
        findViewById<TextView>(R.id.settings_sub)?.text = getString(R.string.sub_settings)
        renderServers(ServerConfig.all(this))
        showStudioStats()
    }

    /** Synchronized, real server metadata; shown only by the Studio Desk layout. */
    private fun showStudioStats() {
        val serverName = findViewById<TextView>(R.id.home_stats_server) ?: return
        val numbers = findViewById<TextView>(R.id.home_stats_numbers)
        val updated = findViewById<TextView>(R.id.home_stats_updated)
        val c = ServerConfig.load(this)
        serverName.text = if (c.configured) c.label else getString(R.string.not_configured)
        val p = getSharedPreferences("sync", Context.MODE_PRIVATE)
        val last = p.getLong("last_${c.id}", 0)
        if (last == 0L) {
            numbers?.setText(R.string.status_never)
            updated?.text = ""
        } else {
            numbers?.text = getString(R.string.home_stats_numbers,
                p.getInt("channels_${c.id}", 0), p.getInt("events_${c.id}", 0),
                p.getInt("recordings_${c.id}", 0))
            updated?.text = DateUtils.getRelativeTimeSpanString(last)
        }
    }

    /** The same server data across homes; only the focused surface matches each theme. */
    private fun homeServerRow(parent: LinearLayout): View {
        val row = LayoutInflater.from(this).inflate(R.layout.server_row, parent, false)
        val background = when (Look.homeStyle(this).key) {
            "minimal" -> R.drawable.minimal_server_row
            "sharp", "broadcast", "multiview", "matrix" -> R.drawable.sharp_server_row
            "studio" -> R.drawable.studio_tile_bg
            "netflix" -> R.drawable.cinema_server_row
            else -> R.drawable.server_row
        }
        row.setBackgroundResource(background)
        return row
    }

    /** One row per server: dot (green answers, red unreachable), name · address, synced data. */
    private fun renderServers(all: List<ServerConfig>) {
        val box = findViewById<LinearLayout>(R.id.server_list) ?: return
        val focusedId = box.findFocus()?.tag as? String
        box.removeAllViews()
        val p = getSharedPreferences("sync", Context.MODE_PRIVATE)
        val active = ServerConfig.activeId(this)
        if (all.isEmpty()) {
            val v = homeServerRow(box)
            v.findViewById<TextView>(R.id.r_name).text = getString(R.string.not_configured)
            v.findViewById<TextView>(R.id.r_line).text = getString(R.string.add_server)
            v.setOnClickListener { startActivity(Intent(this, SetupActivity::class.java)) }
            box.addView(v)
            return
        }
        for (c in all) {
            val v = homeServerRow(box)
            v.tag = c.id
            v.findViewById<TextView>(R.id.r_name).text =
                listOf(c.label, c.host, "HTSP ${c.htspPort}").distinct().joinToString("  ·  ")
            val last = p.getLong("last_${c.id}", 0)
            val err = p.getString("error_${c.id}", null)
            val state = online[c.id]
            val line = StringBuilder()
            when {
                state == false -> line.append(getString(R.string.server_offline, onlineInfo[c.id] ?: ""))
                !c.tvInput && last == 0L -> line.append(getString(R.string.server_not_synced))
                last == 0L -> line.append(getString(R.string.status_never))
                else -> line.append(
                    getString(
                        R.string.status_compact,
                        p.getInt("channels_${c.id}", 0), p.getInt("events_${c.id}", 0), p.getInt("recordings_${c.id}", 0),
                        DateUtils.getRelativeTimeSpanString(last),
                    ),
                )
            }
            if (state != false && err != null) line.append("  ·  ").append(getString(R.string.status_error, err))
            if (state == true) onlineInfo[c.id]?.takeIf { it.isNotEmpty() }?.let { line.append("  ·  ").append(it) }
            v.findViewById<TextView>(R.id.r_line).text = line
            val color = when (state) {
                true -> R.color.green
                false -> R.color.red
                null -> R.color.muted
            }
            v.findViewById<View>(R.id.r_dot).backgroundTintList = ColorStateList.valueOf(getColor(color))
            v.findViewById<View>(R.id.r_active).visibility = if (c.id == active) View.VISIBLE else View.GONE
            // OK: this server for the player, guide and recordings
            v.setOnClickListener {
                if (c.id != ServerConfig.activeId(this)) {
                    ServerConfig.setActive(this, c.id)
                    Toast.makeText(this, getString(R.string.server_switched, c.label), Toast.LENGTH_SHORT).show()
                    nowOn = null
                    channelLabel = null
                    nowError = null
                    fetchedAt = 0
                    renderServers(ServerConfig.all(this))
                    showStudioStats()
                    // Put the newly selected server into the two visible preview slots.
                    homePreviews?.start()
                    loadNowOn()
                }
            }
            box.addView(v)
            if (c.id == focusedId) v.requestFocus()
        }
    }

    /** Asks every server whether it is there (tvheadend-compatible /api/serverinfo). */
    private fun checkServers() {
        checkedAt = System.currentTimeMillis()
        for (c in ServerConfig.all(this).filter { it.configured }) {
            thread(name = "ping-${c.id}") {
                var ok: Boolean
                var info: String
                try {
                    val j = Server.getJson(this, "/api/serverinfo", c)
                    ok = true
                    val sw = j.optString("sw_version")
                    info = sw.substringAfter("simply-dvb-", "").let { if (it.isNotEmpty()) "simply-dvb $it" else sw }
                } catch (e: Exception) {
                    ok = false
                    info = e.message ?: e.toString()
                }
                main.post {
                    online[c.id] = ok
                    onlineInfo[c.id] = info
                    if (!isFinishing) renderServers(ServerConfig.all(this))
                }
            }
        }
    }

    /** Opens the TV's own live-TV app on the first simply-tv channel. */
    private fun openTvApp() {
        val rows = EpgSync.channelRows(this).values.sorted()
        val uri = rows.firstOrNull()?.let { TvContract.buildChannelUri(it) } ?: TvContract.Channels.CONTENT_URI
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.open_tv_failed, Toast.LENGTH_LONG).show()
        }
    }
}
