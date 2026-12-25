package io.simplytv.tif

import android.content.ComponentName
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.tv.TvContract
import android.net.Uri
import android.util.Log
import io.simplytv.Server
import io.simplytv.htsp.HtsMsg
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class HChannel(val id: Long, val number: Int, val name: String, val icon: String, val nextEventId: Long?, val radio: Boolean = false)
data class HEvent(
    val id: Long,
    val channelId: Long,
    val start: Long,
    val stop: Long,
    val title: String,
    val summary: String,
    val description: String,
    val contentType: Int?,
    val ageRating: Int?,
)
data class HDvr(
    val id: Long,
    val channelId: Long?,
    val channelName: String,
    val title: String,
    val description: String,
    val start: Long,
    val stop: Long,
    val state: String,
    val size: Long,
)

/** Everything the server announced in one metadata sync. */
data class Snapshot(val channels: List<HChannel>, val events: List<HEvent>, val dvr: List<HDvr>)

/**
 * Copies channels, logos, the programme guide and recordings from the server into
 * Android's TV database (TvContract), where the TV's own player and guide read them.
 */
object EpgSync {
    private const val TAG = "EpgSync"

    class LogoStats(var ok: Int = 0, var total: Int = 0, var error: String? = null)

    /** Logos handed to the TV in the last sync (for Settings). */
    private var logos = LogoStats()

    fun inputId(ctx: Context): String =
        TvContract.buildInputId(ComponentName(ctx, SimplyTvInputService::class.java))

    /** Reads channels, EPG (7 days) and recordings over HTSP. */
    fun fetch(
        ctx: Context,
        epgDays: Int = 7,
        withEpg: Boolean = true,
        server: io.simplytv.ServerConfig = io.simplytv.ServerConfig.load(ctx),
    ): Snapshot = Server.session(ctx, server) { client ->
        val channels = ArrayList<HChannel>()
        val events = ArrayList<HEvent>()
        val dvr = ArrayList<HDvr>()
        val done = CountDownLatch(1)
        val disconnected = AtomicBoolean(false)
        client.onAsync = { m ->
            when (m.method) {
                "channelAdd" -> channels.add(
                    HChannel(
                        id = m.long("channelId") ?: 0,
                        number = m.int("channelNumber") ?: 0,
                        name = m.str("channelName") ?: "",
                        icon = m.str("channelIcon") ?: "",
                        nextEventId = m.long("nextEventId"),
                        radio = m.maps("services").any { it.str("type").equals("Radio", true) },
                    ),
                )
                "eventAdd" -> events.add(event(m))
                "dvrEntryAdd" -> dvr.add(dvrEntry(m))
                "initialSyncCompleted" -> done.countDown()
                "__disconnected" -> {
                    disconnected.set(true)
                    done.countDown()
                }
            }
        }
        client.request(
            HtsMsg.method("enableAsyncMetadata")
                .put("epg", if (withEpg) 1L else 0L)
                .put("epgMaxTime", System.currentTimeMillis() / 1000 + epgDays * 86400L),
        )
        if (!done.await(120, TimeUnit.SECONDS)) throw IllegalStateException("the server did not finish the sync")
        client.onAsync = null
        if (disconnected.get()) throw IllegalStateException("server disconnected during channel sync")
        Snapshot(channels.sortedBy { it.number }, events, dvr)
    }

    fun event(m: HtsMsg) = HEvent(
        id = m.long("eventId") ?: 0,
        channelId = m.long("channelId") ?: 0,
        start = m.long("start") ?: 0,
        stop = m.long("stop") ?: 0,
        title = m.str("title") ?: "",
        summary = m.str("summary") ?: "",
        description = m.str("description") ?: "",
        contentType = m.int("contentType"),
        ageRating = m.int("ageRating"),
    )

    fun dvrEntry(m: HtsMsg) = HDvr(
        id = m.long("id") ?: 0,
        channelId = m.long("channel"),
        channelName = m.str("channelName") ?: "",
        title = m.str("title") ?: "",
        description = m.str("description") ?: m.str("summary") ?: "",
        start = m.long("start") ?: 0,
        stop = m.long("stop") ?: 0,
        state = m.str("state") ?: "",
        size = m.long("dataSize") ?: 0,
    )

    /** Key of a server's channel/event/recording in the TV database: "<server id>:<id>". */
    fun key(serverId: String, id: Long) = "$serverId:$id"

    /** Splits a key back into (server, id); old single-server rows have no server part. */
    fun parseKey(ctx: Context, key: String?): Pair<io.simplytv.ServerConfig, Long>? {
        if (key.isNullOrEmpty()) return null
        val i = key.lastIndexOf(':')
        val id = key.substring(i + 1).toLongOrNull() ?: return null
        val server = if (i > 0) io.simplytv.ServerConfig.byId(ctx, key.substring(0, i)) else io.simplytv.ServerConfig.load(ctx)
        return (server ?: return null) to id
    }

    /**
     * Full sync of every server that feeds the TV's TV app: fetches each one and writes the
     * TV database. Channels of servers switched off (or removed) disappear from the TV; a
     * server that cannot be reached keeps its channels until it answers again.
     * Returns the number of channels in the TV.
     *
     * One at a time: the hourly sync, "sync now" and the setup screen may overlap, and two
     * runs that both see a channel missing would add it twice.
     */
    @Synchronized
    fun run(ctx: Context): Int {
        val servers = io.simplytv.ServerConfig.all(ctx)
        val enabled = servers.filter { it.tvInput && it.configured }
        val keepServers = enabled.map { it.id }.toMutableSet()
        val errors = ArrayList<String>()
        var channels = 0
        var events = 0
        var recordings = 0
        val fresh = HashMap<String, Snapshot>()
        val epgDays = io.simplytv.Prefs.tifEpgDays(ctx)
        val withRadio = io.simplytv.Prefs.tifRadio(ctx)
        val withRecordings = io.simplytv.Prefs.tifRecordings(ctx)
        logos = LogoStats()
        val per = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
        for (srv in enabled) {
            try {
                val all = fetch(ctx, epgDays = maxOf(epgDays, 1), withEpg = epgDays > 0, server = srv)
                val snap = if (withRadio) all else all.copy(channels = all.channels.filter { !it.radio })
                fresh[srv.id] = snap
                // per server, for the start screen's server list
                per.putLong("last_${srv.id}", System.currentTimeMillis())
                    .putInt("channels_${srv.id}", snap.channels.size)
                    .putInt("events_${srv.id}", snap.events.size)
                    .putInt("recordings_${srv.id}", snap.dvr.size)
                    .remove("error_${srv.id}")
            } catch (e: Exception) {
                errors.add("${srv.label}: ${e.message}")
                per.putString("error_${srv.id}", e.message ?: e.toString())
                Log.w(TAG, "sync of ${srv.label} failed: ${e.message}")
            }
        }
        per.apply()
        // channels of servers that are off or removed (and rows from old versions without a key)
        val existing = channelRows(ctx)
        for ((k, row) in existing) {
            val sid = k.substringBeforeLast(':', "")
            if (sid.isEmpty() || sid !in keepServers) ctx.contentResolver.delete(TvContract.buildChannelUri(row), null, null)
        }
        for (srv in enabled) {
            val snap = fresh[srv.id] ?: continue
            val rows = writeChannels(ctx, srv, snap.channels)
            writePrograms(ctx, srv, rows, if (epgDays > 0) snap.events else emptyList())
            if (withRecordings) writeRecordings(ctx, srv, rows, snap.dvr)
            channels += snap.channels.size
            events += snap.events.size
            recordings += snap.dvr.size
        }
        removeRecordingsOf(ctx, if (withRecordings) keepServers else emptySet())
        val e = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
            .putLong("last", System.currentTimeMillis())
            .putInt("channels", channels)
            .putInt("events", events)
            .putInt("recordings", recordings)
            .putInt("logos_ok", logos.ok)
            .putInt("logos_total", logos.total)
            .putString("logos_error", logos.error)
        if (errors.isEmpty()) e.remove("error") else e.putString("error", errors.joinToString("; "))
        e.apply()
        if (enabled.isNotEmpty() && fresh.isEmpty()) throw IllegalStateException(errors.joinToString("; "))
        Log.i(TAG, "synced $channels channels, $events events, $recordings recordings from ${fresh.size} server(s)")
        return channels
    }

    /** Channel key ("server:channel") → row id in TvContract.Channels. */
    fun channelRows(ctx: Context): Map<String, Long> {
        val out = HashMap<String, Long>()
        ctx.contentResolver.query(
            TvContract.buildChannelsUriForInput(inputId(ctx)),
            arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) out[c.getString(1) ?: "row${c.getLong(0)}"] = c.getLong(0)
        }
        return out
    }

    private fun writeChannels(ctx: Context, srv: io.simplytv.ServerConfig, channels: List<HChannel>): Map<Long, Long> {
        val cr = ctx.contentResolver
        val input = inputId(ctx)
        val existing = channelRows(ctx).filterKeys { it.startsWith(srv.id + ":") }
        val keep = HashSet<String>()
        val result = HashMap<Long, Long>()
        for (ch in channels) {
            val k = key(srv.id, ch.id)
            val v = ContentValues().apply {
                put(TvContract.Channels.COLUMN_INPUT_ID, input)
                put(TvContract.Channels.COLUMN_DISPLAY_NUMBER, ch.number.toString())
                put(TvContract.Channels.COLUMN_DISPLAY_NAME, ch.name)
                put(TvContract.Channels.COLUMN_SERVICE_ID, ch.id.toInt())
                put(TvContract.Channels.COLUMN_ORIGINAL_NETWORK_ID, 0)
                put(TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID, 0)
                put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_OTHER)
                put(TvContract.Channels.COLUMN_SERVICE_TYPE, if (ch.radio) TvContract.Channels.SERVICE_TYPE_AUDIO else TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO)
                put(TvContract.Channels.COLUMN_SEARCHABLE, 1)
                put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, k)
                put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA, ch.icon.toByteArray())
                put(TvContract.Channels.COLUMN_NETWORK_AFFILIATION, srv.label)
            }
            val row = existing[k]
            val id = if (row != null) {
                cr.update(TvContract.buildChannelUri(row), v, null, null)
                row
            } else {
                val uri = cr.insert(TvContract.Channels.CONTENT_URI, v) ?: continue
                ContentUris.parseId(uri)
            }
            keep.add(k)
            result[ch.id] = id
        }
        // channels removed on the server
        for ((k, row) in existing) if (k !in keep) cr.delete(TvContract.buildChannelUri(row), null, null)
        // logos (best effort, outside the critical path)
        if (io.simplytv.Prefs.tifLogos(ctx)) for (ch in channels) {
            val row = result[ch.id] ?: continue
            val url = Server.iconUrl(ctx, ch.icon, srv) ?: continue
            logos.total++
            try {
                downloadLogo(ctx, url, TvContract.buildChannelLogoUri(row), srv)
                logos.ok++
            } catch (e: Exception) {
                logos.error = "${ch.name}: ${e.message}"
                Log.w(TAG, "logo of ${ch.name} (${Uri.parse(url).buildUpon().clearQuery()}): ${e.message}")
            }
        }
        return result
    }

    /**
     * The TV app shows channel logos only as bitmaps the TV can decode: the logo is decoded
     * here (SVG and broken files are skipped), scaled down and stored as PNG.
     */
    private fun downloadLogo(ctx: Context, url: String, target: Uri, srv: io.simplytv.ServerConfig) {
        val bytes = Server.download(url, auth = srv) ?: throw IllegalStateException("download failed")
        val bmp = io.simplytv.LogoBitmap.decode(bytes, 512)
            ?: throw IllegalStateException(if (io.simplytv.LogoBitmap.isSvg(bytes)) "unreadable SVG" else "not an image")
        ctx.contentResolver.openOutputStream(target)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            ?: throw IllegalStateException("TV database refused the logo")
    }

    /** DVB content nibble → Android canonical genre. */
    private fun genre(ct: Int?): String? {
        if (ct == null || ct <= 0) return null
        val major = if (ct > 0x0f) ct shr 4 else ct
        val g = when (major) {
            0x1 -> TvContract.Programs.Genres.MOVIES
            0x2 -> TvContract.Programs.Genres.NEWS
            0x3 -> TvContract.Programs.Genres.ENTERTAINMENT
            0x4 -> TvContract.Programs.Genres.SPORTS
            0x5 -> TvContract.Programs.Genres.FAMILY_KIDS
            0x6 -> TvContract.Programs.Genres.MUSIC
            0x7 -> TvContract.Programs.Genres.ARTS
            0x8 -> TvContract.Programs.Genres.NEWS
            0x9 -> TvContract.Programs.Genres.EDUCATION
            0xA -> TvContract.Programs.Genres.LIFE_STYLE
            else -> null
        } ?: return null
        return TvContract.Programs.Genres.encode(g)
    }

    private fun writePrograms(ctx: Context, srv: io.simplytv.ServerConfig, rows: Map<Long, Long>, events: List<HEvent>) {
        val cr = ctx.contentResolver
        val now = System.currentTimeMillis()
        val ops = ArrayList<ContentProviderOperation>()
        // replace the guide of every channel (old entries of past days go too)
        for (row in rows.values) {
            ops.add(
                ContentProviderOperation.newDelete(TvContract.buildProgramsUriForChannel(row)).build(),
            )
        }
        flush(ctx, ops)
        for (e in events.sortedBy { it.start }) {
            val row = rows[e.channelId] ?: continue
            if (e.stop * 1000 < now - 6 * 3600_000L || e.stop <= e.start) continue
            val v = ContentValues().apply {
                put(TvContract.Programs.COLUMN_CHANNEL_ID, row)
                put(TvContract.Programs.COLUMN_TITLE, e.title)
                val shortDesc = e.summary.ifEmpty { e.description }
                if (shortDesc.isNotEmpty()) put(TvContract.Programs.COLUMN_SHORT_DESCRIPTION, shortDesc.take(250))
                if (e.description.isNotEmpty()) put(TvContract.Programs.COLUMN_LONG_DESCRIPTION, e.description)
                put(TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS, e.start * 1000)
                put(TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS, e.stop * 1000)
                genre(e.contentType)?.let { put(TvContract.Programs.COLUMN_CANONICAL_GENRE, it) }
                put(TvContract.Programs.COLUMN_INTERNAL_PROVIDER_DATA, key(srv.id, e.id).toByteArray())
            }
            ops.add(ContentProviderOperation.newInsert(TvContract.Programs.CONTENT_URI).withValues(v).build())
            if (ops.size >= 300) flush(ctx, ops)
        }
        flush(ctx, ops)
        Log.d(TAG, "programs written for ${rows.size} channels")
        cr.notifyChange(TvContract.Programs.CONTENT_URI, null)
    }

    /** Finished recordings appear in the TV's "Recordings" list (where supported). */
    fun recordingUri(serverId: String, id: Long) = "simplytv://dvr/$serverId/$id"

    /** Recordings in the TV of servers that are off or removed. */
    private fun removeRecordingsOf(ctx: Context, keepServers: Set<String>) {
        try {
            ctx.contentResolver.query(
                TvContract.RecordedPrograms.CONTENT_URI,
                arrayOf(TvContract.RecordedPrograms._ID, TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_URI),
                "${TvContract.RecordedPrograms.COLUMN_INPUT_ID}=?", arrayOf(inputId(ctx)), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val segs = Uri.parse(c.getString(1) ?: "").pathSegments
                    if (segs.size < 2 || segs[0] !in keepServers) {
                        ctx.contentResolver.delete(TvContract.buildRecordedProgramUri(c.getLong(0)), null, null)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun writeRecordings(ctx: Context, srv: io.simplytv.ServerConfig, rows: Map<Long, Long>, dvr: List<HDvr>) {
        val cr = ctx.contentResolver
        val input = inputId(ctx)
        val existing = HashMap<Long, Long>()
        try {
            cr.query(
                TvContract.RecordedPrograms.CONTENT_URI,
                arrayOf(TvContract.RecordedPrograms._ID, TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_URI),
                "${TvContract.RecordedPrograms.COLUMN_INPUT_ID}=?", arrayOf(input), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val segs = Uri.parse(c.getString(1) ?: "").pathSegments
                    if (segs.size < 2 || segs[0] != srv.id) continue
                    val id = segs[1].toLongOrNull() ?: continue
                    existing[id] = c.getLong(0)
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "recorded programs are not available on this TV: ${e.message}")
            return
        }
        val done = dvr.filter { it.state == "completed" && it.size > 0 }
        val keep = done.map { it.id }.toSet()
        for ((id, row) in existing) {
            if (id !in keep) cr.delete(TvContract.buildRecordedProgramUri(row), null, null)
        }
        for (r in done) {
            if (existing.containsKey(r.id)) continue
            val v = ContentValues().apply {
                put(TvContract.RecordedPrograms.COLUMN_INPUT_ID, input)
                r.channelId?.let { rows[it] }?.let { put(TvContract.RecordedPrograms.COLUMN_CHANNEL_ID, it) }
                put(TvContract.RecordedPrograms.COLUMN_TITLE, r.title)
                if (r.description.isNotEmpty()) put(TvContract.RecordedPrograms.COLUMN_SHORT_DESCRIPTION, r.description.take(250))
                put(TvContract.RecordedPrograms.COLUMN_START_TIME_UTC_MILLIS, r.start * 1000)
                put(TvContract.RecordedPrograms.COLUMN_END_TIME_UTC_MILLIS, r.stop * 1000)
                put(TvContract.RecordedPrograms.COLUMN_RECORDING_DURATION_MILLIS, (r.stop - r.start) * 1000)
                put(TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_BYTES, r.size)
                put(TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_URI, recordingUri(srv.id, r.id))
            }
            try {
                cr.insert(TvContract.RecordedPrograms.CONTENT_URI, v)
            } catch (e: Exception) {
                Log.d(TAG, "recorded program ${r.title}: ${e.message}")
            }
        }
    }

    private fun flush(ctx: Context, ops: ArrayList<ContentProviderOperation>) {
        if (ops.isEmpty()) return
        try {
            ctx.contentResolver.applyBatch(TvContract.AUTHORITY, ops)
        } catch (e: Exception) {
            Log.w(TAG, "TV database write failed: ${e.message}")
        }
        ops.clear()
    }
}
