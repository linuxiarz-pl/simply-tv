package io.simplydvb.tv.ui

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
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import io.simplydvb.tv.AutoStart
import io.simplydvb.tv.R
import io.simplydvb.tv.Server
import io.simplydvb.tv.ServerConfig
import io.simplydvb.tv.tif.EpgSync
import io.simplydvb.tv.tif.SyncWorker
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/**
 * Start screen: the player first (focused, OK opens it on the last channel, with what is on
 * there right now from the server), shortcuts, the server's state and the remote's keys.
 */
class MainActivity : Activity() {
    private var askedSetup = false
    private val main = Handler(Looper.getMainLooper())
    private val time = DateFormat.getTimeInstance(DateFormat.SHORT)

    /** The programme now on the last channel, as the server reported it. */
    private data class NowOn(val title: String, val start: Long, val stop: Long)

    private var nowOn: NowOn? = null
    private var channelLabel: String? = null
    private var nowError: String? = null
    private var fetchedAt = 0L
    private var fetching = false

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
            main.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.live).setOnClickListener { startActivity(Intent(this, LiveActivity::class.java)) }
        findViewById<View>(R.id.guide).setOnClickListener { startActivity(Intent(this, GuideActivity::class.java)) }
        findViewById<View>(R.id.recordings).setOnClickListener { startActivity(Intent(this, RecordingsActivity::class.java)) }
        findViewById<View>(R.id.watch).setOnClickListener { openTvApp() }
        findViewById<View>(R.id.servers).setOnClickListener { startActivity(Intent(this, ServersActivity::class.java)) }
        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.sync).setOnClickListener {
            SyncWorker.now(this)
            Toast.makeText(this, R.string.sync_started, Toast.LENGTH_SHORT).show()
        }
        AutoStart.apply(this)
        SyncWorker.schedule(this)
        findViewById<View>(R.id.live).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (ServerConfig.all(this).isEmpty() && !askedSetup) {
            askedSetup = true
            startActivity(Intent(this, SetupActivity::class.java))
        }
        showServer()
        // back from the player or another server: what is on may have changed
        fetchedAt = 0
        main.removeCallbacks(tick)
        main.post(tick)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
    }

    private fun showClock() {
        val now = Date()
        findViewById<TextView>(R.id.m_clock).text = time.format(now)
        findViewById<TextView>(R.id.m_date).text = DateFormat.getDateInstance(DateFormat.FULL).format(now)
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
        if (nowOn == null && nowError == null) findViewById<TextView>(R.id.m_now).text = getString(R.string.m_loading)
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
        val text = findViewById<TextView>(R.id.m_now)
        val bar = findViewById<ProgressBar>(R.id.m_progress)
        val t = System.currentTimeMillis() / 1000
        val on = nowOn?.takeIf { t < it.stop }
        text.setTextColor(getColor(if (nowError != null) R.color.red else R.color.text_soft))
        when {
            nowError != null -> {
                text.text = getString(R.string.m_unreachable, nowError)
                bar.visibility = View.INVISIBLE
            }
            channelLabel == null && lastChannel() == null -> {
                text.text = getString(R.string.m_first)
                bar.visibility = View.INVISIBLE
            }
            on == null -> {
                text.text = getString(R.string.m_resume, channelLabel ?: "") + "  ·  " + getString(R.string.m_no_epg)
                bar.visibility = View.INVISIBLE
            }
            else -> {
                val span = time.format(Date(on.start * 1000)) + "–" + time.format(Date(on.stop * 1000))
                text.text = getString(R.string.m_resume, channelLabel ?: "") + "  ·  " + getString(R.string.m_now_on, on.title, span)
                bar.progress = ((t - on.start) * 1000 / (on.stop - on.start).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                bar.visibility = View.VISIBLE
            }
        }
    }

    // ------------------------------------------------------------ server state, tiles

    private fun showServer() {
        val c = ServerConfig.load(this)
        val all = ServerConfig.all(this)
        val p = getSharedPreferences("sync", Context.MODE_PRIVATE)
        val last = p.getLong("last", 0)
        val err = p.getString("error", null)
        findViewById<TextView>(R.id.server).text = if (c.configured) {
            listOf(c.label, c.host, "HTSP ${c.htspPort}").distinct().joinToString("  ·  ") +
                if (all.size > 1) "   (+${all.size - 1})" else ""
        } else {
            getString(R.string.not_configured)
        }
        val status = StringBuilder(
            if (last == 0L) getString(R.string.status_never)
            else getString(
                R.string.status_compact,
                p.getInt("channels", 0), p.getInt("events", 0), p.getInt("recordings", 0),
                DateUtils.getRelativeTimeSpanString(last),
            ),
        )
        if (err != null) status.append("  ·  ").append(getString(R.string.status_error, err))
        findViewById<TextView>(R.id.status).text = status
        val color = when {
            !c.configured -> R.color.muted
            err != null -> R.color.red
            last == 0L -> R.color.muted
            else -> R.color.green
        }
        findViewById<View>(R.id.m_dot).backgroundTintList = ColorStateList.valueOf(getColor(color))

        findViewById<TextView>(R.id.guide_sub).text = getString(R.string.sub_guide)
        findViewById<TextView>(R.id.recordings_sub).text = getString(R.string.sub_recordings, p.getInt("recordings", 0))
        findViewById<TextView>(R.id.watch_sub).text = getString(R.string.sub_tv_app)
        findViewById<TextView>(R.id.servers_sub).text =
            if (all.isEmpty()) getString(R.string.sub_no_server) else c.label + if (all.size > 1) "  +${all.size - 1}" else ""
        findViewById<TextView>(R.id.settings_sub).text = getString(R.string.sub_settings)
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
