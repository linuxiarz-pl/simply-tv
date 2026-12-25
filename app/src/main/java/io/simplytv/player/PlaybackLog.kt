package io.simplytv.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.upstream.Loader
import io.simplytv.R
import org.json.JSONArray
import org.json.JSONObject

/** What went wrong, in words a viewer understands. */
@OptIn(UnstableApi::class)
object PlaybackErrors {
    fun describe(ctx: Context, e: PlaybackException): String {
        val http = causes(e).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val text = when {
            http != null -> return when (http.responseCode) {
                401, 403 -> ctx.getString(R.string.err_access)
                404 -> ctx.getString(R.string.err_not_found)
                503 -> ctx.getString(R.string.err_busy)
                else -> ctx.getString(R.string.err_http, http.responseCode)
            }
            damaged(e) -> R.string.err_damaged
            e.errorCode in 2000..2999 -> R.string.err_network
            e.errorCode in 4000..4999 -> R.string.err_decoder
            e.errorCode in 5000..5999 -> R.string.err_audio
            else -> R.string.err_player
        }
        return ctx.getString(text) + " (" + e.errorCode + ")"
    }

    /** The data could not be parsed (as opposed to: did not arrive). */
    private fun damaged(e: PlaybackException) =
        e.errorCode in 3000..3999 || causes(e).any { it is Loader.UnexpectedLoaderException }

    /** The TV's decoder, audio path or the player itself failed – not the stream's delivery. */
    fun onDevice(e: PlaybackException) = (e as? ExoPlaybackException)?.type != ExoPlaybackException.TYPE_SOURCE

    fun causes(e: Throwable): List<Throwable> = generateSequence(e) { it.cause }.take(8).toList()
}

/**
 * The last playback problems with their technical cause (Settings → Playback diagnostics).
 * Equal problems in a row are counted instead of repeated. Written to disk at most every 5 s,
 * because a bad signal can damage many packets per second.
 */
object PlaybackLog {
    class Entry(val key: String, val where: String, var at: Long, var count: Int)

    private const val MAX = 40
    private const val SAVE_MS = 5_000L
    private const val SAME_MS = 10 * 60_000L
    private val entries = ArrayList<Entry>()
    private var loaded = false
    private var savedAt = 0L

    /** What is playing, for the entries of the parser (it does not know the channel). */
    @Volatile var channel: String = ""

    fun error(ctx: Context, e: PlaybackException, where: String = channel) {
        Log.w("PlaybackLog", "${e.errorCodeName} on $where", e)
        add(ctx, e.errorCodeName + ": " + cause(e), where, force = true)
    }

    fun note(ctx: Context, text: String, where: String = channel) = add(ctx, text, where, force = true)

    /** A damaged piece of the stream was skipped; playback went on. */
    fun damaged(ctx: Context, e: Throwable) =
        add(ctx, ctx.getString(R.string.diag_skipped) + ": " + cause(e), channel, force = false)

    /** Root cause and the place it was thrown at, without access tickets. */
    internal fun cause(e: Throwable): String {
        val root = PlaybackErrors.causes(e).last()
        val at = root.stackTrace.firstOrNull()?.let { " @ " + it.className.substringAfterLast('.') + "." + it.methodName } ?: ""
        return clean(root.javaClass.simpleName + (root.message?.let { " – ${it.take(160)}" } ?: "") + at)
    }

    internal fun clean(s: String) = s.replace(Regex("(ticket|secret|password)=[^&\\s]+"), "$1=…")

    @Synchronized
    private fun add(ctx: Context, key: String, where: String, force: Boolean) {
        load(ctx)
        val now = System.currentTimeMillis()
        val same = entries.takeLast(4).firstOrNull { it.key == key && it.where == where && now - it.at < SAME_MS }
        if (same != null) {
            same.count++
            same.at = now
        } else {
            entries.add(Entry(key, where, now, 1))
            while (entries.size > MAX) entries.removeAt(0)
        }
        val t = SystemClock.elapsedRealtime()
        if (force || t - savedAt > SAVE_MS) {
            savedAt = t
            save(ctx)
        }
    }

    /** Newest first. */
    @Synchronized
    fun list(ctx: Context): List<Entry> {
        load(ctx)
        return entries.sortedByDescending { it.at }
    }

    @Synchronized
    fun clear(ctx: Context) {
        entries.clear()
        loaded = true
        save(ctx)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("playback_log", Context.MODE_PRIVATE)

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val a = JSONArray(prefs(ctx).getString("log", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                entries.add(Entry(it.getString("k"), it.optString("w"), it.getLong("t"), it.optInt("n", 1)))
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    private fun save(ctx: Context) {
        val a = JSONArray()
        entries.forEach { a.put(JSONObject().put("k", it.key).put("w", it.where).put("t", it.at).put("n", it.count)) }
        prefs(ctx).edit().putString("log", a.toString()).apply()
    }
}
