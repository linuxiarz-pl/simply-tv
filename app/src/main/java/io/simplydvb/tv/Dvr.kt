package io.simplydvb.tv

import android.content.Context
import io.simplydvb.tv.htsp.HtsMsg
import io.simplydvb.tv.tif.HDvr
import io.simplydvb.tv.tif.HEvent

/** Recording requests on the server (shared by the guide and the player). */
object Dvr {
    fun record(ctx: Context, e: HEvent): HDvr {
        val r = Server.session(ctx) { it.request(HtsMsg.method("addDvrEntry").put("eventId", e.id)) }
        if (r.int("success") != 1) throw IllegalStateException(r.str("error") ?: "rejected")
        return HDvr(r.long("id") ?: 0, e.channelId, "", e.title, "", e.start, e.stop, "scheduled", 0)
    }

    /** Records a channel from now on without programme data. */
    fun recordNow(ctx: Context, channelId: Long, title: String, seconds: Long): HDvr {
        val now = System.currentTimeMillis() / 1000
        val r = Server.session(ctx) {
            it.request(
                HtsMsg.method("addDvrEntry").put("channelId", channelId).put("start", now)
                    .put("stop", now + seconds).put("title", title),
            )
        }
        if (r.int("success") != 1) throw IllegalStateException(r.str("error") ?: "rejected")
        return HDvr(r.long("id") ?: 0, channelId, "", title, "", now, now + seconds, "recording", 0)
    }

    fun cancel(ctx: Context, r: HDvr) {
        val method = if (r.state == "recording") "stopDvrEntry" else "cancelDvrEntry"
        Server.session(ctx) { it.request(HtsMsg.method(method).put("id", r.id)) }
    }
}
