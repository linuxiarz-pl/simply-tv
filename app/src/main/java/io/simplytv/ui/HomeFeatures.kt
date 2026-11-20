package io.simplytv.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.ui.PlayerView
import io.simplytv.R
import io.simplytv.ServerConfig
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** Shared plumbing of the lineup-based homes: background fetch, refresh, time texts. */
internal abstract class LineupHome(protected val a: MainActivity) : HomeFeature {
    protected val ui = Handler(Looper.getMainLooper())
    protected var server: ServerConfig = ServerConfig.load(a)
    protected var lineup: Lineup? = null
    protected var channels: List<LineupChannel> = emptyList()
    private var generation = 0
    private var loading = false
    private val time = DateFormat.getTimeInstance(DateFormat.SHORT)

    override fun start() {
        stop()
        server = ServerConfig.load(a)
        if (!server.configured) {
            onFailed(a.getString(R.string.not_configured))
            return
        }
        load(maxAgeMs = 60_000, first = true)
    }

    private fun load(maxAgeMs: Long, first: Boolean) {
        if (loading) return
        loading = true
        val g = generation
        val srv = server
        io.execute {
            var error: String? = null
            val l = try {
                Lineups.fetch(a.applicationContext, srv, maxAgeMs)
            } catch (e: Exception) {
                error = e.message ?: e.toString()
                null
            }
            ui.post {
                loading = false
                if (g != generation || a.isFinishing || a.isDestroyed) return@post
                if (l == null) {
                    if (first) onFailed(error ?: "")
                    return@post
                }
                lineup = l
                channels = l.channels
                onLineup(first)
            }
        }
    }

    /** Programme texts age every tick; the lineup itself is fetched again once a minute. */
    override fun tick() {
        val l = lineup ?: return
        if (System.currentTimeMillis() - l.fetchedAt > 60_000) load(maxAgeMs = 0, first = false) else onTick()
    }

    override fun stop() {
        generation++
        loading = false
        ui.removeCallbacksAndMessages(null)
    }

    protected abstract fun onLineup(first: Boolean)
    protected abstract fun onFailed(message: String)
    protected open fun onTick() = onLineup(false)

    protected fun span(p: Prog) = time.format(Date(p.start * 1000)) + "–" + time.format(Date(p.stop * 1000))

    protected fun nextLine(ch: LineupChannel): String? =
        ch.upcoming()?.let { a.getString(R.string.lineup_next, time.format(Date(it.start * 1000)), it.title) }

    /** "12 channels · 3 on air · tuners 1 of 2 free · 1 recording" */
    protected fun statusLine(l: Lineup): String {
        val parts = arrayListOf(a.getString(R.string.lineup_status, l.channels.size, l.onAirCount))
        if (l.tunersTotal != null && l.tunersFree != null && l.tunersTotal > 0) {
            parts.add(a.getString(R.string.lineup_tuners, l.tunersFree, l.tunersTotal))
        }
        if (l.recordingCount > 0) parts.add(a.getString(R.string.lineup_recording, l.recordingCount))
        return parts.joinToString("  ·  ")
    }

    protected fun lastIndex(): Int {
        val ch = LivePreview.lastChannel(a, server, channels) ?: return 0
        return channels.indexOf(ch).coerceAtLeast(0)
    }

    companion object {
        val io = Executors.newFixedThreadPool(2)
    }
}

/** Channel logo, or no space taken at all when the channel has none. */
internal fun showLogo(ctx: Context, ch: LineupChannel, view: ImageView, srv: ServerConfig) {
    view.visibility = if (ch.icon.isBlank()) View.GONE else View.VISIBLE
    Logos.load(ctx, ch.icon, view, srv)
}

/** Remembers [ch] as the channel the full-screen player opens on [srv]. */
internal fun rememberChannel(ctx: Context, srv: ServerConfig, ch: LineupChannel) {
    val key = "last_channel_${srv.id}"
    ctx.getSharedPreferences("live", Context.MODE_PRIVATE).edit()
        .putLong(key, ch.id).putInt("${key}_number", ch.number).putString("${key}_name", ch.name).apply()
}

// ---------------------------------------------------------------- Cinema Live

/** The last channel plays muted behind the whole home; CH+/CH- changes it. */
internal class CinemaHome(activity: MainActivity) : LineupHome(activity) {
    private val player: PlayerView = a.findViewById(R.id.cinema_player)
    private val logo: ImageView = a.findViewById(R.id.cinema_logo)
    private val channelText: TextView = a.findViewById(R.id.cinema_channel)
    private val title: TextView = a.findViewById(R.id.cinema_title)
    private val meta: TextView = a.findViewById(R.id.cinema_meta)
    private val progress: ProgressBar = a.findViewById(R.id.cinema_progress)
    private val dot: View = a.findViewById(R.id.cinema_live_dot)
    private val preview = LivePreview(a, player, { state, _ -> render(state) }, single = true)
    private var current: LineupChannel? = null

    init {
        a.findViewById<View>(R.id.live).setOnClickListener { LivePreview.watch(a, server, current) }
    }

    override fun onLineup(first: Boolean) {
        if (channels.isEmpty()) {
            onFailed(a.getString(R.string.lineup_empty))
            return
        }
        val ch = channels.firstOrNull { it.id == current?.id } ?: channels[lastIndex()]
        show(ch)
        if (first) preview.play(server, ch)
    }

    override fun onFailed(message: String) {
        channelText.setText(R.string.home_cinema_label)
        title.setText(R.string.watch_title)
        meta.text = a.getString(R.string.lineup_failed, message)
        progress.visibility = View.INVISIBLE
        render(LivePreview.State.FAILED)
    }

    private fun show(ch: LineupChannel) {
        current = ch
        val now = ch.current()
        channelText.text = ch.label.uppercase()
        title.text = now?.title ?: ch.name
        meta.text = listOfNotNull(now?.let { span(it) } ?: a.getString(R.string.lineup_no_epg), nextLine(ch))
            .joinToString("  ·  ")
        progress.visibility = if (now != null) View.VISIBLE else View.INVISIBLE
        now?.let { progress.progress = it.progress() }
        Logos.load(a, ch.icon, logo, server)
        render(preview.state)
    }

    private fun render(state: LivePreview.State) {
        val playing = state == LivePreview.State.PLAYING
        logo.visibility = if (playing || current?.icon.isNullOrBlank()) View.GONE else View.VISIBLE
        dot.visibility = if (playing) View.VISIBLE else View.GONE
    }

    override fun zap(focus: View?, delta: Int): Boolean {
        val next = LivePreview.step(channels, current, delta) ?: return false
        rememberChannel(a, server, next)
        show(next)
        preview.play(server, next, delayMs = 450)
        return true
    }

    override fun onTick() {
        current?.let { show(it) }
    }

    override fun stop() {
        super.stop()
        preview.stop()
    }
}

// ---------------------------------------------------------------- Channel Surf

/** Lineup on the left; the highlighted channel plays muted on the right. */
internal class SurfHome(activity: MainActivity) : LineupHome(activity) {
    private val list: ListView = a.findViewById(R.id.surf_list)
    private val empty: TextView = a.findViewById(R.id.surf_empty)
    private val status: TextView = a.findViewById(R.id.surf_status)
    private val logo: ImageView = a.findViewById(R.id.surf_logo)
    private val message: TextView = a.findViewById(R.id.surf_message)
    private val badge: TextView = a.findViewById(R.id.surf_badge)
    private val channelChip: TextView = a.findViewById(R.id.surf_channel)
    private val title: TextView = a.findViewById(R.id.surf_title)
    private val timeText: TextView = a.findViewById(R.id.surf_time)
    private val progress: ProgressBar = a.findViewById(R.id.surf_progress)
    private val summary: TextView = a.findViewById(R.id.surf_summary)
    private val next: TextView = a.findViewById(R.id.surf_next)
    private val preview = LivePreview(a, a.findViewById(R.id.surf_player), { state, _ -> render(state) }, single = true)
    private val adapter = ChannelAdapter(R.layout.surf_row) { v, ch -> bindRow(v, ch) }
    private var shown: LineupChannel? = null

    init {
        list.adapter = adapter
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                channels.getOrNull(position)?.let { select(it) }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        list.setOnItemClickListener { _, _, position, _ ->
            channels.getOrNull(position)?.let { LivePreview.watch(a, server, it) }
        }
        a.findViewById<View>(R.id.live).setOnClickListener { LivePreview.watch(a, server, shown) }
    }

    override fun onLineup(first: Boolean) {
        val keep = shown?.id
        adapter.items = channels
        empty.visibility = if (channels.isEmpty()) View.VISIBLE else View.GONE
        empty.setText(R.string.lineup_empty)
        lineup?.let { status.text = statusLine(it) }
        if (channels.isEmpty()) return
        val index = channels.indexOfFirst { it.id == keep }.takeIf { it >= 0 } ?: lastIndex()
        list.setSelection(index)
        if (first) {
            list.requestFocus()
            select(channels[index])
        } else {
            shown?.let { s -> channels.firstOrNull { it.id == s.id }?.let { details(it) } }
        }
    }

    override fun onFailed(message: String) {
        adapter.items = emptyList()
        empty.visibility = View.VISIBLE
        empty.text = a.getString(R.string.lineup_failed, message)
    }

    private fun select(ch: LineupChannel) {
        if (ch.id == shown?.id && preview.state != LivePreview.State.FAILED) return
        details(ch)
        preview.play(server, ch, delayMs = 600)
    }

    private fun details(ch: LineupChannel) {
        shown = ch
        val now = ch.current()
        channelChip.text = ch.label
        title.text = now?.title ?: a.getString(R.string.lineup_no_epg)
        timeText.text = now?.let { span(it) } ?: ""
        progress.visibility = if (now != null) View.VISIBLE else View.INVISIBLE
        now?.let { progress.progress = it.progress() }
        summary.text = now?.summary ?: ""
        summary.visibility = if (now?.summary.isNullOrBlank()) View.GONE else View.VISIBLE
        next.text = nextLine(ch) ?: ""
        Logos.load(a, ch.icon, logo, server)
        render(preview.state)
    }

    private fun render(state: LivePreview.State) {
        val playing = state == LivePreview.State.PLAYING
        badge.visibility = if (playing) View.VISIBLE else View.GONE
        logo.visibility = if (playing || shown?.icon.isNullOrBlank()) View.GONE else View.VISIBLE
        badge.setText(if (LivePreview.soundEnabled(a)) R.string.preview_live_sound else R.string.preview_live)
        message.visibility = if (playing) View.GONE else View.VISIBLE
        message.setText(when (state) {
            LivePreview.State.LOADING -> R.string.preview_loading
            LivePreview.State.DISABLED -> R.string.preview_disabled
            else -> R.string.preview_unavailable
        })
    }

    private fun bindRow(v: View, ch: LineupChannel) {
        val now = ch.current()
        v.findViewById<TextView>(R.id.s_number).text = if (ch.number > 0) ch.number.toString() else ""
        v.findViewById<TextView>(R.id.s_name).text = ch.name
        v.findViewById<TextView>(R.id.s_now).text = now?.title ?: a.getString(R.string.lineup_no_epg)
        val bar = v.findViewById<ProgressBar>(R.id.s_progress)
        bar.visibility = if (now != null) View.VISIBLE else View.INVISIBLE
        now?.let { bar.progress = it.progress() }
        v.findViewById<View>(R.id.s_air).visibility = if (ch.onAir) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.s_rec).visibility = if (ch.recording) View.VISIBLE else View.GONE
        showLogo(a, ch, v.findViewById(R.id.s_logo), server)
    }

    /** CH+/CH- walks the list (also when the preview or a shortcut has the focus). */
    override fun zap(focus: View?, delta: Int): Boolean {
        val ch = LivePreview.step(channels, shown, delta) ?: return false
        list.setSelection(channels.indexOf(ch))
        select(ch)
        return true
    }

    override fun onTick() {
        adapter.notifyDataSetChanged()
        shown?.let { details(it) }
    }

    override fun stop() {
        super.stop()
        shown = null
        preview.stop()
    }
}

// ---------------------------------------------------------------- Channel Wall

/** Every channel as a card: now, progress, next; OK watches it. */
internal class WallHome(activity: MainActivity) : LineupHome(activity) {
    private val grid: GridView = a.findViewById(R.id.wall_grid)
    private val empty: TextView = a.findViewById(R.id.wall_empty)
    private val status: TextView = a.findViewById(R.id.wall_status)
    private val adapter = ChannelAdapter(R.layout.wall_card) { v, ch -> bindCard(v, ch) }

    init {
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            channels.getOrNull(position)?.let { LivePreview.watch(a, server, it) }
        }
    }

    override fun onLineup(first: Boolean) {
        val selected = channels.getOrNull(grid.selectedItemPosition)?.id
        adapter.items = channels
        empty.visibility = if (channels.isEmpty()) View.VISIBLE else View.GONE
        empty.setText(R.string.lineup_empty)
        lineup?.let { status.text = statusLine(it) }
        if (first && channels.isNotEmpty()) grid.setSelection(lastIndex())
        else if (selected != null) channels.indexOfFirst { it.id == selected }.takeIf { it >= 0 }?.let { grid.setSelection(it) }
    }

    override fun onFailed(message: String) {
        adapter.items = emptyList()
        empty.visibility = View.VISIBLE
        empty.text = a.getString(R.string.lineup_failed, message)
    }

    private fun bindCard(v: View, ch: LineupChannel) {
        val now = ch.current()
        v.findViewById<TextView>(R.id.w_name).text = ch.label
        v.findViewById<TextView>(R.id.w_now).text = now?.title ?: a.getString(R.string.lineup_no_epg)
        val bar = v.findViewById<ProgressBar>(R.id.w_progress)
        bar.visibility = if (now != null) View.VISIBLE else View.INVISIBLE
        now?.let { bar.progress = it.progress() }
        v.findViewById<TextView>(R.id.w_next).text = nextLine(ch) ?: ""
        v.findViewById<View>(R.id.w_air).visibility = if (ch.onAir) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.w_rec).visibility = if (ch.recording) View.VISIBLE else View.GONE
        showLogo(a, ch, v.findViewById(R.id.w_logo), server)
    }

    override fun onTick() = adapter.notifyDataSetChanged()
}

// ---------------------------------------------------------------- OLED Ambient / Window / Orbit

/**
 * The OLED styles: a quiet live channel (dimmed backdrop, framed window or circle) around a
 * large clock. Effects stay subtle and cheap: a cross-fade when the channel changes, a halo
 * that breathes, a very slow zoom of the backdrop, blur where Android 12+ offers it, and a
 * few dp of drift every minute so nothing stays lit on the same pixels.
 */
internal class AmbientHome(activity: MainActivity) : LineupHome(activity) {
    private val player: PlayerView = a.findViewById(R.id.amb_player)
    private val logo: ImageView? = a.findViewById(R.id.amb_logo)
    private val channelText: TextView = a.findViewById(R.id.amb_channel)
    private val title: TextView = a.findViewById(R.id.amb_title)
    private val meta: TextView? = a.findViewById(R.id.amb_meta)
    private val progress: ProgressBar = a.findViewById(R.id.amb_progress)
    private val glow: View? = a.findViewById(R.id.amb_glow)
    private val drift: View? = a.findViewById(R.id.amb_drift)
    private val frame: View? = a.findViewById(R.id.amb_frame)
    private val videoAlpha = player.alpha
    private val effects = (player.tag as? String).orEmpty().split(",")
    private val preview = LivePreview(a, player, { state, _ -> render(state) }, single = true)
    private val animators = ArrayList<android.animation.Animator>()
    private var current: LineupChannel? = null
    private var ticks = 0
    private val random = java.util.Random()

    init {
        a.findViewById<View>(R.id.live).setOnClickListener { LivePreview.watch(a, server, current) }
        // clip the video to the frame's own shape (rounded window, circle)
        frame?.apply {
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        if ("blur" in effects && android.os.Build.VERSION.SDK_INT >= 31) {
            player.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(14f, 14f, android.graphics.Shader.TileMode.CLAMP))
        }
        player.alpha = 0f
    }

    override fun start() {
        super.start()
        animators.forEach { it.cancel() }
        animators.clear()
        glow?.let {
            animators.add(android.animation.ObjectAnimator.ofFloat(it, View.ALPHA, 0.18f, 0.75f).apply {
                duration = 3800
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                start()
            })
        }
        if ("zoom" in effects) {
            animators.add(android.animation.ObjectAnimator.ofPropertyValuesHolder(player,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.08f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.08f)).apply {
                duration = 45_000
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                interpolator = android.view.animation.LinearInterpolator()
                start()
            })
        }
    }

    override fun onLineup(first: Boolean) {
        if (channels.isEmpty()) {
            onFailed(a.getString(R.string.lineup_empty))
            return
        }
        val ch = channels.firstOrNull { it.id == current?.id } ?: channels[lastIndex()]
        show(ch)
        if (first) preview.play(server, ch)
    }

    override fun onFailed(message: String) {
        channelText.text = ""
        title.setText(R.string.watch_title)
        meta?.text = a.getString(R.string.lineup_failed, message)
        progress.visibility = View.INVISIBLE
        render(LivePreview.State.FAILED)
    }

    private fun show(ch: LineupChannel) {
        current = ch
        val now = ch.current()
        channelText.text = ch.label.uppercase()
        title.text = now?.title ?: ch.name
        meta?.text = listOfNotNull(now?.let { span(it) }, nextLine(ch)).joinToString("  ·  ")
        progress.visibility = if (now != null) View.VISIBLE else View.INVISIBLE
        now?.let { progress.progress = it.progress() }
        logo?.let { Logos.load(a, ch.icon, it, server) }
        render(preview.state)
    }

    private fun render(state: LivePreview.State) {
        val playing = state == LivePreview.State.PLAYING
        // fade the picture in once the first frame is there, out while a new channel loads
        player.animate().cancel()
        player.animate().alpha(if (playing) videoAlpha else 0f).setDuration(if (playing) 1200 else 300).start()
        logo?.visibility = if (playing || current?.icon.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    override fun zap(focus: View?, delta: Int): Boolean {
        val next = LivePreview.step(channels, current, delta) ?: return false
        rememberChannel(a, server, next)
        show(next)
        preview.play(server, next, delayMs = 450)
        return true
    }

    override fun onTick() {
        current?.let { show(it) }
        // every minute (4 ticks): move the content a little, never far from its place
        if (++ticks % 4 == 0) drift?.let {
            val d = a.resources.displayMetrics.density
            it.animate().translationX((random.nextInt(29) - 14) * d).translationY((random.nextInt(21) - 10) * d)
                .setDuration(4000).start()
        }
    }

    override fun stop() {
        super.stop()
        animators.forEach { it.cancel() }
        animators.clear()
        player.animate().cancel()
        player.alpha = 0f
        preview.stop()
    }
}

/** Adapter over a lineup for ListView / GridView rows. */
internal class ChannelAdapter(
    private val layout: Int,
    private val bind: (View, LineupChannel) -> Unit,
) : BaseAdapter() {
    var items: List<LineupChannel> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = items[position].id
    override fun hasStableIds() = true

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(parent.context).inflate(layout, parent, false)
        bind(v, items[position])
        return v
    }
}
