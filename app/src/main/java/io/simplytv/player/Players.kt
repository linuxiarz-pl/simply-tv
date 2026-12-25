package io.simplytv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicLong
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory

/** Counts bytes received by the player (the real stream bitrate shown in the tuner card). */
@OptIn(UnstableApi::class)
class ByteMeter : TransferListener {
    private val total = AtomicLong()
    private var lastBytes = 0L
    private var lastAt = 0L

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork) total.addAndGet(bytesTransferred.toLong())
    }

    /** Bytes received so far (for callers that keep their own window). */
    fun total(): Long = total.get()

    /** Bits per second since the previous call (null on the first call). */
    @Synchronized
    fun rate(): Double? {
        val now = android.os.SystemClock.elapsedRealtime()
        val b = total.get()
        val r = if (lastAt == 0L || now <= lastAt) null else (b - lastBytes) * 8000.0 / (now - lastAt)
        lastAt = now
        lastBytes = b
        return r
    }
}

/** ExoPlayer set up for DVB MPEG-TS streams (live channels and recordings). */
object Players {
    /** Tunnelled playback (the TV's own A/V sync path) – on by default for the own player. */
    fun tunneling(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE).getBoolean("tunneling", true)

    /** Switches tunnelling of a running player (a fallback when the TV's video path fails). */
    @OptIn(UnstableApi::class)
    fun setTunneling(player: ExoPlayer, on: Boolean) {
        val s = player.trackSelector as? DefaultTrackSelector ?: return
        s.setParameters(s.buildUponParameters().setTunnelingEnabled(on))
    }

    @OptIn(UnstableApi::class)
    fun create(ctx: Context, live: Boolean, meter: ByteMeter? = null, tunneling: Boolean = false, startBufferMs: Int = 1500): ExoPlayer {
        val log = ctx.applicationContext
        val extractors = ResilientExtractorsFactory(
            tsFlags = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
            timestampSearchBytes = 1_500 * 188,
            onDamaged = { PlaybackLog.damaged(log, it) },
        )
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("simply-tv (Android TV)")
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)
            .setTransferListener(meter)
        val renderers = DefaultRenderersFactory(ctx)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // live TV: start quickly, keep a few seconds in reserve against network hiccups
        val start = startBufferMs.coerceIn(500, 10000)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (live) maxOf(3000, start * 2) else 15000,
                if (live) maxOf(20000, start * 4) else 50000,
                if (live) start else 2500,
                if (live) maxOf(3000, start * 2) else 5000,
            )
            .build()
        // Tunnelling hands decoding, A/V sync and frame release to the TV's video pipeline
        // (what the TV's own tuner uses). Without it, 50i broadcasts on some TV SoCs drop
        // frames while the audio keeps running. It falls back automatically when the
        // device or the format does not support it.
        val selector = DefaultTrackSelector(ctx).apply {
            setParameters(buildUponParameters().setTunnelingEnabled(tunneling))
        }
        return ExoPlayer.Builder(ctx, renderers)
            .setTrackSelector(selector)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http, extractors))
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                false,
            )
            .build()
    }
}
