package io.simplytv.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.simplytv.Prefs
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.player.PlaybackLog
import io.simplytv.player.Players
import java.util.concurrent.Executors

/**
 * A live preview in a [PlayerView] on a home screen, silent unless it is the only stream on
 * the screen and *Settings → Sound in single previews* is on. One ExoPlayer is kept while the
 * preview zaps between channels (the decoder stays allocated), and it is released as soon as
 * the home is hidden. Quick zapping is debounced: labels change at once, the stream follows
 * when the remote rests for a moment.
 */
internal class LivePreview(
    private val activity: Activity,
    private val view: PlayerView,
    private val onState: (State, LineupChannel?) -> Unit,
    /** A style with a single stream: it may play the sound when the user turned that on. */
    private val single: Boolean = false,
) {
    enum class State { LOADING, PLAYING, FAILED, DISABLED }

    private val ui = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var token = 0
    /** Automatic restarts of a preview that broke off while playing. */
    private var restarts = 0
    var channel: LineupChannel? = null
        private set
    var server: ServerConfig? = null
        private set
    var state = State.LOADING
        private set

    /** Shows [ch] of [srv]; [delayMs] lets a burst of channel changes settle first. */
    fun play(srv: ServerConfig, ch: LineupChannel, delayMs: Long = 0) {
        restarts = 0
        open(srv, ch, delayMs)
    }

    private fun open(srv: ServerConfig, ch: LineupChannel, delayMs: Long) {
        val t = ++token
        server = srv
        channel = ch
        ui.removeCallbacksAndMessages(null)
        if (!enabled(activity)) {
            set(State.DISABLED)
            return
        }
        set(State.LOADING)
        ui.postDelayed({
            if (t != token) return@postDelayed
            pool.execute {
                val uri = try {
                    Server.session(activity.applicationContext, srv) {
                        Server.ticketUrl(activity.applicationContext, it, channelId = ch.id, c = srv)
                    }
                } catch (_: Exception) {
                    null
                }
                ui.post { if (t == token && alive()) start(uri, t) }
            }
        }, delayMs)
    }

    /** Read when the player is created: a changed setting applies when the home comes back. */
    private val sound get() = single && soundEnabled(activity)

    private fun alive() = !activity.isFinishing && !activity.isDestroyed

    private fun set(s: State) {
        state = s
        onState(s, channel)
    }

    private fun start(uri: Uri?, t: Int) {
        if (uri == null) {
            fail()
            return
        }
        PlaybackLog.channel = channel?.label ?: ""
        val p = player ?: try {
            Players.create(activity, live = true, tunneling = false).also { p ->
                if (!sound) {
                    p.volume = 0f
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                        .build()
                }
                p.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        if (player === p && state == State.LOADING) set(State.PLAYING)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (player !== p) return
                        PlaybackLog.error(activity, error, channel?.label ?: "")
                        interrupted()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (player === p && playbackState == Player.STATE_ENDED) interrupted()
                    }
                })
                player = p
                view.player = p
            }
        } catch (_: Exception) {
            fail()
            return
        }
        try {
            p.setMediaItem(MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.VIDEO_MP2T).build())
            p.prepare()
            p.playWhenReady = true
        } catch (_: Exception) {
            fail()
            return
        }
        // a device that never produces a first frame must not spin forever
        ui.postDelayed({ if (t == token && state == State.LOADING) fail() }, 25_000)
    }

    /** A preview that was playing gets a few more chances; one that never started does not. */
    private fun interrupted() {
        val srv = server
        val ch = channel
        if (state == State.PLAYING && srv != null && ch != null && restarts < 3) {
            restarts++
            open(srv, ch, 1000L * restarts)
        } else fail()
    }

    private fun fail() {
        release()
        set(State.FAILED)
    }

    private fun release() {
        view.player = null
        player?.release()
        player = null
    }

    /** Frees the decoder (the home was hidden); [play] starts again. */
    fun stop() {
        token++
        ui.removeCallbacksAndMessages(null)
        release()
    }

    companion object {
        private val pool = Executors.newFixedThreadPool(2)

        fun enabled(ctx: Context) = Prefs.bool(ctx, "home_live_previews", true)

        /** Sound of the single-stream previews (Channel Surf, Cinema Live, OLED styles). */
        fun soundEnabled(ctx: Context) = Prefs.bool(ctx, "home_preview_sound", false)

        /** Full-screen player on [ch] of [srv] (the player opens the server's last channel). */
        fun watch(activity: Activity, srv: ServerConfig, ch: LineupChannel?) {
            ServerConfig.setActive(activity, srv.id)
            if (ch != null) {
                val key = "last_channel_${srv.id}"
                activity.getSharedPreferences("live", Context.MODE_PRIVATE).edit()
                    .putLong(key, ch.id)
                    .putInt("${key}_number", ch.number)
                    .putString("${key}_name", ch.name)
                    .apply()
            }
            activity.startActivity(Intent(activity, LiveActivity::class.java))
        }

        /** The channel the player would open on [srv]: its last one, else the first. */
        fun lastChannel(ctx: Context, srv: ServerConfig, lineup: List<LineupChannel>): LineupChannel? {
            val id = ctx.getSharedPreferences("live", Context.MODE_PRIVATE).getLong("last_channel_${srv.id}", -1)
            return lineup.firstOrNull { it.id == id } ?: lineup.firstOrNull()
        }

        /** Index of the channel [delta] steps from [from], wrapping around the list. */
        fun step(list: List<LineupChannel>, from: LineupChannel?, delta: Int): LineupChannel? {
            if (list.isEmpty()) return null
            val i = list.indexOfFirst { it.id == from?.id }.coerceAtLeast(0)
            return list[((i + delta) % list.size + list.size) % list.size]
        }
    }
}
