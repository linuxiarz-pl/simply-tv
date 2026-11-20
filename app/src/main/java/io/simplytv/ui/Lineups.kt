package io.simplytv.ui

import android.content.Context
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.htsp.HtsMsg
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One programme in the home lineup. */
data class Prog(val title: String, val start: Long, val stop: Long, val summary: String = "") {
    fun progress(t: Long = System.currentTimeMillis() / 1000): Int =
        ((t - start) * 1000 / (stop - start).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
}

/** A channel with what is on it now, as the home screens show it. */
data class LineupChannel(
    val id: Long,
    val number: Int,
    val name: String,
    val icon: String = "",
    val now: Prog? = null,
    val next: Prog? = null,
    /** On a multiplex a tuner has locked already: previewing it costs no extra tuner. */
    val onAir: Boolean = false,
    val recording: Boolean = false,
) {
    val label get() = if (number > 0) "$number · $name" else name

    /** The programme now on, or the next one if this one ended since the lineup was fetched. */
    fun current(t: Long = System.currentTimeMillis() / 1000): Prog? = when {
        now != null && t < now.stop -> now
        next != null && next.start <= t && t < next.stop -> next
        else -> null
    }

    fun upcoming(t: Long = System.currentTimeMillis() / 1000): Prog? =
        if (now != null && t >= now.stop) null else next
}

class Lineup(
    val server: ServerConfig,
    val channels: List<LineupChannel>,
    /** Adapters in total / idle; null on servers without the simply-dvb lineup API. */
    val tunersTotal: Int?,
    val tunersFree: Int?,
    val fetchedAt: Long = System.currentTimeMillis(),
) {
    val onAirCount get() = channels.count { it.onAir }
    val recordingCount get() = channels.count { it.recording }
}

/**
 * Channel lineups of the servers, for the home screens. simply-dvb answers everything in one
 * request (`/api/simply/lineup`); a plain tvheadend gets the channel list over HTSP and the
 * programmes now on from its JSON API.
 */
object Lineups {
    private val cache = HashMap<String, Lineup>()

    /** Cached lineup of [server] when it is younger than [maxAgeMs]. */
    fun cached(server: ServerConfig, maxAgeMs: Long = 60_000): Lineup? = synchronized(cache) {
        cache[server.id]?.takeIf { System.currentTimeMillis() - it.fetchedAt < maxAgeMs }
    }

    /** Blocking: call off the main thread. */
    fun fetch(ctx: Context, server: ServerConfig, maxAgeMs: Long = 60_000): Lineup {
        cached(server, maxAgeMs)?.let { return it }
        val l = try {
            simplyDvb(ctx, server)
        } catch (_: Exception) {
            generic(ctx, server)
        }
        synchronized(cache) { cache[server.id] = l }
        return l
    }

    fun forget(server: ServerConfig) = synchronized(cache) { cache.remove(server.id) }

    private fun prog(o: JSONObject?): Prog? = o?.let {
        val title = it.optString("title")
        if (title.isEmpty()) null else Prog(title, it.optLong("start"), it.optLong("stop"), it.optString("summary"))
    }

    private fun simplyDvb(ctx: Context, server: ServerConfig): Lineup {
        val j = Server.getJson(ctx, "/api/simply/lineup", server)
        val a = j.getJSONArray("channels")
        val list = (0 until a.length()).map { i ->
            val c = a.getJSONObject(i)
            LineupChannel(
                id = c.getLong("id"),
                number = c.optInt("number"),
                name = c.optString("name"),
                icon = c.optString("icon"),
                now = prog(c.optJSONObject("now")),
                next = prog(c.optJSONObject("next")),
                onAir = c.optBoolean("on_air"),
                recording = c.optBoolean("recording"),
            )
        }
        val t = j.optJSONObject("tuners")
        return Lineup(server, sorted(list), t?.optInt("total"), t?.optInt("free"))
    }

    private fun generic(ctx: Context, server: ServerConfig): Lineup {
        val channels = htspChannels(ctx, server)
        val now = HashMap<String, Prog>()
        try {
            val j = Server.getJson(ctx, "/api/epg/events/grid?mode=now&limit=2000", server)
            val e = j.optJSONArray("entries")
            for (i in 0 until (e?.length() ?: 0)) {
                val o = e!!.getJSONObject(i)
                prog(o)?.let { now[o.optString("channelName")] = it }
            }
        } catch (_: Exception) {
            // channels without programmes are still useful
        }
        return Lineup(server, sorted(channels.map { it.copy(now = now[it.name]) }), null, null)
    }

    /** Just the channel list over HTSP (no EPG, no recordings), with a short timeout. */
    fun htspChannels(ctx: Context, server: ServerConfig): List<LineupChannel> =
        Server.session(ctx.applicationContext, server) { client ->
            val done = CountDownLatch(1)
            val channels = ArrayList<LineupChannel>()
            client.onAsync = { msg ->
                when (msg.method) {
                    "channelAdd" -> msg.long("channelId")?.let { id ->
                        synchronized(channels) {
                            channels.add(LineupChannel(id, msg.int("channelNumber") ?: 0,
                                msg.str("channelName") ?: "", msg.str("channelIcon") ?: ""))
                        }
                    }
                    "initialSyncCompleted", "__disconnected" -> done.countDown()
                }
            }
            client.request(HtsMsg.method("enableAsyncMetadata").put("epg", 0L), timeoutSec = 10)
            done.await(8, TimeUnit.SECONDS)
            client.onAsync = null
            synchronized(channels) { ArrayList(channels) }
        }

    private fun sorted(l: List<LineupChannel>) =
        l.sortedWith(compareBy<LineupChannel> { if (it.number > 0) it.number else Int.MAX_VALUE }.thenBy { it.name })
}
