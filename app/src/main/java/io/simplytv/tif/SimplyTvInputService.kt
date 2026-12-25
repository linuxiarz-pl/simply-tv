package io.simplytv.tif

import android.content.Context
import android.media.PlaybackParams
import android.media.tv.TvContentRating
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvInputService
import android.media.tv.TvTrackInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.LayoutInflater
import android.view.Surface
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.Prefs
import io.simplytv.htsp.HtsMsg
import io.simplytv.player.PlaybackErrors
import io.simplytv.player.PlaybackLog
import io.simplytv.player.PlaybackRecovery
import io.simplytv.player.Players
import io.simplytv.player.RetryBackoff
import java.util.concurrent.Executors

/**
 * TV input: makes simply-dvb a source in the TV's own live-TV app (Sony: TV / inputs).
 * Channels and the guide come from [EpgSync]; tuning plays the server's MPEG-TS stream
 * with ExoPlayer on the surface the TV app provides (hardware decoding of HEVC, AC-3…).
 */
/** Server and server-side channel id of a channel row in the TV database. */
internal fun channelOf(ctx: Context, channelUri: Uri): Pair<ServerConfig, Long> {
    val key = ctx.contentResolver.query(
        channelUri, arrayOf(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID), null, null, null,
    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    return EpgSync.parseKey(ctx, key)
        ?: throw IllegalStateException("unknown channel $channelUri (server removed?)")
}

class SimplyTvInputService : TvInputService() {

    override fun onCreate() {
        super.onCreate()
        SyncWorker.schedule(this)
    }

    override fun onCreateSession(inputId: String): Session = PlayerSession(this)

    override fun onCreateRecordingSession(inputId: String): RecordingSession = DvrSession(this)

    // ------------------------------------------------------------------ playback

    @OptIn(UnstableApi::class)
    private class PlayerSession(private val ctx: Context) : Session(ctx), Player.Listener {
        private val main = Handler(Looper.getMainLooper())
        private val recovery = PlaybackRecovery(main)
        private val backoff = RetryBackoff()
        /** Tunnelling was switched off for this channel after the TV's video path failed. */
        private var tunnelFallback = false
        private val io = Executors.newSingleThreadExecutor()
        private var surface: Surface? = null
        private var volume = 1f
        private var captions = true

        /** Settings the player was made with (Settings → System TV app); a change rebuilds it on the next tune. */
        private fun playerConfig() = "${Prefs.tifTunneling(ctx)}/${Prefs.tifBufferMs(ctx)}"
        private var config = playerConfig()

        // Tunnelled by default: without it, interlaced (50i) DVB-T broadcasts on some TV SoCs
        // start dropping frames after a while while the sound keeps playing.
        private fun makePlayer() = Players.create(
            ctx, live = true, tunneling = Prefs.tifTunneling(ctx), startBufferMs = Prefs.tifBufferMs(ctx),
        ).also {
            it.addListener(this)
            it.setVideoSurface(surface)
            it.volume = volume
            it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captions).build()
        }
        private var player = makePlayer()
        private var subtitles: SubtitleView? = null
        private var current: Uri? = null
        private var released = false
        private var recorded = false
        private var tuneSeq = 0

        init {
            setOverlayViewEnabled(true)
        }

        override fun onCreateOverlayView(): View {
            val v = LayoutInflater.from(ctx).inflate(R.layout.overlay, null)
            subtitles = v.findViewById(R.id.subtitles)
            return v
        }

        override fun onRelease() {
            released = true
            current = null
            tuneSeq++
            recovery.cancel()
            player.release()
            io.shutdownNow()
        }

        override fun onSetSurface(surface: Surface?): Boolean {
            this.surface = surface
            player.setVideoSurface(surface)
            return true
        }

        override fun onSetStreamVolume(volume: Float) {
            this.volume = volume
            player.volume = volume
        }

        override fun onSetCaptionEnabled(enabled: Boolean) {
            captions = enabled
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled).build()
        }

        override fun onTune(channelUri: Uri): Boolean {
            recovery.cancel()
            backoff.reset()
            current = channelUri
            recorded = false
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            notifyTimeShiftStatusChanged(TvInputManager.TIME_SHIFT_STATUS_UNSUPPORTED)
            player.stop()
            rebuildIfChanged()
            start(channelUri)
            return true
        }

        private fun rebuildIfChanged() {
            val c = playerConfig()
            if (tunnelFallback) {
                tunnelFallback = false
                Players.setTunneling(player, Prefs.tifTunneling(ctx))
            }
            if (c == config) return
            config = c
            player.release()
            player = makePlayer()
        }

        private fun start(channelUri: Uri) {
            val seq = ++tuneSeq
            io.execute {
                try {
                    val (srv, serviceId) = channelOf(ctx, channelUri)
                    PlaybackLog.channel = "TV · ${srv.label} #$serviceId"
                    val url = Server.session(ctx, srv) { Server.ticketUrl(ctx, it, channelId = serviceId, c = srv) }
                    main.post {
                        if (released || recorded || current != channelUri || seq != tuneSeq) return@post
                        play(url, live = true)
                        notifyContentAllowed()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "tune failed: ${e.message}")
                    main.post {
                        if (!released && !recorded && current == channelUri && seq == tuneSeq) reconnect(channelUri)
                    }
                }
            }
        }

        private fun reconnect(channelUri: Uri) {
            if (released || recorded || current != channelUri) return
            val seq = tuneSeq
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING)
            recovery.retry(backoff.next(SystemClock.elapsedRealtime())) {
                if (!released && !recorded && current == channelUri && seq == tuneSeq) start(channelUri)
            }
        }

        private fun play(url: Uri, live: Boolean) {
            val item = MediaItem.Builder().setUri(url)
                .setMimeType(MimeTypes.VIDEO_MP2T)
                .build()
            player.setMediaItem(item)
            player.prepare()
            player.playWhenReady = true
            Log.i(TAG, "playing ${url.buildUpon().clearQuery().build()} (live=$live)")
        }

        // ---- recorded programmes (TvView.timeShiftPlay with a RecordedPrograms uri)

        override fun onTimeShiftPlay(recordedProgramUri: Uri) {
            recovery.cancel()
            current = null
            recorded = true
            startedAt = 0
            tuneSeq++
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            player.stop()
            rebuildIfChanged()
            val seq = tuneSeq
            io.execute {
                try {
                    val data = ctx.contentResolver.query(
                        recordedProgramUri, arrayOf(TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_URI), null, null, null,
                    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    val segs = Uri.parse(data ?: "").pathSegments
                    val srv = segs.getOrNull(0)?.let { ServerConfig.byId(ctx, it) }
                        ?: throw IllegalStateException("the server of this recording is not configured")
                    val dvrId = segs.getOrNull(1)?.toLongOrNull()
                        ?: throw IllegalStateException("not a simply-tv recording")
                    val url = Server.session(ctx, srv) { Server.ticketUrl(ctx, it, dvrId = dvrId, c = srv) }
                    main.post {
                        if (released || !recorded || seq != tuneSeq) return@post
                        play(url, live = false)
                        notifyTimeShiftStatusChanged(TvInputManager.TIME_SHIFT_STATUS_AVAILABLE)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "recording playback failed: ${e.message}")
                    main.post {
                        if (!released && recorded && seq == tuneSeq) {
                            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
                        }
                    }
                }
            }
        }

        override fun onTimeShiftPause() {
            player.playWhenReady = false
        }

        override fun onTimeShiftResume() {
            player.playWhenReady = true
        }

        override fun onTimeShiftSeekTo(timeMs: Long) {
            player.seekTo(timeMs - startOffset())
        }

        override fun onTimeShiftSetPlaybackParams(params: PlaybackParams) {
            player.setPlaybackSpeed(params.speed)
        }

        // positions in recordings are reported on the wall-clock scale the TV app expects
        private var startedAt = 0L
        private fun startOffset() = startedAt

        override fun onTimeShiftGetStartPosition(): Long =
            if (recorded) startedAt else TvInputManager.TIME_SHIFT_INVALID_TIME

        override fun onTimeShiftGetCurrentPosition(): Long =
            if (recorded) startedAt + player.currentPosition else TvInputManager.TIME_SHIFT_INVALID_TIME

        // ---- player events

        override fun onPlaybackStateChanged(state: Int) {
            if (released) return
            if (state == Player.STATE_READY && recorded && startedAt == 0L) startedAt = System.currentTimeMillis()
            if (recorded) return
            when (state) {
                Player.STATE_READY -> {
                    recovery.cancel()
                    backoff.playing(SystemClock.elapsedRealtime())
                }
                Player.STATE_BUFFERING -> {
                    val uri = current ?: return
                    val seq = tuneSeq
                    recovery.watchBuffering {
                        if (!released && !recorded && current == uri && seq == tuneSeq &&
                            player.playbackState == Player.STATE_BUFFERING
                        ) {
                            Log.w(TAG, "stream buffering timed out; reconnecting")
                            player.stop()
                            reconnect(uri)
                        }
                    }
                }
                Player.STATE_ENDED -> current?.let(::reconnect)
                else -> recovery.cancelBuffering()
            }
        }

        override fun onRenderedFirstFrame() {
            if (released) return
            if (!recorded) recovery.cancel()
            notifyVideoAvailable()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released) return
            PlaybackLog.error(ctx, error)
            if (!tunnelFallback && Prefs.tifTunneling(ctx) && !recorded &&
                backoff.failedBefore(SystemClock.elapsedRealtime()) && PlaybackErrors.onDevice(error)
            ) {
                tunnelFallback = true
                Players.setTunneling(player, false)
                PlaybackLog.note(ctx, ctx.getString(R.string.diag_no_tunnel))
            }
            val uri = current
            if (!recorded && uri != null) reconnect(uri)
            else notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {}

        override fun onCues(cueGroup: CueGroup) {
            subtitles?.setCues(cueGroup.cues)
        }

        override fun onTracksChanged(tracks: Tracks) {
            val list = ArrayList<TvTrackInfo>()
            var audioSel: String? = null
            var videoSel: String? = null
            var textSel: String? = null
            tracks.groups.forEachIndexed { gi, g ->
                for (ti in 0 until g.length) {
                    val f = g.getTrackFormat(ti)
                    val id = "$gi:$ti"
                    val type = when (g.type) {
                        C.TRACK_TYPE_AUDIO -> TvTrackInfo.TYPE_AUDIO
                        C.TRACK_TYPE_VIDEO -> TvTrackInfo.TYPE_VIDEO
                        C.TRACK_TYPE_TEXT -> TvTrackInfo.TYPE_SUBTITLE
                        else -> continue
                    }
                    val b = TvTrackInfo.Builder(type, id)
                    f.language?.let { b.setLanguage(it) }
                    if (type == TvTrackInfo.TYPE_AUDIO) {
                        if (f.channelCount > 0) b.setAudioChannelCount(f.channelCount)
                        if (f.sampleRate > 0) b.setAudioSampleRate(f.sampleRate)
                        b.setDescription(listOfNotNull(f.label, codecName(f.sampleMimeType)).joinToString(" "))
                    }
                    if (type == TvTrackInfo.TYPE_VIDEO) {
                        if (f.width > 0) b.setVideoWidth(f.width)
                        if (f.height > 0) b.setVideoHeight(f.height)
                        if (f.frameRate > 0) b.setVideoFrameRate(f.frameRate)
                    }
                    list.add(b.build())
                    if (g.isTrackSelected(ti)) when (type) {
                        TvTrackInfo.TYPE_AUDIO -> audioSel = id
                        TvTrackInfo.TYPE_VIDEO -> videoSel = id
                        TvTrackInfo.TYPE_SUBTITLE -> textSel = id
                    }
                }
            }
            notifyTracksChanged(list)
            // radio: tell the TV app there is sound only (instead of waiting for a picture)
            if (list.none { it.type == TvTrackInfo.TYPE_VIDEO } && list.any { it.type == TvTrackInfo.TYPE_AUDIO }) {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY)
            }
            notifyTrackSelected(TvTrackInfo.TYPE_AUDIO, audioSel)
            notifyTrackSelected(TvTrackInfo.TYPE_VIDEO, videoSel)
            notifyTrackSelected(TvTrackInfo.TYPE_SUBTITLE, textSel)
        }

        private fun codecName(mime: String?) = when (mime) {
            MimeTypes.AUDIO_AC3 -> "AC-3"
            MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_MPEG_L2, MimeTypes.AUDIO_MPEG -> "MPEG"
            else -> null
        }

        override fun onSelectTrack(type: Int, trackId: String?): Boolean {
            val ctype = when (type) {
                TvTrackInfo.TYPE_AUDIO -> C.TRACK_TYPE_AUDIO
                TvTrackInfo.TYPE_VIDEO -> C.TRACK_TYPE_VIDEO
                TvTrackInfo.TYPE_SUBTITLE -> C.TRACK_TYPE_TEXT
                else -> return false
            }
            val params = player.trackSelectionParameters.buildUpon()
            if (trackId == null) {
                params.setTrackTypeDisabled(ctype, true)
            } else {
                val (gi, ti) = trackId.split(':').map { it.toInt() }
                val group = player.currentTracks.groups.getOrNull(gi) ?: return false
                params.setTrackTypeDisabled(ctype, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, ti))
            }
            player.trackSelectionParameters = params.build()
            notifyTrackSelected(type, trackId)
            return true
        }

        override fun onUnblockContent(unblockedRating: TvContentRating?) {}

        companion object {
            private const val TAG = "SimplyTvSession"
        }
    }

    // ------------------------------------------------------------------ recording

    /**
     * Recording requested by the TV app: the server records (simply-dvb's DVR); when it is
     * done the programme is added to the TV's recordings list.
     */
    private class DvrSession(private val ctx: Context) : RecordingSession(ctx) {
        private val io = Executors.newSingleThreadExecutor()
        private var channelUri: Uri? = null
        private var dvrId: Long? = null
        private var server: ServerConfig? = null

        override fun onTune(channelUri: Uri) {
            this.channelUri = channelUri
            notifyTuned(channelUri)
        }

        override fun onStartRecording(programUri: Uri?) {
            val ch = channelUri ?: return notifyError(TvInputManager.RECORDING_ERROR_UNKNOWN)
            io.execute {
                try {
                    val (srv, serviceId) = channelOf(ctx, ch)
                    server = srv
                    var eventId: Long? = null
                    var title = ctx.getString(R.string.recording_default_title)
                    var stop = System.currentTimeMillis() / 1000 + 4 * 3600
                    if (programUri != null) {
                        ctx.contentResolver.query(
                            programUri,
                            arrayOf(
                                TvContract.Programs.COLUMN_INTERNAL_PROVIDER_DATA,
                                TvContract.Programs.COLUMN_TITLE,
                                TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS,
                            ),
                            null, null, null,
                        )?.use { c ->
                            if (c.moveToFirst()) {
                                eventId = c.getBlob(0)?.let { String(it).substringAfterLast(':').toLongOrNull() }
                                title = c.getString(1) ?: title
                                stop = c.getLong(2) / 1000
                            }
                        }
                    }
                    val req = HtsMsg.method("addDvrEntry")
                    if (eventId != null) {
                        req["eventId"] = eventId!!
                    } else {
                        req["channelId"] = serviceId
                        req["start"] = System.currentTimeMillis() / 1000
                        req["stop"] = stop
                        req["title"] = title
                    }
                    val r = Server.session(ctx, srv) { it.request(req) }
                    dvrId = r.long("id")
                    if (r.int("success") != 1 || dvrId == null) throw IllegalStateException(r.str("error") ?: "rejected")
                    Log.i(TAG, "server recording $dvrId started: $title")
                } catch (e: Exception) {
                    Log.w(TAG, "recording failed: ${e.message}")
                    notifyError(TvInputManager.RECORDING_ERROR_UNKNOWN)
                }
            }
        }

        override fun onStopRecording() {
            val id = dvrId ?: return notifyError(TvInputManager.RECORDING_ERROR_UNKNOWN)
            val srv = server ?: return notifyError(TvInputManager.RECORDING_ERROR_UNKNOWN)
            io.execute {
                try {
                    Server.session(ctx, srv) { it.request(HtsMsg.method("stopDvrEntry").put("id", id)) }
                    // the finished recording shows up after the next sync; refresh now
                    EpgSync.run(ctx)
                    val uri = ctx.contentResolver.query(
                        TvContract.RecordedPrograms.CONTENT_URI,
                        arrayOf(TvContract.RecordedPrograms._ID),
                        "${TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_URI}=?",
                        arrayOf(EpgSync.recordingUri(srv.id, id)), null,
                    )?.use { c -> if (c.moveToFirst()) TvContract.buildRecordedProgramUri(c.getLong(0)) else null }
                    if (uri != null) notifyRecordingStopped(uri) else notifyError(TvInputManager.RECORDING_ERROR_UNKNOWN)
                } catch (e: Exception) {
                    Log.w(TAG, "stopping the recording failed: ${e.message}")
                    notifyError(TvInputManager.RECORDING_ERROR_UNKNOWN)
                }
            }
        }

        override fun onRelease() {
            io.shutdown()
        }

        companion object {
            private const val TAG = "SimplyTvDvr"
        }
    }
}
