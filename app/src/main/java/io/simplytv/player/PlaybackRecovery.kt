package io.simplytv.player

import android.os.Handler

/** One pending reconnect and one buffering timeout per active live player. */
internal class PlaybackRecovery(private val handler: Handler) {
    private var retryTask: Runnable? = null
    private var bufferingTask: Runnable? = null

    /** Retry indefinitely; the caller picks the delay (see [RetryBackoff]). */
    fun retry(delayMs: Long, action: () -> Unit) {
        cancelBuffering()
        if (retryTask != null) return
        val task = Runnable {
            retryTask = null
            action()
        }
        retryTask = task
        handler.postDelayed(task, delayMs)
    }

    /** A stalled stream may remain BUFFERING without ever reporting a player error. */
    fun watchBuffering(action: () -> Unit) {
        if (retryTask != null || bufferingTask != null) return
        val task = Runnable {
            bufferingTask = null
            action()
        }
        bufferingTask = task
        handler.postDelayed(task, BUFFERING_TIMEOUT_MS)
    }

    fun cancelRetry() {
        retryTask?.let(handler::removeCallbacks)
        retryTask = null
    }

    fun cancelBuffering() {
        bufferingTask?.let(handler::removeCallbacks)
        bufferingTask = null
    }

    fun cancel() {
        cancelRetry()
        cancelBuffering()
    }

    companion object {
        const val BUFFERING_TIMEOUT_MS = 20_000L
    }
}
