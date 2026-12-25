package io.simplytv.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.player.PlaybackErrors
import io.simplytv.player.PlaybackLog
import io.simplytv.player.Players
import io.simplytv.player.RetryBackoff
import kotlin.concurrent.thread

/**
 * Plays a recording from the server (seeking with the remote's arrows). Remembers where the
 * viewer stopped and, after an error, continues from the same place.
 */
class PlayerActivity : LookActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val backoff = RetryBackoff()
    private var player: ExoPlayer? = null
    private var dvrId = -1L
    private lateinit var server: ServerConfig
    /** Last known position; the player's own one is not reliable after an error. */
    private var position = 0L

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dvrId = intent.getLongExtra(DVR_ID, -1)
        server = ServerConfig.load(this)
        PlaybackLog.channel = "DVR $dvrId"
        if (savedInstanceState != null || !intent.getBooleanExtra(FROM_START, false)) position = Resume.get(this, dvrId)
        val p = Players.create(this, live = false, tunneling = Players.tunneling(this))
        player = p
        val view = findViewById<PlayerView>(R.id.player)
        view.player = p
        view.setShowFastForwardButton(true)
        view.setShowRewindButton(true)
        view.requestFocus()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                PlaybackLog.error(this@PlayerActivity, error)
                failed(p, error)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) backoff.playing(SystemClock.elapsedRealtime())
                if (state == Player.STATE_ENDED) {
                    position = 0
                    Resume.set(this@PlayerActivity, dvrId, 0)
                }
            }
        })
        open()
    }

    /** Asks for a fresh ticket and plays from [position]. */
    private fun open() {
        val play = player?.let { it.mediaItemCount == 0 || it.playWhenReady } ?: return
        thread(name = "ticket") {
            try {
                val url = Server.session(this, server) { Server.ticketUrl(this, it, dvrId = dvrId, c = server) }
                main.post {
                    val p = player ?: return@post
                    p.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.VIDEO_MP2T).build(),
                        if (position > 0) position else C.TIME_UNSET)
                    p.prepare()
                    p.playWhenReady = play && started
                }
            } catch (e: Exception) {
                main.post {
                    if (player == null) return@post
                    toast(getString(R.string.error, e.message ?: e.toString()))
                    finish()
                }
            }
        }
    }

    private fun failed(p: ExoPlayer, error: PlaybackException) {
        position = maxOf(p.currentPosition, 0)
        val wait = backoff.next(SystemClock.elapsedRealtime())
        if (backoff.attempt > MAX_ATTEMPTS) {
            keepPosition()
            toast(getString(R.string.error, PlaybackErrors.describe(this, error)))
            finish()
            return
        }
        // the same spot fails again: step over it
        if (backoff.attempt > 1) position += SKIP_MS
        main.postDelayed({ open() }, wait)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun keepPosition() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING) {
            if (!p.isCurrentMediaItemSeekable) return
            position = p.currentPosition
        }
        if (position > 0) Resume.set(this, dvrId, Resume.worth(position, p.duration))
    }

    private var started = false

    override fun onStart() {
        super.onStart()
        started = true
    }

    override fun onStop() {
        super.onStop()
        started = false
        keepPosition()
        player?.playWhenReady = false
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
    }

    companion object {
        const val DVR_ID = "dvr_id"
        const val FROM_START = "from_start"
        private const val MAX_ATTEMPTS = 6
        private const val SKIP_MS = 3_000L
    }
}
