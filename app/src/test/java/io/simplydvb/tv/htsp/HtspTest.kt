package io.simplydvb.tv.htsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HtspTest {
    @Test
    fun messageRoundTrip() {
        val m = HtsMsg.method("test")
            .put("zero", 0L).put("small", 5L).put("big", 1_700_000_000_123L).put("u8", 200L).put("neg", -42L)
            .put("s", "zażółć").put("b", byteArrayOf(1, 2, 3))
            .put("l", listOf(1L, "x", HtsMsg().put("k", 7L)))
            .put("m", HtsMsg().put("inner", "v"))
        val wire = m.encode()
        val len = ((wire[0].toInt() and 0xff) shl 24) or ((wire[1].toInt() and 0xff) shl 16) or
            ((wire[2].toInt() and 0xff) shl 8) or (wire[3].toInt() and 0xff)
        assertEquals(wire.size - 4, len)
        val d = HtsMsg.decode(wire, 4, len)
        assertEquals("test", d.method)
        assertEquals(0L, d.long("zero"))
        assertEquals(5L, d.long("small"))
        assertEquals(1_700_000_000_123L, d.long("big"))
        assertEquals(200L, d.long("u8"))
        assertEquals(-42L, d.long("neg"))
        assertEquals("zażółć", d.str("s"))
        assertEquals(3, d.bin("b")!!.size)
        assertEquals(3, d.list("l").size)
        assertEquals(7L, (d.list("l")[2] as HtsMsg).long("k"))
        assertEquals("v", d.map("m")!!.str("inner"))
    }

    /** Against a running server: SIMPLYTV_TEST_HOST=127.0.0.1 SIMPLYTV_TEST_PORT=9982 */
    @Test
    fun liveServer() {
        val host = System.getenv("SIMPLYTV_TEST_HOST")
        assumeTrue(host != null)
        val port = System.getenv("SIMPLYTV_TEST_PORT")?.toInt() ?: 9982
        HtspClient(host!!, port, System.getenv("SIMPLYTV_TEST_USER") ?: "", System.getenv("SIMPLYTV_TEST_PASS") ?: "").use { c ->
            c.connect()
            println("server: ${c.serverName} ${c.serverVersion} htsp ${c.htspVersion}")
            var channels = 0
            var events = 0
            var dvr = 0
            var firstChannel = 0L
            val done = CountDownLatch(1)
            c.onAsync = { m ->
                when (m.method) {
                    "channelAdd" -> { channels++; if (firstChannel == 0L) firstChannel = m.long("channelId") ?: 0 }
                    "eventAdd" -> events++
                    "dvrEntryAdd" -> dvr++
                    "initialSyncCompleted" -> done.countDown()
                }
            }
            c.request(HtsMsg.method("enableAsyncMetadata").put("epg", 1L))
            assertTrue(done.await(60, TimeUnit.SECONDS))
            println("channels=$channels events=$events dvr=$dvr")
            assertTrue(channels > 0)
            val t = c.request(HtsMsg.method("getTicket").put("channelId", firstChannel))
            println("ticket: ${t.str("path")} ${t.str("ticket")}")
            assertTrue(t.str("path")!!.startsWith("/stream/channelid/"))
            val ev = c.request(HtsMsg.method("getEvents").put("channelId", firstChannel).put("numFollowing", 3L))
            println("events of $firstChannel: ${ev.maps("events").map { it.str("title") }}")
        }
    }
}
