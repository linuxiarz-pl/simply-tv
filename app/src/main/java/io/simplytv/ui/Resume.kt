package io.simplytv.ui

import android.content.Context
import io.simplytv.ServerConfig

/** Where the viewer stopped watching a recording (per server and recording). */
internal object Resume {
    private const val MIN_MS = 30_000L
    private const val END_MS = 60_000L

    private fun p(ctx: Context) = ctx.getSharedPreferences("resume", Context.MODE_PRIVATE)
    private fun prefix(ctx: Context) = (ServerConfig.activeId(ctx) ?: "") + ":"

    fun get(ctx: Context, dvrId: Long): Long = p(ctx).getLong(prefix(ctx) + dvrId, 0)

    /** Position worth keeping: not the first seconds and not the closing ones (0 = forget). */
    fun worth(positionMs: Long, durationMs: Long): Long =
        if (positionMs < MIN_MS || (durationMs > 0 && positionMs > durationMs - END_MS)) 0 else positionMs

    fun set(ctx: Context, dvrId: Long, positionMs: Long) {
        val e = p(ctx).edit()
        if (positionMs > 0) e.putLong(prefix(ctx) + dvrId, positionMs) else e.remove(prefix(ctx) + dvrId)
        e.apply()
    }

    /** Forgets recordings that are gone from the active server. */
    fun prune(ctx: Context, existing: Set<Long>) {
        val pre = prefix(ctx)
        val gone = p(ctx).all.keys.filter { it.startsWith(pre) && it.removePrefix(pre).toLongOrNull() !in existing }
        if (gone.isEmpty()) return
        val e = p(ctx).edit()
        gone.forEach { e.remove(it) }
        e.apply()
    }
}
