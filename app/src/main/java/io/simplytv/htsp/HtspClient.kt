package io.simplytv.htsp

import android.util.Log
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HtspException(msg: String) : IOException(msg)

/**
 * Minimal HTSP client (tvheadend protocol, as served by simply-dvb on port 9982):
 * hello + SHA-1 digest authentication, request/response matched by `seq`, and
 * asynchronous messages (channelAdd, eventAdd, dvrEntryAdd…) delivered to [onAsync].
 */
class HtspClient(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
) : Closeable {
    private val socket = Socket()
    private lateinit var out: OutputStream
    private val seq = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, LinkedBlockingQueue<HtsMsg>>()
    @Volatile private var closed = false
    private var reader: Thread? = null

    /** Called on the reader thread for messages that are not responses. */
    @Volatile var onAsync: ((HtsMsg) -> Unit)? = null
    var serverName: String = ""
        private set
    var serverVersion: String = ""
        private set
    var htspVersion: Int = 0
        private set

    fun connect(timeoutMs: Int = 6000): HtspClient {
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.tcpNoDelay = true
        socket.soTimeout = 0
        out = socket.getOutputStream()
        val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
        reader = Thread({ readLoop(input) }, "htsp-reader").apply {
            isDaemon = true
            start()
        }
        val hello = request(
            HtsMsg.method("hello")
                .put("htspversion", 34L)
                .put("clientname", "simply-tv")
                .put("clientversion", "0.1"),
        )
        serverName = hello.str("servername") ?: ""
        serverVersion = hello.str("serverversion") ?: ""
        htspVersion = hello.int("htspversion") ?: 0
        if (username.isNotEmpty() || password.isNotEmpty()) {
            val challenge = hello.bin("challenge") ?: ByteArray(0)
            val sha = MessageDigest.getInstance("SHA-1")
            sha.update(password.toByteArray(Charsets.UTF_8))
            sha.update(challenge)
            val r = request(
                HtsMsg.method("authenticate")
                    .put("username", username.ifEmpty { "simply-tv" })
                    .put("digest", sha.digest()),
            )
            if (r.int("noaccess") == 1) throw HtspException("access denied – check the user name and password (token)")
        }
        return this
    }

    /** Sends a request and waits for its response. */
    fun request(msg: HtsMsg, timeoutSec: Long = 20): HtsMsg {
        if (closed) throw HtspException("connection closed")
        val id = seq.getAndIncrement()
        val q = LinkedBlockingQueue<HtsMsg>(1)
        pending[id] = q
        msg["seq"] = id.toLong()
        try {
            // closed between the check above and the registration: nobody would wake us up
            if (closed) throw HtspException("connection closed")
            val bytes = msg.encode()
            synchronized(this) {
                out.write(bytes)
                out.flush()
            }
            val r = q.poll(timeoutSec, TimeUnit.SECONDS)
                ?: throw HtspException("no answer to ${msg.method} from the server")
            if (r.has("__closed")) throw HtspException("connection closed")
            r.str("error")?.let { err ->
                if (r.int("noaccess") == 1) throw HtspException("access denied: $err")
            }
            return r
        } finally {
            pending.remove(id)
        }
    }

    private fun readLoop(input: DataInputStream) {
        try {
            while (!closed) {
                val len = input.readInt()
                if (len < 0 || len > 64 * 1024 * 1024) throw HtspException("bad message length $len")
                val buf = ByteArray(len)
                input.readFully(buf)
                val m = HtsMsg.decode(buf)
                val s = m.int("seq")
                val q = if (s != null) pending[s] else null
                if (q != null) {
                    q.offer(m)
                } else {
                    try {
                        onAsync?.invoke(m)
                    } catch (e: Exception) {
                        Log.w(TAG, "async handler failed", e)
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed) Log.i(TAG, "connection ended: ${e.message}")
        } finally {
            closed = true
            // wake up everybody waiting for an answer
            for (q in pending.values) q.offer(HtsMsg().put("__closed", 1L))
            onAsync?.invoke(HtsMsg.method("__disconnected"))
        }
    }

    val isClosed get() = closed

    override fun close() {
        closed = true
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        private const val TAG = "HtspClient"
    }
}
