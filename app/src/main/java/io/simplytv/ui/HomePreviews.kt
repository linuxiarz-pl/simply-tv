package io.simplytv.ui

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.ui.PlayerView
import io.simplytv.R
import io.simplytv.ServerConfig
import java.util.concurrent.Executors

/**
 * DVB Multi-view: two silent live windows. With two or more servers each window shows one
 * server (the active one first); with a single server both show different channels of it.
 * CH+ / CH- changes the channel of the focused window, OK opens it full screen.
 *
 * Each window owns a separate, non-tunnelled player on a TextureView, with audio disabled;
 * decoders exist only while the home is in the foreground. If a TV has just one decoder,
 * only the window that failed shows a fallback.
 */
internal class HomePreviews(private val activity: MainActivity, private val grid: LinearLayout) : HomeFeature {
    private inner class Tile(val index: Int, val server: ServerConfig?, val root: View) {
        val playerView: PlayerView = root.findViewById(R.id.preview_player)
        val message: TextView = root.findViewById(R.id.preview_message)
        val badge: TextView = root.findViewById(R.id.preview_live_badge)
        val title: TextView = root.findViewById(R.id.preview_server_name)
        val channelText: TextView = root.findViewById(R.id.preview_channel)
        val selected: TextView = root.findViewById(R.id.preview_selected)
        val zapHint: View = root.findViewById(R.id.preview_zap)
        var channels: List<LineupChannel> = emptyList()
        val preview = LivePreview(activity, playerView, { state, _ -> render(this, state) })
    }

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private var generation = 0
    private val tiles = ArrayList<Tile>(2)

    override fun start() {
        stop()
        val token = generation
        val all = ServerConfig.all(activity).filter { it.configured }
        val active = ServerConfig.activeId(activity)
        val ordered = all.sortedWith(compareBy<ServerConfig> { if (it.id == active) 0 else 1 }
            .thenBy { all.indexOf(it) })
        // one server: both windows show it (two channels); otherwise one server per window
        val servers = if (ordered.size == 1) listOf(ordered[0], ordered[0]) else ordered.take(2)
        activity.findViewById<TextView>(R.id.m_multiview_count)?.text = when {
            all.size > 2 -> activity.getString(R.string.preview_server_limit, all.size)
            all.size == 1 -> activity.getString(R.string.preview_one_server)
            else -> activity.getString(R.string.home_multiview_hint)
        }

        for (index in 0..1) {
            val server = servers.getOrNull(index)
            val root = LayoutInflater.from(activity).inflate(R.layout.home_preview_card, grid, false)
            root.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { if (index > 0) marginStart = dp(9) }
            val tile = Tile(index, server, root)
            tiles.add(tile)
            grid.addView(root)
            if (server == null) {
                tile.title.setText(if (all.isEmpty()) R.string.preview_no_server else R.string.preview_add_server)
                tile.channelText.setText(R.string.preview_add_server_hint)
                tile.message.setText(R.string.preview_add_server)
                root.setOnClickListener { activity.startActivity(Intent(activity, ServersActivity::class.java)) }
                continue
            }
            tile.title.text = server.label
            tile.selected.visibility = if (server.id == active && index == 0) View.VISIBLE else View.GONE
            root.setOnClickListener { LivePreview.watch(activity, server, tile.preview.channel) }
            root.setOnFocusChangeListener { _, _ -> showZapHint(tile) }
            tile.message.setText(R.string.preview_loading)
            io.execute {
                val list = try {
                    Lineups.fetch(activity.applicationContext, server).channels
                } catch (_: Exception) {
                    null
                }
                ui.post {
                    if (token != generation || activity.isFinishing) return@post
                    when {
                        list == null -> tile.message.setText(R.string.preview_unavailable)
                        list.isEmpty() -> tile.message.setText(R.string.preview_no_channels)
                        else -> {
                            tile.channels = list
                            val first = initialChannel(tile, list)
                            showLabels(tile, first)
                            showZapHint(tile)
                            tile.preview.play(server, first)
                        }
                    }
                }
            }
        }
    }

    /** Remembered channel of this window; a second window on the same server starts one further. */
    private fun initialChannel(tile: Tile, list: List<LineupChannel>): LineupChannel {
        val server = tile.server!!
        val id = prefs().getLong(key(tile), -1)
        list.firstOrNull { it.id == id }?.let { return it }
        val last = LivePreview.lastChannel(activity, server, list)!!
        val sameServerAsFirst = tile.index == 1 && tiles.getOrNull(0)?.server?.id == server.id
        return if (sameServerAsFirst) LivePreview.step(list, last, 1)!! else last
    }

    private fun key(tile: Tile) = "mv_${tile.index}_${tile.server?.id}"

    private fun prefs() = activity.getSharedPreferences("live", Context.MODE_PRIVATE)

    private fun showLabels(tile: Tile, ch: LineupChannel) {
        val now = ch.current()?.title
        tile.channelText.text = if (now != null) "${ch.label}  ·  $now" else ch.label
    }

    private fun showZapHint(tile: Tile) {
        tile.zapHint.visibility = if (tile.root.isFocused && tile.channels.size > 1) View.VISIBLE else View.GONE
    }

    private fun render(tile: Tile, state: LivePreview.State) {
        val playing = state == LivePreview.State.PLAYING
        tile.badge.visibility = if (playing) View.VISIBLE else View.GONE
        tile.message.visibility = if (playing) View.GONE else View.VISIBLE
        tile.message.setText(when (state) {
            LivePreview.State.LOADING -> R.string.preview_loading
            LivePreview.State.DISABLED -> R.string.preview_disabled
            else -> R.string.preview_unavailable
        })
    }

    override fun zap(focus: View?, delta: Int): Boolean {
        val tile = tiles.firstOrNull { it.root === focus } ?: return false
        val server = tile.server ?: return false
        val next = LivePreview.step(tile.channels, tile.preview.channel, delta) ?: return false
        prefs().edit().putLong(key(tile), next.id).apply()
        showLabels(tile, next)
        tile.preview.play(server, next, delayMs = 450)
        return true
    }

    override fun tick() {
        for (t in tiles) t.preview.channel?.let { showLabels(t, it) }
    }

    /** Frees all video decoders when the home is hidden, including when full-screen TV opens. */
    override fun stop() {
        generation++
        ui.removeCallbacksAndMessages(null)
        for (tile in tiles) tile.preview.stop()
        tiles.clear()
        grid.removeAllViews()
    }

    override fun close() {
        stop()
        io.shutdownNow()
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density + 0.5f).toInt()
}
