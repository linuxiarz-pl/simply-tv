package io.simplytv.ui

import io.simplytv.osd.Detail
import io.simplytv.osd.Osd
import io.simplytv.osd.OsdChip
import io.simplytv.osd.OsdData
import io.simplytv.osd.OsdPrefs
import io.simplytv.card.CardPrefs
import io.simplytv.card.CardStyle
import io.simplytv.card.TunerCard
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
import io.simplytv.player.PlaybackErrors
import io.simplytv.player.PlaybackLog
import io.simplytv.player.PlaybackRecovery
import io.simplytv.player.Players
import io.simplytv.player.RetryBackoff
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
/** Guide refresh interval while watching. */
private const val EPG_REFRESH_MS = 30 * 60_000L

class LiveActivity : LookActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val recovery = PlaybackRecovery(main)
    private val backoff = RetryBackoff()
    /** Shows why the picture is gone, unless the first quick reconnect brings it back. */
    private var outageReason = ""
    private val outageNote = Runnable { if (active) showMessage(getString(R.string.reconnecting, outageReason)) }
    /** Tunnelling in use: the setting, or off on a channel where the TV's video path failed. */
    private var tunneling = true
    private var active = true
    private val io = Executors.newFixedThreadPool(2)
    private lateinit var player: ExoPlayer
    private lateinit var listPanel: LinearLayout
    private lateinit var list: ListView
    private lateinit var grid: EpgGridView
    private lateinit var osd: FrameLayout
    private lateinit var osdView: Osd
    private lateinit var message: TextView
    private lateinit var card: FrameLayout
    private lateinit var tunerCard: TunerCard
    private val spark get() = tunerCard.sig
    private val cpuSpark get() = tunerCard.cpu
    private val rateSpark get() = tunerCard.rate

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
            ensureEpgFresh()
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

    /** When the guide was last fetched (it is refreshed every [EPG_REFRESH_MS] while watching). */
    private var epgAt = 0L
    /** A guide fetch is running (no second one is started meanwhile). */
    private var epgLoading = false
    /** Wall-clock time before which a failed guide fetch is not retried. */
    private var epgRetryAt = 0L

    /**
     * Fetches the guide again when it is old, when the programme on air of the watched channel
     * has ended or when nothing is on air according to it. Uses the wall clock: Handler delays
     * stand still while the device sleeps, so [epgTick] alone can leave the guide hours old.
     */
    private fun ensureEpgFresh() {
        if (!active || channels.isEmpty() || epgLoading) return
        val nowMs = System.currentTimeMillis()
        if (nowMs < epgRetryAt) return
        val stale = nowMs - epgAt > EPG_REFRESH_MS || nowMs < epgAt // clock moved back
        val l = channels.getOrNull(index)?.let { events[it.id] }.orEmpty()
        val i = current(l, nowMs / 1000)
        // the channel has a guide but nothing on air, or an implausibly long programme
        // (an open-ended entry): ask again, but not more than every 5 minutes
        val doubtful = l.isNotEmpty() && (i < 0 || l[i].stop - l[i].start > 8 * 3600) &&
            nowMs - epgAt > 5 * 60_000L
        if (stale || doubtful) refreshEpg()
    }

    /** Fetches the guide and recordings again, so "now" in the list, OSD and grid stays current. */
    private val epgTick = object : Runnable {
        override fun run() {
            refreshEpg()
            main.postDelayed(this, EPG_REFRESH_MS)
        }
    }

    /** While the channel list is open: rebinds its rows, so the programme on air moves on. */
    private val listTick = object : Runnable {
        override fun run() {
            if (!active || listPanel.visibility != View.VISIBLE) return
            adapter.notifyDataSetChanged()
            main.postDelayed(this, 30_000)
        }
    }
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
        OsdPrefs.migrate(this)
        osdView = Osd(this, osd) { view, icon -> Logos.load(this, icon ?: "", view) }
        message = findViewById(R.id.message)
        card = findViewById(R.id.tuner_card)
        CardPrefs.migrate(this)
        tunerCard = TunerCard(this, card)
        applyOsdLayout()
        applyCardLayout()
        tunneling = Players.tunneling(this)
        player = Players.create(this, live = true, meter = meter, tunneling = tunneling)
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                decoder = decoderName
            }
        })
        findViewById<PlayerView>(R.id.player).player = player
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                recovery.cancel()
                onPlaying()
            }

            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        recovery.cancel()
                        // radio: there will be no first frame to wait for
                        if (player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }) onPlaying()
                    }
                    Player.STATE_BUFFERING -> {
                        val seq = tuneSeq
                        recovery.watchBuffering {
                            if (active && seq == tuneSeq && player.playbackState == Player.STATE_BUFFERING) {
                                player.stop()
                                PlaybackLog.note(this@LiveActivity, getString(R.string.stream_stalled))
                                reconnect(getString(R.string.stream_stalled))
                            }
                        }
                    }
                    Player.STATE_ENDED -> {
                        PlaybackLog.note(this@LiveActivity, getString(R.string.stream_ended))
                        reconnect(getString(R.string.stream_ended))
                    }
                    else -> recovery.cancelBuffering()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                PlaybackLog.error(this@LiveActivity, error)
                // the TV's own video path failed again on this channel: try without tunnelling
                if (tunneling && backoff.failedBefore(android.os.SystemClock.elapsedRealtime()) && PlaybackErrors.onDevice(error)) {
                    tunneling = false
                    Players.setTunneling(player, false)
                    PlaybackLog.note(this@LiveActivity, getString(R.string.diag_no_tunnel))
                }
                reconnect(PlaybackErrors.describe(this@LiveActivity, error))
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
        hideCard()
        cardPolling = false
        cardPollGeneration++
        resetCardHistory(resetRate = true)
        osdSignal = null
        osdSignalAt = 0
        osdBytes = -1
        osdRate = null
        channels = emptyList()
        events = emptyMap()
        epgLoading = false
        epgRetryAt = 0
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
                    epgAt = System.currentTimeMillis()
                    main.removeCallbacks(epgTick)
                    main.postDelayed(epgTick, EPG_REFRESH_MS)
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

    private fun refreshEpg() {
        if (!active || channels.isEmpty() || epgLoading) return
        val seq = loadSeq
        val srvId = serverId
        epgLoading = true
        io.execute {
            try {
                val snap = EpgSync.fetch(this, epgDays = 2)
                main.post {
                    epgLoading = false
                    if (!active || seq != loadSeq || srvId != serverId) return@post
                    epgAt = System.currentTimeMillis()
                    epgRetryAt = 0
                    events = snap.events.groupBy { it.channelId }.mapValues { (_, l) -> l.sortedBy { it.start } }
                    dvr.clear()
                    dvr.addAll(snap.dvr)
                    adapter.notifyDataSetChanged()
                    if (grid.visibility == View.VISIBLE) grid.updateEvents(events)
                    updateRec()
                    if (osd.visibility == View.VISIBLE) channels.getOrNull(index)?.let { fillProgrammes(it) }
                }
            } catch (e: Exception) {
                android.util.Log.w("LiveActivity", "guide refresh failed: ${e.message}")
                main.post {
                    epgLoading = false
                    epgRetryAt = System.currentTimeMillis() + 60_000L // try again in a minute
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

    /** Picture (or the sound of a radio channel) is there. */
    private fun onPlaying() {
        backoff.playing(android.os.SystemClock.elapsedRealtime())
        main.removeCallbacks(outageNote)
        message.visibility = View.GONE
    }

    private fun showMessage(text: String) {
        main.removeCallbacks(outageNote)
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
        val wait = backoff.next(android.os.SystemClock.elapsedRealtime())
        outageReason = reason
        main.removeCallbacks(outageNote)
        // a short drop-out usually ends with the first reconnect: no message for that one
        if (backoff.attempt > 1) outageNote.run() else main.postDelayed(outageNote, 2500)
        recovery.retry(wait) {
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
        if (changed || banner) {
            // chosen by the viewer, not a reconnect: a fresh start
            backoff.reset()
            main.removeCallbacks(outageNote)
            if (message.visibility == View.VISIBLE) showMessage(getString(R.string.loading))
            if (tunneling != Players.tunneling(this)) {
                tunneling = Players.tunneling(this)
                Players.setTunneling(player, tunneling)
            }
        }
        PlaybackLog.channel = "${ch.number} ${ch.name}"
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

    /**
     * The programme on air at `t` in a list sorted by start. When events overlap (an outdated
     * or open-ended entry next to the real schedule) the one that started last wins.
     */
    private fun current(l: List<HEvent>, t: Long): Int =
        l.indexOfLast { it.start <= t && it.stop > t && it.stop > it.start }

    private fun nowNext(ch: HChannel): Pair<HEvent?, HEvent?> {
        val t = System.currentTimeMillis() / 1000
        val l = events[ch.id].orEmpty()
        val i = current(l, t)
        return if (i >= 0) l[i] to l.drop(i + 1).firstOrNull { it.start >= l[i].stop - 60 } else null to l.firstOrNull { it.start > t }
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
        val i = current(l, t)
        return if (i >= 0) {
            Triple(l.take(i).lastOrNull { it.stop <= t }, l[i], l.drop(i + 1).filter { it.start >= l[i].stop - 60 }.take(2))
        } else {
            Triple(l.lastOrNull { it.stop <= t }, null, l.filter { it.start > t }.take(2))
        }
    }

    /** The selected OSD style and its look (Settings → OSD appearance); restyled on every show. */
    private fun applyOsdLayout() {
        osdView.setStyle(OsdPrefs.style(this), OsdPrefs.look(this))
    }

    /** Shows the OSD for `seconds` (programme info, progress, technical details). */
    private fun showOsd(seconds: Int = Prefs.osdSeconds(this)) {
        val ch = channels.getOrNull(index) ?: return
        applyOsdLayout()
        osdUntil = System.currentTimeMillis() + seconds * 1000L
        ensureEpgFresh()
        fillProgrammes(ch)
        updateOsd()
        osd.animate().cancel()
        if (osd.visibility != View.VISIBLE) {
            osd.alpha = 0f
            osd.translationY = if (osdView.slidesFromTop) -40f else 40f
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
        osd.animate().alpha(0f).translationY(if (osdView.slidesFromTop) -40f else 40f)
            .setDuration(160).withEndAction { osd.visibility = View.GONE }.start()
    }

    private fun at(e: HEvent) = fmtTime.format(Date(e.start * 1000)) + "  " + e.title

    /** "2  Name · Programme" for the Card style's neighbouring channels. */
    private fun neighbour(i: Int): String? {
        if (channels.size < 2) return null
        val c = channels[(i + channels.size) % channels.size]
        val now = nowNext(c).first
        return "${c.number}  ${c.name}" + (now?.let { "  ·  ${it.title}" } ?: "")
    }

    /** Programme shown in the OSD's title (rebound when another one starts). */
    private var osdEventId: Long? = null

    private fun fillProgrammes(ch: HChannel) {
        val t = System.currentTimeMillis() / 1000
        val (prev, now, later) = around(ch, t)
        osdEventId = now?.id
        osdView.bind(OsdData(
            number = ch.number.toString(),
            name = ch.name,
            icon = ch.icon,
            title = now?.title ?: getString(R.string.no_programmes),
            time = now?.let { span(it) } ?: "",
            desc = now?.let { it.description.ifEmpty { it.summary }.replace('\n', ' ') } ?: "",
            prev = prev?.let { at(it) },
            next = later.getOrNull(0)?.let { at(it) },
            later = later.getOrNull(1)?.let { at(it) },
            up = neighbour(index - 1),
            down = neighbour(index + 1),
        ))
    }

    /** Every second while the OSD is shown: clock, progress, technical chips. */
    @OptIn(UnstableApi::class)
    private fun updateOsd() {
        val ch = channels.getOrNull(index) ?: return
        val nowMs = System.currentTimeMillis()
        val t = nowMs / 1000
        osdView.setClock(fmtTime.format(Date(nowMs)), android.text.format.DateFormat.format("EEE d MMM", Date(nowMs)).toString())
        val (_, now, _) = around(ch, t)
        if (now?.id != osdEventId) fillProgrammes(ch)
        if (now != null) {
            val total = (now.stop - now.start).coerceAtLeast(1)
            val left = ((now.stop - t + 59) / 60).coerceAtLeast(0)
            osdView.setProgress((t - now.start).toFloat() / total, getString(R.string.osd_left, left))
        } else {
            osdView.setProgress(null, "")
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
        // signal from the server, every 2 s while the OSD shows technical details
        val look = osdView.look
        if (look.tech && look.detail != Detail.MINIMAL && nowMs - osdSignalAt >= 2000) {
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

    @OptIn(UnstableApi::class)
    private fun renderChips(ch: HChannel) {
        val chips = ArrayList<OsdChip>()
        val text = getColor(R.color.text)
        if (activeRecording(ch.id) != null) chips.add(OsdChip("REC", text, rec = true))
        player.videoFormat?.let { f ->
            if (f.width > 0) {
                val tag = when {
                    f.height >= 2160 -> "UHD"
                    f.height >= 1080 -> "Full HD"
                    f.height >= 720 -> "HD"
                    else -> "SD"
                }
                val fps = if (f.frameRate > 0) " %.0f fps".format(Locale.ROOT, f.frameRate) else ""
                chips.add(OsdChip("$tag  ${f.width}×${f.height}$fps", text))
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
            listOfNotNull(codec, chs).takeIf { it.isNotEmpty() }?.let { chips.add(OsdChip(it.joinToString(" "), text)) }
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
                chips.add(OsdChip(txt, color))
            }
        }
        osdRate?.takeIf { it > 0 }?.let { chips.add(OsdChip(mbit(it), getColor(R.color.blue))) }
        osdView.setChips(chips)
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

    /** Builds the card in the chosen style; the charts and their history are kept. */
    private fun applyCardLayout() {
        val chosen = CardPrefs.style(this)
        val style = if (cardExpanded) CardStyle.CHARTS else chosen
        val look = CardPrefs.look(this, style).let {
            if (!cardExpanded) it
            // expanded: every chart, full width, in the corner of the chosen card
            else it.copy(signal = true, cpu = true, rate = true, charts = true, details = true,
                width = 2, corner = CardPrefs.look(this, chosen).corner)
        }
        val window = look.window.toLong()
        if (lastCardWindow != 0L && lastCardWindow != window) {
            // Re-read the server's full history for the new window, keeping the
            // original cross-server reset and late-response protection intact.
            resetCardHistory(resetRate = false)
        }
        lastCardWindow = window
        if (!cardBuilt || style != tunerCard.style || look != tunerCard.look) {
            tunerCard.apply(style, look)
            cardBuilt = true
        }
    }

    private var cardBuilt = false
    /** The card shows the full charts (second press of INFO / the card shortcut). */
    private var cardExpanded = false

    /** Card hidden → shown; shown → full charts; full charts → back to the chosen card and hidden. */
    private fun cycleCard(seconds: Int) {
        when {
            card.visibility != View.VISIBLE -> showCard(seconds)
            !cardExpanded -> {
                cardExpanded = true
                applyCardLayout()
                showCard(maxOf(seconds, 20))
            }
            else -> hideCard()
        }
    }

    private fun hideCard() {
        cardUntil = 0
        card.visibility = View.GONE
        if (cardExpanded) {
            cardExpanded = false
            applyCardLayout()
        }
    }

    /** Shows the tuner card for a few seconds, refreshing it every second from the server. */
    private fun showCard(seconds: Int = 8) {
        cardUntil = System.currentTimeMillis() + seconds * 1000L
        if (card.visibility != View.VISIBLE) {
            // charts keep their data; the next poll adds what the server saw meanwhile
            tunerCard.state.loading = true
            tunerCard.refresh()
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
            hideCard()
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
        if (tunneling) parts.add("tunnel")
        if (decoder.isNotEmpty()) parts.add(decoder.removePrefix("OMX.").removePrefix("c2."))
        tunerCard.state.video = parts.joinToString(" · ")
        tunerCard.state.videoBad = parts.any { it.startsWith("drop") }
        tunerCard.refresh()
    }

    private fun renderRate(rate: Double?, mux: Long?) {
        tunerCard.state.rate = rate
        tunerCard.state.mux = mux
        tunerCard.refresh()
    }

    private fun renderCard(t: JSONObject, rate: Double?) {
        fun str(k: String) = t.optString(k).takeIf { it.isNotEmpty() && it != "null" }
        tunerCard.state.apply {
            loading = false
            locked = t.optBoolean("locked", true)
            name = t.optString("input")
            stream = t.optString("stream")
            sig = num(t, "strength_pct")
            snr = num(t, "snr_db")
            dbm = num(t, "strength_dbm")
            ber = num(t, "ber")
            cpu = num(t, "server_cpu")
            proc = num(t, "server_proc_cpu")
            temp = num(t, "server_temp")
            modulation = str("modulation")
            fec = str("code_rate")
            gi = str("guard_interval")
            unc = t.optLong("unc")
            cc = t.optLong("cc")
            tei = t.optLong("te")
            subs = t.optInt("subs")
            // driver timing (simply-dvb 0.1.14+): slow demodulator reads / pauses in the stream
            val timing = t.has("read_gap_ms") && !t.isNull("read_gap_ms")
            statusMs = if (timing) t.optLong("status_ms") else null
            gapMs = if (timing) t.optLong("read_gap_ms") else null
        }
        renderRate(rate, t.optLong("bps"))
    }

    // ------------------------------------------------------------ guide & recording

    private fun closePanels() {
        listPanel.visibility = View.GONE
        grid.visibility = View.GONE
    }

    private fun openList() {
        listPanel.visibility = View.VISIBLE
        // the rows show the programme on air: rebind them now and every 30 s while open,
        // and fetch the guide again if it is older than a quarter of an hour
        adapter.notifyDataSetChanged()
        main.removeCallbacks(listTick)
        main.postDelayed(listTick, 30_000)
        if (System.currentTimeMillis() - epgAt > 15 * 60_000L) refreshEpg() else ensureEpgFresh()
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
        hideCard()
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
            Cfg.SHOW_CARD -> cycleCard(10)
            Cfg.OPEN_LIST -> openList()
            Cfg.OPEN_GUIDE -> openGuide(index)
            Cfg.CHOOSE_SERVER -> chooseServer()
            Cfg.LAST_CHANNEL -> if (previous >= 0) tune(previous)
            Cfg.AUDIO -> cycleAudio()
            Cfg.SUBTITLES -> toggleSubtitles()
            Cfg.RECORD -> recordCurrent()
            Cfg.SLEEP -> cycleSleep()
            // NONE is intentionally inert. ORIGINAL is only valid for the colour buttons.
        }
    }

    // ------------------------------------------------------------ sleep timer

    private var sleepMinutes = 0
    private val sleepSoon = Runnable { toast(getString(R.string.sleep_soon)) }
    private val sleepNow = Runnable {
        // closes the whole app (a live home screen would go on playing); without a video the
        // TV follows its own screen saver and standby settings
        finishAffinity()
    }

    /** Off → 30 → 60 → 90 → 120 minutes → off. */
    private fun cycleSleep() {
        val o = Cfg.SLEEP_MINUTES
        setSleep(o[(o.indexOf(sleepMinutes) + 1) % o.size])
        toast(if (sleepMinutes == 0) getString(R.string.sleep_off) else getString(R.string.sleep_in, sleepMinutes))
    }

    private fun setSleep(minutes: Int) {
        sleepMinutes = minutes
        main.removeCallbacks(sleepSoon)
        main.removeCallbacks(sleepNow)
        if (minutes == 0) return
        main.postDelayed(sleepSoon, (minutes - 1) * 60_000L)
        main.postDelayed(sleepNow, minutes * 60_000L)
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
            // INFO with the tuner card on screen: full charts, then everything off
            KeyEvent.KEYCODE_INFO -> {
                if (card.visibility == View.VISIBLE) {
                    if (cardExpanded) { hideCard(); hideOsd() } else cycleCard(20)
                } else if (osd.visibility == View.VISIBLE) {
                    hideOsd()
                } else {
                    showOsd(seconds = maxOf(Prefs.osdSeconds(this), 10))
                    if (tunerInfo) showCard()
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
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
        setSleep(0)
        main.removeCallbacks(outageNote)
        backoff.reset()
        active = false
        tuneSeq++
        loadSeq++
        recovery.cancel()
        main.removeCallbacks(rateTick)
        main.removeCallbacks(epgTick)
        main.removeCallbacks(listTick)
        player.stop()
        super.onStop()
    }

    override fun onRestart() {
        super.onRestart()
        active = true
        if (index >= 0) {
            tune(index, banner = false)
            // back after a while: the guide may be stale
            refreshEpg()
            main.removeCallbacks(epgTick)
            main.postDelayed(epgTick, EPG_REFRESH_MS)
        } else loadServer()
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
