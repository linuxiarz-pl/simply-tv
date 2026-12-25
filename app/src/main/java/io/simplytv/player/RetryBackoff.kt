package io.simplytv.player

/**
 * Delays between reconnects: the first one comes almost at once (most drop-outs are gone by
 * then), later ones slow down to one every 5 s, for as long as the stream is away. Playing
 * for [STABLE_MS] starts over; a stream that breaks right after each start does not.
 */
internal class RetryBackoff {
    /** Failed attempts in a row (1 = first reconnect). */
    var attempt = 0
        private set
    private var playingSince = -1L

    /** The stream plays. Call as often as you like. */
    fun playing(nowMs: Long) {
        if (playingSince < 0) playingSince = nowMs
    }

    /** A failure now would follow another one (no [STABLE_MS] of playing in between). */
    fun failedBefore(nowMs: Long) = attempt > 0 && !stable(nowMs)

    private fun stable(nowMs: Long) = playingSince >= 0 && nowMs - playingSince >= STABLE_MS

    /** The stream failed: how long to wait before the next attempt. */
    fun next(nowMs: Long): Long {
        if (stable(nowMs)) attempt = 0
        playingSince = -1
        val d = DELAYS[attempt.coerceAtMost(DELAYS.size - 1)]
        attempt++
        return d
    }

    /** Another channel or a new session. */
    fun reset() {
        attempt = 0
        playingSince = -1
    }

    companion object {
        const val STABLE_MS = 15_000L
        val DELAYS = longArrayOf(300, 1_000, 2_000, 5_000)
    }
}
