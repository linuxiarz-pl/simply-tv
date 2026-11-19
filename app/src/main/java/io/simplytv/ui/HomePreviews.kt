package io.simplytv.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.simplytv.Prefs
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.htsp.HtsMsg
import io.simplytv.player.Players
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Silent, best-effort DVB preview of up to two distinct servers on the DVB Multi-view home.
 *
 * Each tile owns a separate, *non-tunnelled* ExoPlayer and a TextureView surface. Audio tracks
 * are disabled completely. We only allocate decoders while this Activity is in the foreground;
 * if a TV supports just one decoder, only the failed tile shows a fallback. A full-screen player
 * is still accessible by pressing OK on that tile.
 */
internal class HomePreviews(private val activity: MainActivity, private val grid: LinearLayout) {
    private data class Channel(val id: Long, val number: Int, val name: String)

    private class Tile(val server: ServerConfig?, val root: View) {
        val playerView: PlayerView = root.findViewById(R.id.preview_player)
        val message: TextView = root.findViewById(R.id.preview_message)
        val badge: TextView = root.findViewById(R.id.preview_live_badge)
        val title: TextView = root.findViewById(R.id.preview_server_name)
        val channel: TextView = root.findViewById(R.id.preview_channel)
        val selected: TextView = root.findViewById(R.id.preview_selected)
        var playing: ExoPlayer? = null
        var target: Channel? = null
    }

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private var generation = 0
    private var showing = false
    private val tiles = ArrayList<Tile>(2)

    /** Called on onResume; do not open any streams for other home themes. */
    fun start() {
        stop()
        showing = true
        val token = generation
        val all = ServerConfig.all(activity).filter { it.configured }
        activity.findViewById<TextView>(R.id.m_multiview_count)?.apply {
            text = if (all.size > 2) activity.getString(R.string.preview_server_limit, all.size)
                else activity.getString(R.string.home_multiview_hint)
        }
        val active = ServerConfig.activeId(activity)
        val ordered = all.sortedWith(compareBy<ServerConfig> { if (it.id == active) 0 else 1 }
            .thenBy { all.indexOf(it) }).take(2)
        val enabled = Prefs.bool(activity, "home_live_previews", true)

        for (index in 0..1) {
            val server = ordered.getOrNull(index)
            val root = LayoutInflater.from(activity).inflate(R.layout.home_preview_card, grid, false)
            root.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { if (index > 0) marginStart = dp(9) }
            val tile = Tile(server, root)
            tiles.add(tile)
            grid.addView(root)
            if (server == null) {
                tile.title.setText(if (all.isEmpty()) R.string.preview_no_server else R.string.preview_add_server)
                tile.channel.setText(R.string.preview_add_server_hint)
                tile.message.setText(R.string.preview_add_server)
                tile.root.setOnClickListener {
                    activity.startActivity(Intent(activity, ServersActivity::class.java))
                }
                continue
            }
            tile.title.text = server.label
            tile.selected.visibility = if (server.id == active) View.VISIBLE else View.GONE
            tile.root.setOnClickListener { openServer(tile) }
            if (!enabled) {
                tile.message.setText(R.string.preview_disabled)
                tile.channel.setText(R.string.preview_disabled)
                continue
            }
            tile.message.setText(R.string.preview_loading)
            io.execute {
                // Only network and HTSP calls happen off the main thread. Never create a Player here.
                try {
                    val remembered = rememberedChannel(server)
                    val initial = remembered ?: firstChannel(server)
                    if (initial == null) {
                        ui.post { if (current(token)) showUnavailable(tile, R.string.preview_no_channels) }
                        return@execute
                    }
                    var selected = initial
                    val uri = try {
                        requestTicket(server, selected)
                    } catch (_: Exception) {
                        // The remembered channel may have been removed: use the latest first channel.
                        selected = firstChannel(server) ?: throw IllegalStateException("No channels")
                        requestTicket(server, selected)
                    }
                    val channel = selected
                    ui.post {
                        if (current(token)) {
                            tile.target = channel
                            tile.channel.text = channelLabel(channel)
                            playTile(tile, uri, token)
                        }
                    }
                } catch (_: Exception) {
                    ui.post { if (current(token)) showUnavailable(tile, R.string.preview_unavailable) }
                }
            }
        }
    }

    private fun current(token: Int) = showing && token == generation && !activity.isFinishing && !activity.isDestroyed

    private fun channelLabel(c: Channel): String = if (c.number > 0) "${c.number} · ${c.name}" else c.name

    private fun rememberedChannel(server: ServerConfig): Channel? {
        val p = activity.applicationContext.getSharedPreferences("live", Context.MODE_PRIVATE)
        val key = "last_channel_${server.id}"
        val id = p.getLong(key, -1)
        if (id < 0) return null
        return Channel(id, p.getInt("${key}_number", 0), p.getString("${key}_name", "") ?: "")
    }

    /** Request just channels over HTSP, no EPG or DVR, with a short timeout. */
    private fun firstChannel(server: ServerConfig): Channel? = Server.session(activity.applicationContext, server) { client ->
        val done = CountDownLatch(1)
        val channels = ArrayList<Channel>()
        client.onAsync = { msg ->
            when (msg.method) {
                "channelAdd" -> {
                    val id = msg.long("channelId")
                    if (id != null) {
                        synchronized(channels) {
                            channels.add(Channel(id, msg.int("channelNumber") ?: 0,
                                msg.str("channelName") ?: ""))
                        }
                    }
                }
                "initialSyncCompleted", "__disconnected" -> done.countDown()
            }
        }
        client.request(HtsMsg.method("enableAsyncMetadata").put("epg", 0L), timeoutSec = 10)
        done.await(8, TimeUnit.SECONDS)
        client.onAsync = null
        synchronized(channels) {
            channels.minWithOrNull(compareBy<Channel> { if (it.number > 0) it.number else Int.MAX_VALUE }
                .thenBy { it.id })
        }
    }

    private fun requestTicket(server: ServerConfig, channel: Channel): Uri =
        Server.session(activity.applicationContext, server) {
            Server.ticketUrl(activity.applicationContext, it, channelId = channel.id, c = server)
        }

    private fun playTile(tile: Tile, uri: Uri, token: Int) {
        val player = try {
            Players.create(activity, live = true, tunneling = false).apply {
                volume = 0f
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
            }
        } catch (_: Exception) {
            showUnavailable(tile, R.string.preview_unavailable)
            return
        }
        tile.playing = player
        tile.playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!current(token) || tile.playing !== player) return
                tile.message.visibility = View.GONE
                tile.badge.visibility = View.VISIBLE
            }

            override fun onPlayerError(error: PlaybackException) {
                ui.post { if (current(token) && tile.playing === player) showUnavailable(tile, R.string.preview_unavailable) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    ui.post { if (current(token) && tile.playing === player) showUnavailable(tile, R.string.preview_unavailable) }
                }
            }
        })
        try {
            player.setMediaItem(MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.VIDEO_MP2T).build())
            player.prepare()
            player.playWhenReady = true
        } catch (_: Exception) {
            showUnavailable(tile, R.string.preview_unavailable)
            return
        }
        // Avoid a permanently spinning tile if a device never produces a first video frame.
        ui.postDelayed({
            if (current(token) && tile.playing === player && tile.message.visibility == View.VISIBLE) {
                showUnavailable(tile, R.string.preview_unavailable)
            }
        }, 25_000)
    }

    private fun showUnavailable(tile: Tile, stringId: Int) {
        tile.badge.visibility = View.GONE
        tile.message.setText(stringId)
        tile.message.visibility = View.VISIBLE
        tile.playerView.player = null
        tile.playing?.release()
        tile.playing = null
    }

    private fun openServer(tile: Tile) {
        val server = tile.server ?: return
        ServerConfig.setActive(activity, server.id)
        // Opening the preview opens the *same* channel, not an unrelated first channel.
        tile.target?.let { ch ->
            val key = "last_channel_${server.id}"
            activity.getSharedPreferences("live", Context.MODE_PRIVATE).edit()
                .putLong(key, ch.id)
                .putInt("${key}_number", ch.number)
                .putString("${key}_name", ch.name)
                .apply()
        }
        activity.startActivity(Intent(activity, LiveActivity::class.java))
    }

    /** Free all video decoders when the home is hidden, including when full-screen TV opens. */
    fun stop() {
        showing = false
        generation++
        ui.removeCallbacksAndMessages(null)
        for (tile in tiles) {
            tile.playerView.player = null
            tile.playing?.release()
            tile.playing = null
        }
        tiles.clear()
        grid.removeAllViews()
    }

    fun close() {
        stop()
        io.shutdownNow()
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density + 0.5f).toInt()
}
