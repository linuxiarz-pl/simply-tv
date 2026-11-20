package io.simplytv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.simplytv.Dvr
import io.simplytv.Customization as Cfg
import io.simplytv.Prefs
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.player.ByteMeter
import io.simplytv.player.PlaybackRecovery
import io.simplytv.player.Players
import io.simplytv.tif.EpgSync
import io.simplytv.tif.HChannel
import io.simplytv.tif.HDvr
import io.simplytv.tif.HEvent
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The app's own live-TV player (alternative to the TV's TV app).
 *
 * Remote: arrows / CH± zap, digits = number, OK = channel list (right arrow there = guide of
 * the highlighted channel, OK on a programme = record / watch), INFO / left = OSD, RED / REC =
 * record, GREEN = audio track, YELLOW = subtitles, BLUE = tuner card, LAST = previous channel.
 */
class LiveActivity : LookActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val recovery = PlaybackRecovery(main)
    private var active = true
    private val io = Executors.newFixedThreadPool(2)
    private lateinit var player: ExoPlayer
    private lateinit var listPanel: LinearLayout
    private lateinit var list: ListView
    private lateinit var grid: EpgGridView
    private lateinit var osd: LinearLayout
    private lateinit var message: TextView
    private lateinit var card: LinearLayout
    private lateinit var spark: SparkView
    private lateinit var cpuSpark: SparkView
    private lateinit var rateSpark: SparkView

    /** Last server-side timestamp read (unix s); zero requests a full history snapshot. */
    private var histSince = 0L
    /** Server + tuner + multiplex the charts belong to. */
    private var histKey: String? = null
    /** Aligns server-side timestamps to the TV's clock without changing the API cursor. */
    private val historyClock = ServerHistoryClock()
    /** Received bitrate, measured here every 2 s while playing (no network). */
    private var rateLast: Float? = null
    private var rateBytes = -1L
    private var rateAt = 0L
    private val rateTick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val b = meter.total()
            if (rateBytes >= 0 && now > rateAt) {
                val v = ((b - rateBytes) * 8000.0 / (now - rateAt)).toFloat()
                rateLast = v
                rateSpark.add(now / 1000, v)
            }
            rateBytes = b
            rateAt = now
            main.postDelayed(this, 2000)
        }
    }
    private val meter = ByteMeter()
    private var channels: List<HChannel> = emptyList()
    private var events: Map<Long, List<HEvent>> = emptyMap()
    private val dvr = ArrayList<HDvr>()
    private var index = -1
    private var previous = -1
    private var tuneSeq = 0
    private var loadSeq = 0
    private var decoder = ""
    private var lastRendered = -1
    private var lastDropped = -1
    private var digits = ""
    private var cardUntil = 0L
    private var cardPolling = false
    private var cardPollGeneration = 0
    private var osdUntil = 0L
    private var osdSignal: JSONObject? = null
    private var osdSignalAt = 0L
    private var osdBytes = -1L
    private var osdBytesAt = 0L
    private var osdRate: Double? = null
    private val osdTick = object : Runnable {
        override fun run() {
            if (osd.visibility != View.VISIBLE) return
            if (System.currentTimeMillis() >= osdUntil) {
                hideOsd()
                return
            }
            updateOsd()
            main.postDelayed(this, 1000)
        }
    }
    private val digitsDone = Runnable { tuneNumber() }

    private fun prefs() = getSharedPreferences("live", Context.MODE_PRIVATE)
    private val tunerInfo get() = Prefs.tunerCard(this)

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        listPanel = findViewById(R.id.list_panel)
        list = findViewById(R.id.list)
        grid = findViewById(R.id.epg_grid)
        osd = findViewById(R.id.osd)
        message = findViewById(R.id.message)
        card = findViewById(R.id.tuner_card)
        spark = findViewById(R.id.t_spark)
        cpuSpark = findViewById<SparkView>(R.id.t_cpu_spark).apply {
            setup(Triple(Look.hex(Look.color(this@LiveActivity)), 100f, true), Triple("#e8ece9", 100f, false))
        }
        rateSpark = findViewById<SparkView>(R.id.t_rate_spark).apply {
            setup(Triple("#7aa7ff", 0f, true))
        }
        applyOsdLayout()
        applyCardLayout()
        player = Players.create(this, live = true, meter = meter, tunneling = Players.tunneling(this))
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                decoder = decoderName
            }
        })
        findViewById<PlayerView>(R.id.player).player = player
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                recovery.cancel()
                message.visibility = View.GONE
            }

            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> recovery.cancel()
                    Player.STATE_BUFFERING -> {
                        val seq = tuneSeq
                        recovery.watchBuffering {
                            if (active && seq == tuneSeq && player.playbackState == Player.STATE_BUFFERING) {
                                player.stop()
                                reconnect(getString(R.string.stream_stalled))
                            }
                        }
                    }
                    Player.STATE_ENDED -> reconnect(getString(R.string.stream_ended))
                    else -> recovery.cancelBuffering()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                reconnect(error.errorCodeName)
            }
        })
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            closePanels()
            tune(pos)
        }
        grid.hint = getString(R.string.epg_grid_hint)
        grid.isScheduled = { scheduledFor(it) != null }
        grid.listener = object : EpgGridView.Listener {
            override fun onEvent(ch: HChannel, e: HEvent) = askEvent(e)
            override fun onChannel(ch: HChannel) {
                val i = channels.indexOf(ch)
                closePanels()
                if (i >= 0) tune(i)
            }
            override fun onRecord(e: HEvent) {
                val r = scheduledFor(e)
                if (r != null) cancel(r) else record(e)
            }
        }
        loadServer()
    }

    private val serverId get() = ServerConfig.activeId(this) ?: ""
    private fun lastKey() = "last_channel_$serverId"

    /** (Re)loads channels, EPG and recordings of the active server and tunes its last channel. */
    private fun loadServer() {
        if (!active) return
        recovery.cancel()
        val seq = ++loadSeq
        player.stop()
        tuneSeq++
        hideOsd()
        cardUntil = 0
        card.visibility = View.GONE
        cardPolling = false
        cardPollGeneration++
        resetCardHistory(resetRate = true)
        osdSignal = null
        osdSignalAt = 0
        osdBytes = -1
        osdRate = null
        channels = emptyList()
        events = emptyMap()
        dvr.clear()
        index = -1
        previous = -1
        adapter.notifyDataSetChanged()
        val srv = ServerConfig.load(this)
        val count = ServerConfig.all(this).size
        findViewById<TextView>(R.id.list_server).text =
            srv.label + if (count > 1) "  ·  " + getString(R.string.switch_server_hint) else ""
        showMessage(getString(R.string.loading) + "  ·  " + srv.label)
        io.execute {
            try {
                val snap = EpgSync.fetch(this, epgDays = 2)
                main.post {
                    if (!active || seq != loadSeq) return@post
                    channels = snap.channels
                    events = snap.events.groupBy { it.channelId }.mapValues { (_, l) -> l.sortedBy { it.start } }
                    dvr.clear()
                    dvr.addAll(snap.dvr)
                    adapter.notifyDataSetChanged()
                    if (channels.isEmpty()) {
                        showMessage(getString(R.string.no_channels))
                    } else {
                        val p = prefs()
                        val last = p.getLong(lastKey(), p.getLong("last_channel", -1))
                        tune(channels.indexOfFirst { it.id == last }.coerceAtLeast(0))
                        if (listPanel.visibility == View.VISIBLE) openList()
                    }
                }
            } catch (e: Exception) {
                main.post {
                    if (active && seq == loadSeq) reconnect(e.message ?: e.toString(), reloadChannels = true)
                }
            }
        }
    }

    /** Server picker (left arrow in the channel list). */
    private fun chooseServer() {
        val servers = ServerConfig.all(this).filter { it.configured }
        if (servers.size < 2) return
        val active = serverId
        val names = servers.map { it.label + if (it.id == active) "  ·  " + getString(R.string.active) else "" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.choose_server)
            .setSingleChoiceItems(names, servers.indexOfFirst { it.id == active }) { d, which ->
                d.dismiss()
                val s = servers[which]
                if (s.id == active) return@setSingleChoiceItems
                ServerConfig.setActive(this, s.id)
                toast(getString(R.string.server_switched, s.label))
                cardUntil = 0
                grid.visibility = View.GONE
                loadServer()
            }
            .show()
    }

    private fun showMessage(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Reconnect to the selected server/channel and request a fresh playback ticket each time. */
    private fun reconnect(reason: String, reloadChannels: Boolean = false) {
        if (!active || isFinishing || isDestroyed) return
        if (!reloadChannels && channels.getOrNull(index) == null) return
        val id = serverId
        val seq = if (reloadChannels) loadSeq else tuneSeq
        showMessage(getString(R.string.reconnecting, reason))
        recovery.retry {
            if (!active || isFinishing || isDestroyed || id != serverId) return@retry
            if (reloadChannels) {
                if (seq == loadSeq) loadServer()
            } else if (seq == tuneSeq) {
                tune(index, banner = false)
            }
        }
    }

    // ------------------------------------------------------------ tuning

    private fun tune(i: Int, banner: Boolean = true) {
        if (!active || channels.isEmpty()) return
        recovery.cancel()
        val target = (i + channels.size) % channels.size
        val changed = target != index
        if (changed && index >= 0) previous = index
        index = target
        if (changed) resetCardHistory(resetRate = true)
        val seq = ++tuneSeq
        val ch = channels[index]
        // Do not write preferences to disk every 5 seconds during a prolonged outage.
        if (changed || banner) {
            prefs().edit()
                .putLong(lastKey(), ch.id)
                .putInt(lastKey() + "_number", ch.number)
                .putString(lastKey() + "_name", ch.name)
                .apply()
        }
        if (banner) {
            osdSignal = null
            osdBytes = -1
            osdRate = null
            if (Prefs.osdOnZap(this)) showOsd() else hideOsd()
            if (tunerInfo) showCard()
        }
        updateRec()
        player.stop()
        val srv = ServerConfig.load(this)
        io.execute {
            try {
                val url = Server.session(this, srv) { Server.ticketUrl(this, it, channelId = ch.id, c = srv) }
                main.post {
                    if (!active || seq != tuneSeq) return@post
                    player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.VIDEO_MP2T).build())
                    player.prepare()
                    player.playWhenReady = true
                }
            } catch (e: Exception) {
                main.post {
                    if (active && seq == tuneSeq) reconnect(e.message ?: e.toString())
                }
            }
        }
    }

    private fun tuneNumber() {
        val n = digits.toIntOrNull()
        digits = ""
        val i = channels.indexOfFirst { it.number == n }
        findViewById<View>(R.id.digits).visibility = View.GONE
        if (i >= 0) tune(i)
    }

    private fun nowNext(ch: HChannel): Pair<HEvent?, HEvent?> {
        val t = System.currentTimeMillis() / 1000
        val l = events[ch.id].orEmpty()
        val i = l.indexOfFirst { it.start <= t && it.stop > t }
        return if (i >= 0) l[i] to l.getOrNull(i + 1) else null to l.firstOrNull { it.start > t }
    }

    private fun activeRecording(channelId: Long): HDvr? {
        val t = System.currentTimeMillis() / 1000
        return dvr.firstOrNull {
            it.channelId == channelId && (it.state == "recording" || (it.state == "scheduled" && it.start <= t && it.stop > t))
        }
    }

    private fun scheduledFor(e: HEvent): HDvr? = dvr.firstOrNull {
        it.channelId == e.channelId && it.start == e.start && (it.state == "scheduled" || it.state == "recording")
    }

    private fun updateRec() {
        val ch = channels.getOrNull(index)
        findViewById<View>(R.id.rec).visibility =
            if (ch != null && activeRecording(ch.id) != null) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------ OSD

    private val fmtTime: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)

    private fun span(e: HEvent) = fmtTime.format(Date(e.start * 1000)) + "–" + fmtTime.format(Date(e.stop * 1000))

    /** Programme before, during and after `t` on a channel. */
    private fun around(ch: HChannel, t: Long): Triple<HEvent?, HEvent?, List<HEvent>> {
        val l = events[ch.id].orEmpty()
        val i = l.indexOfFirst { it.start <= t && it.stop > t }
        return if (i >= 0) {
            Triple(l.getOrNull(i - 1)?.takeIf { it.stop <= t }, l[i], l.drop(i + 1).take(2))
        } else {
            Triple(l.lastOrNull { it.stop <= t }, null, l.filter { it.start > t }.take(2))
        }
    }

    /** Only adjusts this overlay; Look.scale() and the video surface remain unchanged. */
    private fun applyOsdLayout() {
        val density = resources.displayMetrics.density
        val widthPercent = Cfg.osdWidth(this)
        val top = Cfg.osdPosition(this) == 1
        (osd.layoutParams as FrameLayout.LayoutParams).apply {
            width = if (widthPercent == 100) ViewGroup.LayoutParams.MATCH_PARENT
                else resources.displayMetrics.widthPixels * widthPercent / 100
            gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            osd.layoutParams = this
        }
        val pad = (Cfg.osdPadding(this) * density + 0.5f).toInt()
        val topPad = if (top) 30 else 80
        val bottomPad = if (top) 80 else 30
        osd.setPadding(pad, (topPad * density + 0.5f).toInt(), pad, (bottomPad * density + 0.5f).toInt())
        osd.setBackgroundResource(if (top) R.drawable.osd_bg_top else R.drawable.osd_bg)
        osd.background?.mutate()?.alpha = (Cfg.osdOpacity(this) * 255 / 100)
        findViewById<View>(R.id.o_clock_box).visibility =
            if (Cfg.osdClock(this) && Cfg.osdMode(this) != Cfg.OSD_MINIMAL) View.VISIBLE else View.GONE
        val title = Cfg.osdTitle(this).toFloat()
        findViewById<TextView>(R.id.o_now_title).setTextSize(TypedValue.COMPLEX_UNIT_SP, title)
        findViewById<TextView>(R.id.o_name).setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f * title / 22f)
        val epg = Cfg.osdEpgSize(this).toFloat()
        listOf(R.id.o_prev, R.id.o_next, R.id.o_later).forEach { id ->
            findViewById<TextView>(id).setTextSize(TypedValue.COMPLEX_UNIT_SP, epg)
        }
        findViewById<TextView>(R.id.o_now_desc).setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * epg / 14f)
    }

    /** Shows the OSD for `seconds` (programme info, progress, technical details). */
    private fun showOsd(seconds: Int = Prefs.osdSeconds(this)) {
        val ch = channels.getOrNull(index) ?: return
        applyOsdLayout()
        osdUntil = System.currentTimeMillis() + seconds * 1000L
        findViewById<TextView>(R.id.o_number).text = ch.number.toString()
        findViewById<TextView>(R.id.o_name).text = ch.name
        Logos.load(this, ch.icon, findViewById(R.id.o_logo))
        fillProgrammes(ch)
        updateOsd()
        osd.animate().cancel()
        if (osd.visibility != View.VISIBLE) {
            osd.alpha = 0f
            osd.translationY = if (Cfg.osdPosition(this) == 1) -40f else 40f
            osd.visibility = View.VISIBLE
        }
        osd.animate().alpha(1f).translationY(0f).setDuration(180).start()
        main.removeCallbacks(osdTick)
        main.postDelayed(osdTick, 1000)
    }

    private fun hideOsd() {
        main.removeCallbacks(osdTick)
        if (osd.visibility != View.VISIBLE) return
        osdUntil = 0
        // the end action does not run if showOsd() cancels the animation
        osd.animate().alpha(0f).translationY(if (Cfg.osdPosition(this) == 1) -40f else 40f)
            .setDuration(160).withEndAction { osd.visibility = View.GONE }.start()
    }

    private fun fillProgrammes(ch: HChannel) {
        val t = System.currentTimeMillis() / 1000
        val (prev, now, later) = around(ch, t)
        val mode = Cfg.osdMode(this)
        val minimal = mode == Cfg.OSD_MINIMAL
        findViewById<View>(R.id.o_now_box).visibility = View.VISIBLE
        findViewById<View>(R.id.o_now_label).visibility = if (minimal) View.GONE else View.VISIBLE
        findViewById<View>(R.id.o_now_time).visibility = if (minimal) View.GONE else View.VISIBLE
        findViewById<View>(R.id.o_now_left).visibility = if (minimal) View.GONE else View.VISIBLE
        // The description always takes its two lines (empty or not) and a missing programme
        // keeps the progress bar's space, so the OSD does not jump between channels; only the
        // OSD settings change its height.
        val showDesc = !minimal && Prefs.osdDescription(this)
        findViewById<TextView>(R.id.o_now_desc).visibility = if (showDesc) View.VISIBLE else View.GONE
        if (now != null) {
            findViewById<TextView>(R.id.o_now_time).text = span(now)
            findViewById<TextView>(R.id.o_now_title).text = now.title
            findViewById<TextView>(R.id.o_now_desc).text =
                if (showDesc) now.description.ifEmpty { now.summary }.replace('\n', ' ') else ""
            findViewById<View>(R.id.o_progress).visibility = View.VISIBLE
        } else {
            findViewById<TextView>(R.id.o_now_time).text = ""
            findViewById<TextView>(R.id.o_now_title).text = getString(R.string.no_programmes)
            findViewById<TextView>(R.id.o_now_desc).text = ""
            findViewById<View>(R.id.o_progress).visibility = View.INVISIBLE
            findViewById<TextView>(R.id.o_now_left).text = ""
        }
        fun column(box: Int, label: Int, value: Int, title: String, e: HEvent?) {
            // Absent programmes must not reserve one third of the row.
            findViewById<View>(box).visibility = if (e == null) View.GONE else View.VISIBLE
            findViewById<TextView>(label).text = title
            findViewById<TextView>(value).text = e?.let { fmtTime.format(Date(it.start * 1000)) + "  " + it.title } ?: ""
        }
        column(R.id.o_prev_box, R.id.o_prev_label, R.id.o_prev, getString(R.string.osd_before),
            prev.takeIf { mode == Cfg.OSD_EXPANDED })
        column(R.id.o_next_box, R.id.o_next_label, R.id.o_next, getString(R.string.osd_next),
            later.getOrNull(0).takeIf { !minimal })
        column(R.id.o_later_box, R.id.o_later_label, R.id.o_later, getString(R.string.osd_later),
            later.getOrNull(1).takeIf { mode == Cfg.OSD_EXPANDED && Cfg.osdLater(this) })
        val boxes = listOf(R.id.o_prev_box, R.id.o_next_box, R.id.o_later_box)
            .map { findViewById<LinearLayout>(it) }
            .filter { it.visibility == View.VISIBLE }
        val gap = (Cfg.osdGap(this) * resources.displayMetrics.density + 0.5f).toInt()
        boxes.forEachIndexed { i, box ->
            (box.layoutParams as LinearLayout.LayoutParams).apply {
                marginEnd = if (i == boxes.lastIndex) 0 else gap
                box.layoutParams = this
            }
        }
        // Without EPG the "next" row keeps its height (an invisible, empty "next" column),
        // unless the OSD mode never shows that row.
        val more = findViewById<View>(R.id.o_more)
        when {
            boxes.isNotEmpty() -> more.visibility = View.VISIBLE
            minimal -> more.visibility = View.GONE
            else -> {
                findViewById<View>(R.id.o_next_box).visibility = View.VISIBLE
                more.visibility = View.INVISIBLE
            }
        }
    }

    /** Every second while the OSD is shown: clock, progress, technical chips. */
    @OptIn(UnstableApi::class)
    private fun updateOsd() {
        val ch = channels.getOrNull(index) ?: return
        val nowMs = System.currentTimeMillis()
        val t = nowMs / 1000
        findViewById<TextView>(R.id.o_clock).text = fmtTime.format(Date(nowMs))
        findViewById<TextView>(R.id.o_date).text =
            android.text.format.DateFormat.format("EEE d MMM", Date(nowMs)).toString()
        val (_, now, _) = around(ch, t)
        if (now != null) {
            val total = (now.stop - now.start).coerceAtLeast(1)
            findViewById<android.widget.ProgressBar>(R.id.o_progress).progress = ((t - now.start) * 1000 / total).toInt().coerceIn(0, 1000)
            val left = ((now.stop - t + 59) / 60).coerceAtLeast(0)
            findViewById<TextView>(R.id.o_now_left).text = getString(R.string.osd_left, left)
        }
        // throughput measured over the OSD's own window
        val bytes = meter.total()
        if (osdBytes >= 0 && nowMs - osdBytesAt >= 900) {
            osdRate = (bytes - osdBytes) * 8000.0 / (nowMs - osdBytesAt)
        }
        if (osdBytes < 0 || nowMs - osdBytesAt >= 900) {
            osdBytes = bytes
            osdBytesAt = nowMs
        }
        renderChips(ch)
        // signal from the server, every 2 s while the OSD is up
        if (Prefs.osdTech(this) && Cfg.osdMode(this) != Cfg.OSD_MINIMAL && nowMs - osdSignalAt >= 2000) {
            osdSignalAt = nowMs
            val chId = ch.id
            val seq = tuneSeq
            val srv = ServerConfig.load(this)
            io.execute {
                val j = try {
                    Server.getJson(this, "/api/status/inputs?channel=$chId", srv).optJSONArray("entries")?.optJSONObject(0)
                } catch (_: Exception) {
                    null
                }
                main.post {
                    if (active && seq == tuneSeq && srv.id == serverId && channels.getOrNull(index)?.id == chId) {
                        osdSignal = j
                        if (osd.visibility == View.VISIBLE) renderChips(channels[index])
                    }
                }
            }
        }
    }

    private fun chip(text: String, color: Int = getColor(R.color.text), rec: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextColor(if (rec) getColor(R.color.text) else color)
            typeface = android.graphics.Typeface.MONOSPACE
            setBackgroundResource(if (rec) R.drawable.chip_rec else R.drawable.chip)
            val d = resources.displayMetrics.density
            setPadding((8 * d).toInt(), (3 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = (6 * d).toInt() }
        }

    @OptIn(UnstableApi::class)
    private fun renderChips(ch: HChannel) {
        val box = findViewById<LinearLayout>(R.id.o_chips)
        box.removeAllViews()
        if (activeRecording(ch.id) != null) box.addView(chip("REC", rec = true))
        if (!Prefs.osdTech(this) || Cfg.osdMode(this) == Cfg.OSD_MINIMAL) {
            box.visibility = if (box.childCount > 0) View.VISIBLE else View.GONE
            return
        }
        box.visibility = View.VISIBLE
        player.videoFormat?.let { f ->
            if (f.width > 0) {
                val tag = when {
                    f.height >= 2160 -> "UHD"
                    f.height >= 1080 -> "Full HD"
                    f.height >= 720 -> "HD"
                    else -> "SD"
                }
                val fps = if (f.frameRate > 0) " %.0f fps".format(Locale.ROOT, f.frameRate) else ""
                box.addView(chip("$tag  ${f.width}×${f.height}$fps"))
            }
        }
        player.audioFormat?.let { a ->
            val codec = when (a.sampleMimeType) {
                MimeTypes.AUDIO_AC3 -> "AC-3"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3"
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2 -> "MPEG"
                else -> null
            }
            val chs = when (a.channelCount) {
                1 -> "mono"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> null
            }
            listOfNotNull(codec, chs).takeIf { it.isNotEmpty() }?.let { box.addView(chip(it.joinToString(" "))) }
        }
        osdSignal?.let { j ->
            val sig = num(j, "strength_pct")
            val snr = num(j, "snr_db")
            if (sig != null || snr != null) {
                val good = (snr ?: 99.0) >= 20 && (sig ?: 100.0) >= 50
                val weak = (snr ?: 99.0) < 15 || (sig ?: 100.0) < 30
                val color = if (weak) getColor(R.color.red) else if (good) getColor(R.color.green) else Look.color(this)
                val txt = listOfNotNull(
                    sig?.let { getString(R.string.osd_signal) + " %.0f%%".format(Locale.ROOT, it) },
                    snr?.let { "SNR %.0f dB".format(Locale.ROOT, it) },
                ).joinToString("  ")
                box.addView(chip(txt, color))
            }
        }
        osdRate?.takeIf { it > 0 }?.let { box.addView(chip(mbit(it), getColor(R.color.blue))) }
    }

    // ------------------------------------------------------------ tuner card

    /** The next tuner/server starts with fresh history and a fresh receive-rate baseline. */
    private fun resetCardHistory(resetRate: Boolean = false) {
        histSince = 0
        histKey = null
        historyClock.reset()
        spark.clear()
        cpuSpark.clear()
        if (resetRate) {
            rateSpark.clear()
            rateLast = null
            rateBytes = -1
            rateAt = 0
        }
    }

    private var lastCardWindow = 0L

    /** Reuses the existing charts and server timestamp synchronization. */
    private fun applyCardLayout() {
        val window = Cfg.cardWindow(this).toLong()
        if (lastCardWindow != 0L && lastCardWindow != window) {
            // Re-read the server's full history for the new window, keeping the
            // original cross-server reset and late-response protection intact.
            resetCardHistory(resetRate = false)
        }
        lastCardWindow = window
        spark.window = window
        cpuSpark.window = window
        rateSpark.window = window
        (card.layoutParams as FrameLayout.LayoutParams).apply {
            width = (Cfg.cardWidth(this@LiveActivity) * resources.displayMetrics.density + 0.5f).toInt()
            card.layoutParams = this
        }
        card.background?.mutate()?.alpha = Cfg.cardOpacity(this) * 255 / 100
        findViewById<View>(R.id.t_signal_row).visibility = if (Cfg.cardSignal(this)) View.VISIBLE else View.GONE
        findViewById<View>(R.id.t_cpu_row).visibility = if (Cfg.cardCpu(this)) View.VISIBLE else View.GONE
        findViewById<View>(R.id.t_rate_row).visibility = if (Cfg.cardRate(this)) View.VISIBLE else View.GONE
        findViewById<View>(R.id.t_video).visibility = if (Cfg.cardVideo(this)) View.VISIBLE else View.GONE
        findViewById<View>(R.id.t_details).visibility = if (Cfg.cardDetails(this)) View.VISIBLE else View.GONE
        val palette = Cfg.cardPalette(this)
        if (palette == 0) {
            // Pixel-for-pixel paint configuration of the old chart: the secondary
            // signal line retains its previous 170/255 alpha and 2 px stroke.
            spark.restoreSignalDefaults()
            cpuSpark.setup(Triple(Look.hex(Look.color(this)), 100f, true), Triple("#e8ece9", 100f, false))
            rateSpark.setup(Triple("#7aa7ff", 0f, true))
        } else {
            val (signal, strength, cpu, rate) = if (palette == 1)
                listOf("#ffb36c", "#ffdf93", "#ff8673", "#ffcf67")
            else listOf("#d5dad6", "#89938f", "#d5dad6", "#d5dad6")
            spark.setup(Triple(signal, 35f, false), Triple(strength, 100f, false))
            cpuSpark.setup(Triple(cpu, 100f, true), Triple("#e8ece9", 100f, false))
            rateSpark.setup(Triple(rate, 0f, true))
        }
    }

    /** Shows the tuner card for a few seconds, refreshing it every second from the server. */
    private fun showCard(seconds: Int = 8) {
        cardUntil = System.currentTimeMillis() + seconds * 1000L
        if (card.visibility != View.VISIBLE) {
            // charts keep their data; the next poll adds what the server saw meanwhile
            findViewById<TextView>(R.id.t_name).text = getString(R.string.loading)
            findViewById<TextView>(R.id.t_stream).text = ""
            card.visibility = View.VISIBLE
        }
        if (!cardPolling) {
            cardPolling = true
            pollCard(++cardPollGeneration)
        }
    }

    private fun pollCard(generation: Int) {
        if (generation != cardPollGeneration) return
        if (!active || System.currentTimeMillis() > cardUntil || isFinishing) {
            card.visibility = View.GONE
            cardPolling = false
            return
        }
        val ch = channels.getOrNull(index)
        if (ch == null) {
            main.postDelayed({ pollCard(generation) }, 1000)
            return
        }
        val seq = tuneSeq
        val srv = ServerConfig.load(this)
        // The backend keeps up to 15 min of samples. A complete first read also works
        // when that server's clock differs from Android's; overlap tolerates polling races.
        val since = if (histSince > 0) (histSince - 10).coerceAtLeast(0) else 0L
        io.execute {
            val t = try {
                Server.getJson(this, "/api/status/inputs?channel=${ch.id}&since=$since", srv).optJSONArray("entries")?.optJSONObject(0)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (generation != cardPollGeneration) return@post
                // Never mix an outstanding request from another channel or server into
                // the charts (channel IDs can be identical on different servers).
                if (!active || seq != tuneSeq || srv.id != serverId || channels.getOrNull(index)?.id != ch.id) {
                    main.postDelayed({ pollCard(generation) }, 200)
                    return@post
                }
                val rate = rateLast?.toDouble()
                if (t != null) {
                    addHistory(t, srv.id)
                    renderCard(t, rate)
                } else {
                    renderRate(rate, null)
                }
                renderVideo()
                main.postDelayed({ pollCard(generation) }, 1000)
            }
        }
    }

    /**
     * Adds the server's statistics samples (every 2 s, kept 15 min) to the charts: signal /
     * SNR and server CPU show the last minutes as soon as the card opens.
     */
    private fun addHistory(t: JSONObject, srvId: String) {
        val key = srvId + "|" + t.optString("input") + "|" + t.optString("stream")
        if (key != histKey) {
            if (histKey != null) {
                // A tuner reassignment can happen without a channel change. The next
                // poll will request its full history instead of using the old cursor.
                spark.clear()
                cpuSpark.clear()
                historyClock.reset()
                histKey = key
                histSince = 0
                return
            }
            histKey = key
        }
        if (!t.has("history")) {
            // server older than 0.1.18: no history, chart the live values
            val now = System.currentTimeMillis() / 1000
            spark.add(now, num(t, "snr_db")?.toFloat(), num(t, "strength_pct")?.toFloat())
            cpuSpark.add(now, num(t, "server_cpu")?.toFloat(), num(t, "server_proc_cpu")?.toFloat())
            return
        }
        var newest = histSince
        val signalHistory = t.optJSONArray("history")
        val hostHistory = t.optJSONArray("host_history")
        fun newestTime(h: org.json.JSONArray?): Long {
            if (h == null) return 0L
            var latest = 0L
            for (i in 0 until h.length()) {
                latest = maxOf(latest, h.optJSONArray(i)?.optLong(0) ?: 0L)
            }
            return latest
        }
        // Both signal and CPU are sampled on the server. Its clock can be minutes behind
        // the TV clock; the cursor stays in server time, but drawn points are adjusted.
        historyClock.observe(maxOf(newestTime(signalHistory), newestTime(hostHistory)), System.currentTimeMillis() / 1000)
        signalHistory?.let { h ->
            for (i in 0 until h.length()) {
                val r = h.optJSONArray(i) ?: continue
                val ts = r.optLong(0)
                if (ts <= 0) continue
                val sig = if (r.isNull(1)) null else r.optDouble(1).toFloat()
                val snr = if (r.isNull(2)) null else r.optDouble(2).toFloat()
                spark.add(historyClock.onDeviceTimeline(ts), snr, sig)
                newest = maxOf(newest, ts)
            }
        }
        hostHistory?.let { h ->
            for (i in 0 until h.length()) {
                val r = h.optJSONArray(i) ?: continue
                val ts = r.optLong(0)
                if (ts <= 0) continue
                cpuSpark.add(
                    historyClock.onDeviceTimeline(ts),
                    if (r.isNull(1)) null else r.optDouble(1).toFloat(),
                    if (r.isNull(2)) null else r.optDouble(2).toFloat(),
                )
                newest = maxOf(newest, ts)
            }
        }
        histSince = newest
    }

    private fun num(o: JSONObject, k: String): Double? = if (o.isNull(k) || !o.has(k)) null else o.optDouble(k).takeIf { !it.isNaN() }

    private fun mbit(bps: Double) = if (bps >= 1e6) "%.1f Mb/s".format(Locale.ROOT, bps / 1e6) else "%.0f kb/s".format(Locale.ROOT, bps / 1e3)

    /** What the TV does with the stream: resolution, rendered / dropped frames per second, buffer, decoder. */
    @OptIn(UnstableApi::class)
    private fun renderVideo() {
        val f = player.videoFormat
        val parts = ArrayList<String>()
        if (f != null) {
            parts.add("${f.width}x${f.height}" + if (f.frameRate > 0) " %.0ffps".format(Locale.ROOT, f.frameRate) else "")
        }
        val c = player.videoDecoderCounters
        if (c != null) {
            c.ensureUpdated()
            val r = c.renderedOutputBufferCount
            // only frames thrown away because they came too late; "skipped" ones are the
            // frames before the first keyframe when joining a stream – normal
            val d = c.droppedBufferCount
            if (lastRendered >= 0 && r >= lastRendered) {
                parts.add("${r - lastRendered}/s")
                val dd = d - lastDropped
                if (dd > 0) parts.add("drop $dd/s")
            }
            lastRendered = r
            lastDropped = d
        }
        parts.add("buf %.1fs".format(Locale.ROOT, player.totalBufferedDuration / 1000.0))
        if (Players.tunneling(this)) parts.add("tunnel")
        if (decoder.isNotEmpty()) parts.add(decoder.removePrefix("OMX.").removePrefix("c2."))
        val v = findViewById<TextView>(R.id.t_video)
        v.text = parts.joinToString(" · ")
        v.setTextColor(getColor(if (parts.any { it.startsWith("drop") }) R.color.red else R.color.text))
    }

    private fun renderRate(rate: Double?, mux: Long?) {
        findViewById<TextView>(R.id.t_rate).text = rate?.let { mbit(it) } ?: "–"
        findViewById<TextView>(R.id.t_rate_sub).text = mux?.takeIf { it > 0 }?.let { "MUX " + mbit(it.toDouble()) } ?: ""
    }

    private fun renderCard(t: JSONObject, rate: Double?) {
        val locked = t.optBoolean("locked", true)
        val sig = num(t, "strength_pct")
        val snr = num(t, "snr_db")
        val dbm = num(t, "strength_dbm")
        val ber = num(t, "ber")
        findViewById<View>(R.id.t_lock).backgroundTintList =
            ColorStateList.valueOf(getColor(if (locked) R.color.green else R.color.red))
        findViewById<TextView>(R.id.t_name).text = t.optString("input")
        findViewById<TextView>(R.id.t_stream).text = t.optString("stream")
        findViewById<TextView>(R.id.t_signal).text =
            (sig?.let { "%.0f%%".format(Locale.ROOT, it) } ?: "–") + " " + (snr?.let { "%.0fdB".format(Locale.ROOT, it) } ?: "")
        // server load
        val cpu = num(t, "server_cpu")
        val proc = num(t, "server_proc_cpu")
        val temp = num(t, "server_temp")
        findViewById<TextView>(R.id.t_cpu).text = cpu?.let { "%.0f%%".format(Locale.ROOT, it) } ?: "–"
        findViewById<TextView>(R.id.t_cpu_sub).text = listOfNotNull(
            proc?.let { "dvb %.1f%%".format(Locale.ROOT, it) },
            temp?.let { "%.0f°C".format(Locale.ROOT, it) },
        ).joinToString(" ")
        renderRate(rate, t.optLong("bps"))
        val lines = ArrayList<String>()
        listOfNotNull(
            t.optString("modulation").takeIf { it.isNotEmpty() && it != "null" },
            t.optString("code_rate").takeIf { it.isNotEmpty() && it != "null" }?.let { "FEC $it" },
            t.optString("guard_interval").takeIf { it.isNotEmpty() && it != "null" }?.let { "GI $it" },
            dbm?.let { "%.1f dBm".format(Locale.ROOT, it) },
        ).takeIf { it.isNotEmpty() }?.let { lines.add(it.joinToString(" · ")) }
        lines.add(
            listOfNotNull(
                ber?.let { "BER %.1e".format(Locale.ROOT, it) },
                "UNC ${t.optLong("unc")}",
                "CC ${t.optLong("cc")}",
                "TEI ${t.optLong("te")}",
                "${t.optInt("subs")} cl.",
            ).joinToString(" · "),
        )
        // driver timing (simply-dvb 0.1.14+): slow demodulator reads / pauses in the stream
        if (t.has("read_gap_ms") && !t.isNull("read_gap_ms")) {
            lines.add("stats ${t.optLong("status_ms")} ms · gap ${t.optLong("read_gap_ms")} ms")
        }
        findViewById<TextView>(R.id.t_details).text = lines.joinToString("\n")
    }

    // ------------------------------------------------------------ guide & recording

    private fun closePanels() {
        listPanel.visibility = View.GONE
        grid.visibility = View.GONE
    }

    private fun openList() {
        listPanel.visibility = View.VISIBLE
        hideOsd()
        list.setSelection(index.coerceAtLeast(0))
        list.setItemChecked(index, true)
        list.requestFocus()
    }

    /** Full-screen programme grid, focused on channel `chIndex`. */
    private fun openGuide(chIndex: Int) {
        if (channels.isEmpty()) return
        listPanel.visibility = View.GONE
        hideOsd()
        cardUntil = 0
        card.visibility = View.GONE
        grid.setData(channels, events, chIndex.coerceAtLeast(0))
        grid.visibility = View.VISIBLE
        grid.requestFocus()
    }

    private fun askEvent(e: HEvent) {
        val rec = scheduledFor(e)
        val t = System.currentTimeMillis() / 1000
        val chIndex = channels.indexOfFirst { it.id == e.channelId }
        val b = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(e.title)
            .setMessage(listOf(e.summary, e.description).filter { it.isNotEmpty() }.joinToString("\n\n").take(700))
            .setNegativeButton(R.string.close, null)
        if (e.start <= t && e.stop > t && chIndex >= 0) {
            // For a programme on air, OK should immediately select Watch.
            b.setPositiveButton(R.string.watch) { _, _ ->
                closePanels()
                tune(chIndex)
            }
            if (rec == null) b.setNeutralButton(R.string.record) { _, _ -> record(e) }
            else b.setNeutralButton(R.string.cancel_recording) { _, _ -> cancel(rec) }
        } else {
            // For a future programme, OK should select Record (or Cancel recording).
            if (rec == null) b.setPositiveButton(R.string.record) { _, _ -> record(e) }
            else b.setPositiveButton(R.string.cancel_recording) { _, _ -> cancel(rec) }
        }
        b.show().getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun record(e: HEvent) {
        io.execute {
            try {
                val r = Dvr.record(this, e)
                main.post {
                    dvr.add(r)
                    toast(getString(R.string.recording_scheduled, e.title))
                    grid.refresh()
                    adapter.notifyDataSetChanged()
                    updateRec()
                }
            } catch (ex: Exception) {
                main.post { toast(getString(R.string.error, ex.message)) }
            }
        }
    }

    private fun cancel(r: HDvr) {
        io.execute {
            try {
                Dvr.cancel(this, r)
                main.post {
                    dvr.removeAll { it.id == r.id }
                    toast(getString(if (r.state == "recording") R.string.recording_stopped else R.string.recording_cancelled))
                    grid.refresh()
                    adapter.notifyDataSetChanged()
                    updateRec()
                }
            } catch (ex: Exception) {
                main.post { toast(getString(R.string.error, ex.message)) }
            }
        }
    }

    /** RED / REC: records the current programme of this channel (or stops a running recording). */
    private fun recordCurrent() {
        val ch = channels.getOrNull(index) ?: return
        activeRecording(ch.id)?.let { return cancel(it.copy(state = "recording")) }
        val now = nowNext(ch).first
        if (now != null) {
            record(now)
            return
        }
        io.execute {
            try {
                val r = Dvr.recordNow(this, ch.id, ch.name, 2 * 3600)
                main.post {
                    dvr.add(r)
                    toast(getString(R.string.no_epg_now))
                    updateRec()
                }
            } catch (ex: Exception) {
                main.post { toast(getString(R.string.error, ex.message)) }
            }
        }
    }

    // ------------------------------------------------------------ audio / subtitles

    private fun cycleAudio() {
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val all = groups.flatMap { g -> (0 until g.length).map { g to it } }
        if (all.size < 2) return
        val cur = all.indexOfFirst { (g, i) -> g.isTrackSelected(i) }
        val (g, i) = all[(cur + 1) % all.size]
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
        val f = g.getTrackFormat(i)
        val name = listOfNotNull(
            f.language?.let { Locale(it).displayLanguage.ifEmpty { it } },
            f.label,
            when (f.sampleMimeType) {
                MimeTypes.AUDIO_AC3 -> "AC-3"
                MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
                MimeTypes.AUDIO_AAC -> "AAC"
                else -> null
            },
        ).joinToString(" · ").ifEmpty { "${(cur + 1) % all.size + 1}" }
        toast(getString(R.string.audio_track, name))
    }

    private fun toggleSubtitles() {
        val off = !player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, off).build()
        toast(getString(if (off) R.string.subtitles_off else R.string.subtitles_on))
    }

    // ------------------------------------------------------------ remote shortcuts

    private var heldKey = -1
    private var heldTriggered = false
    private val holdAction = Runnable {
        val code = heldKey
        val key = longBinding(code)
        if (active && key != null && listPanel.visibility != View.VISIBLE && grid.visibility != View.VISIBLE) {
            heldTriggered = true
            runShortcut(Cfg.binding(this, key))
        }
    }

    private fun longBinding(code: Int): String? = when (code) {
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> Cfg.LONG_OK
        KeyEvent.KEYCODE_DPAD_LEFT -> Cfg.LONG_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Cfg.LONG_RIGHT
        else -> null
    }

    private fun startLongPress(code: Int, event: KeyEvent): Boolean {
        val key = longBinding(code) ?: return false
        if (Cfg.binding(this, key) == Cfg.NONE) return false
        if (event.repeatCount == 0) {
            cancelLongPress()
            heldKey = code
            heldTriggered = false
            main.postDelayed(holdAction, 550)
        }
        // Remote key repeats must not repeatedly trigger a short-press action.
        return true
    }

    private fun cancelLongPress() {
        main.removeCallbacks(holdAction)
        heldKey = -1
    }

    private fun colourShortcut(binding: String, original: () -> Unit) {
        val action = Cfg.binding(this, binding)
        if (action == Cfg.ORIGINAL) original() else runShortcut(action)
    }

    private fun toggleAutomaticCard() {
        val on = !tunerInfo
        prefs().edit().putBoolean("tuner_info", on).apply()
        toast(getString(R.string.tuner_info) + ": " + getString(if (on) R.string.on else R.string.off))
        if (on) showCard() else cardUntil = 0
    }

    private fun runShortcut(action: Int) {
        when (action) {
            Cfg.SHOW_OSD -> {
                showOsd(seconds = maxOf(Prefs.osdSeconds(this), 10))
                if (tunerInfo) showCard()
            }
            Cfg.SHOW_CARD -> showCard(seconds = 10)
            Cfg.OPEN_LIST -> openList()
            Cfg.OPEN_GUIDE -> openGuide(index)
            Cfg.CHOOSE_SERVER -> chooseServer()
            Cfg.LAST_CHANNEL -> if (previous >= 0) tune(previous)
            Cfg.AUDIO -> cycleAudio()
            Cfg.SUBTITLES -> toggleSubtitles()
            Cfg.RECORD -> recordCurrent()
            // NONE is intentionally inert. ORIGINAL is only valid for the colour buttons.
        }
    }

    // ------------------------------------------------------------ keys

    /** GUIDE before any view (PlayerView) gets the key. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_GUIDE || event.keyCode == KeyEvent.KEYCODE_TV_DATA_SERVICE) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (grid.visibility == View.VISIBLE) {
                    closePanels()
                } else {
                    openGuide(if (listPanel.visibility == View.VISIBLE) list.selectedItemPosition.takeIf { it >= 0 } ?: index else index)
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == heldKey) {
            val longPress = heldTriggered
            cancelLongPress()
            if (!longPress && active && listPanel.visibility != View.VISIBLE && grid.visibility != View.VISIBLE) {
                performPlaybackKey(keyCode)
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (grid.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                closePanels()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        if (listPanel.visibility == View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> closePanels()
                KeyEvent.KEYCODE_DPAD_LEFT -> chooseServer()
                KeyEvent.KEYCODE_DPAD_RIGHT -> openGuide(list.selectedItemPosition.takeIf { it >= 0 } ?: index)
                else -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        if (startLongPress(keyCode, event)) return true
        if (performPlaybackKey(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }

    /** The old short-press mapping is preserved unless a colour key is explicitly rebound. */
    private fun performPlaybackKey(keyCode: Int): Boolean {
        when (keyCode) {
            // like a TV remote: up / CH+ = next channel, down / CH- = previous
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> tune(index + 1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> tune(index - 1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU -> openList()
            KeyEvent.KEYCODE_DPAD_RIGHT -> openGuide(index)
            // INFO / left: OSD on or off (and the tuner card, if it is switched on)
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (osd.visibility == View.VISIBLE) {
                    hideOsd()
                } else {
                    showOsd(seconds = maxOf(Prefs.osdSeconds(this), 10))
                    if (tunerInfo) showCard()
                }
            }
            KeyEvent.KEYCODE_BACK -> if (osd.visibility == View.VISIBLE) hideOsd() else return false
            KeyEvent.KEYCODE_LAST_CHANNEL -> if (previous >= 0) tune(previous)
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_MEDIA_RECORD -> recordCurrent()
            KeyEvent.KEYCODE_PROG_GREEN -> colourShortcut(Cfg.GREEN) { cycleAudio() }
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> cycleAudio()
            KeyEvent.KEYCODE_PROG_YELLOW -> colourShortcut(Cfg.YELLOW) { toggleSubtitles() }
            KeyEvent.KEYCODE_CAPTIONS -> toggleSubtitles()
            KeyEvent.KEYCODE_PROG_BLUE -> colourShortcut(Cfg.BLUE) { toggleAutomaticCard() }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                digits += (keyCode - KeyEvent.KEYCODE_0).toString()
                findViewById<TextView>(R.id.digits).apply {
                    text = digits
                    visibility = View.VISIBLE
                }
                main.removeCallbacks(digitsDone)
                main.postDelayed(digitsDone, 1500)
            }
            else -> return false
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        applyCardLayout()
    }

    override fun onStart() {
        super.onStart()
        active = true
        rateBytes = -1
        main.removeCallbacks(rateTick)
        main.post(rateTick)
    }

    override fun onStop() {
        cancelLongPress()
        active = false
        tuneSeq++
        loadSeq++
        recovery.cancel()
        main.removeCallbacks(rateTick)
        player.stop()
        super.onStop()
    }

    override fun onRestart() {
        super.onRestart()
        active = true
        if (index >= 0) tune(index, banner = false) else loadServer()
    }

    override fun onDestroy() {
        active = false
        tuneSeq++
        loadSeq++
        recovery.cancel()
        super.onDestroy()
        player.release()
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = channels.size
        override fun getItem(position: Int) = channels[position]
        override fun getItemId(position: Int) = channels[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(this@LiveActivity).inflate(R.layout.row_channel, parent, false)
            val ch = channels[position]
            v.findViewById<TextView>(R.id.number).text = ch.number.toString()
            v.findViewById<TextView>(R.id.name).text =
                if (activeRecording(ch.id) != null) "${ch.name}  ·  REC" else ch.name
            v.findViewById<TextView>(R.id.now).text = nowNext(ch).first?.title ?: ""
            Logos.load(this@LiveActivity, ch.icon, v.findViewById<ImageView>(R.id.logo))
            return v
        }
    }
}
