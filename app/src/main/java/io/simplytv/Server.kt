package io.simplytv

import android.content.Context
import android.net.Uri
import io.simplytv.htsp.HtsMsg
import io.simplytv.htsp.HtspClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One simply-dvb (or tvheadend) server. The app keeps a list: the *active* one is used by the
 * player, guide and recordings screens; every server with [tvInput] on feeds its channels into
 * the TV's own TV app.
 */
data class ServerConfig(
    val host: String,
    val htspPort: Int,
    val httpPort: Int,
    val username: String,
    val password: String,
    val id: String = "",
    val name: String = "",
    val tvInput: Boolean = true,
    /** Detected server software: [KIND_SIMPLY], [KIND_TVHEADEND] or "" (not known yet). */
    val kind: String = "",
) {
    /** simply-dvb, or not detected yet: the simply-dvb-only features stay available. */
    val isSimplyDvb get() = kind != KIND_TVHEADEND

    val configured get() = host.isNotBlank()
    val httpBase get() = "http://${if (host.contains(':') && !host.startsWith("[")) "[$host]" else host}:$httpPort"
    val label get() = name.ifBlank { host }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("host", host)
        .put("htsp_port", htspPort).put("http_port", httpPort)
        .put("username", username).put("password", password).put("tv_input", tvInput).put("kind", kind)

    companion object {
        private const val PREFS = "server"
        const val KIND_SIMPLY = "simply-dvb"
        const val KIND_TVHEADEND = "tvheadend"

        /** Server kind from the HTSP hello ("simply-dvb") or `/api/serverinfo` sw_version. */
        fun kindOf(serverName: String, version: String = ""): String =
            if (serverName.contains("simply-dvb", true) || version.contains("simply-dvb", true)) KIND_SIMPLY else KIND_TVHEADEND

        /** Stores the detected kind of server [id]; true when it changed. */
        fun setKind(ctx: Context, id: String, kind: String): Boolean {
            val list = all(ctx)
            val c = list.firstOrNull { it.id == id } ?: return false
            if (c.kind == kind) return false
            write(ctx, list.map { if (it.id == id) it.copy(kind = kind) else it })
            return true
        }

        private fun fromJson(o: JSONObject) = ServerConfig(
            host = o.optString("host"),
            htspPort = o.optInt("htsp_port", 9982),
            httpPort = o.optInt("http_port", 9981),
            username = o.optString("username"),
            password = o.optString("password"),
            id = o.optString("id"),
            name = o.optString("name"),
            tvInput = o.optBoolean("tv_input", true),
            kind = o.optString("kind"),
        )

        fun empty() = ServerConfig("", 9982, 9981, "", "")

        /** All servers (migrates the single server of version 0.3 on first use). */
        fun all(ctx: Context): List<ServerConfig> {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val raw = p.getString("servers", null)
            if (raw == null) {
                val host = p.getString("host", "") ?: ""
                if (host.isEmpty()) return emptyList()
                val legacy = ServerConfig(
                    host = host,
                    htspPort = p.getInt("htsp_port", 9982),
                    httpPort = p.getInt("http_port", 9981),
                    username = p.getString("username", "") ?: "",
                    password = p.getString("password", "") ?: "",
                    id = "s1",
                )
                write(ctx, listOf(legacy))
                p.edit().putString("active", legacy.id).apply()
                return listOf(legacy)
            }
            val a = try {
                JSONArray(raw)
            } catch (_: Exception) {
                JSONArray()
            }
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }.filter { it.id.isNotEmpty() }
        }

        private fun write(ctx: Context, list: List<ServerConfig>) {
            val a = JSONArray()
            list.forEach { a.put(it.toJson()) }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("servers", a.toString()).apply()
        }

        fun byId(ctx: Context, id: String): ServerConfig? = all(ctx).firstOrNull { it.id == id }

        fun activeId(ctx: Context): String? {
            val list = all(ctx)
            val id = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("active", null)
            return (list.firstOrNull { it.id == id } ?: list.firstOrNull())?.id
        }

        /** The server used by the player, guide and recordings screens. */
        fun load(ctx: Context): ServerConfig = activeId(ctx)?.let { byId(ctx, it) } ?: empty()

        fun setActive(ctx: Context, id: String) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("active", id).apply()
        }

        /** Adds (no id yet) or replaces a server; returns it with its id. */
        fun save(ctx: Context, c: ServerConfig): ServerConfig {
            val list = all(ctx).toMutableList()
            val saved = c.copy(
                id = c.id.ifEmpty { UUID.randomUUID().toString().take(8) },
                host = c.host.trim(),
                username = c.username.trim(),
                name = c.name.trim(),
            )
            val i = list.indexOfFirst { it.id == saved.id }
            if (i >= 0) list[i] = saved else list.add(saved)
            write(ctx, list)
            if (list.size == 1 || activeId(ctx) == null) setActive(ctx, saved.id)
            return saved
        }

        fun delete(ctx: Context, id: String) {
            write(ctx, all(ctx).filter { it.id != id })
            if (ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("active", null) == id) {
                all(ctx).firstOrNull()?.let { setActive(ctx, it.id) }
            }
        }
    }
}

/** Helpers on top of the HTSP client for the things the app needs. */
object Server {
    /** Opens a connection to [c] (default: the active server), runs [block] and closes it. */
    fun <T> session(ctx: Context, c: ServerConfig = ServerConfig.load(ctx), block: (HtspClient) -> T): T {
        if (!c.configured) throw IllegalStateException(ctx.getString(R.string.not_configured))
        HtspClient(c.host, c.htspPort, c.username, c.password).use { client ->
            client.connect()
            return block(client)
        }
    }

    /**
     * Playback address of a channel or a recording: the server hands out a path and a
     * ticket (HTSP getTicket) that authorizes the HTTP stream without a password.
     */
    fun ticketUrl(
        ctx: Context,
        client: HtspClient,
        channelId: Long? = null,
        dvrId: Long? = null,
        c: ServerConfig = ServerConfig.load(ctx),
    ): Uri {
        val req = HtsMsg.method("getTicket")
        if (channelId != null) req["channelId"] = channelId
        if (dvrId != null) req["dvrId"] = dvrId
        val r = client.request(req)
        val path = r.str("path") ?: throw IllegalStateException("no stream path")
        val ticket = r.str("ticket") ?: ""
        val b = Uri.parse(c.httpBase + (if (path.startsWith("/")) path else "/$path")).buildUpon()
        if (ticket.isNotEmpty()) b.appendQueryParameter("ticket", ticket)
        return b.build()
    }

    /** GET on the server's HTTP API (tvheadend-compatible JSON), with the token as password. */
    fun getJson(ctx: Context, pathAndQuery: String, c: ServerConfig = ServerConfig.load(ctx)): JSONObject {
        val conn = java.net.URL(c.httpBase + pathAndQuery).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 5000
        if (c.password.isNotEmpty()) {
            val auth = android.util.Base64.encodeToString(
                "${c.username.ifEmpty { "simply-tv" }}:${c.password}".toByteArray(), android.util.Base64.NO_WRAP,
            )
            conn.setRequestProperty("Authorization", "Basic $auth")
        }
        try {
            if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
            return JSONObject(conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            conn.disconnect()
        }
    }

    /** Channel logo address (`channelIcon` is relative, e.g. imagecache/12). */
    /**
     * Downloads a small file (channel logo). Follows redirects itself – also from http to
     * https, which HttpURLConnection refuses to do – because the server redirects to the
     * original address of logos that point to other websites.
     */
    fun download(url: String, maxBytes: Int = 3_000_000, auth: ServerConfig? = null): ByteArray? {
        var u = java.net.URL(url)
        for (hop in 0 until 5) {
            val c = u.openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 5000
            c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "simply-tv (Android TV)")
            // a TV user (login + password) signs in with a header – its password is never put
            // in a URL; only to the server itself, not to sites a logo redirects to
            if (auth != null && auth.username.isNotBlank() && auth.password.isNotEmpty() && u.host.equals(auth.host, true)) {
                val b = android.util.Base64.encodeToString("${auth.username.trim()}:${auth.password}".toByteArray(), android.util.Base64.NO_WRAP)
                c.setRequestProperty("Authorization", "Basic $b")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    u = java.net.URL(u, loc)
                    continue
                }
                if (code != 200) return null
                val out = java.io.ByteArrayOutputStream()
                c.inputStream.use { inp ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > maxBytes) return null
                    }
                }
                return out.toByteArray().takeIf { it.isNotEmpty() }
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    fun iconUrl(ctx: Context, icon: String, c: ServerConfig = ServerConfig.load(ctx)): String? {
        if (icon.isBlank()) return null
        if (icon.startsWith("http://") || icon.startsWith("https://")) return icon
        val sep = if (icon.startsWith("/")) "" else "/"
        // a token goes in the URL (as with tvheadend); a TV user signs in with a header instead
        val auth = if (c.password.isNotEmpty() && c.username.isBlank()) "?ticket=" + Uri.encode(c.password) else ""
        return c.httpBase + sep + icon + auth
    }
}
