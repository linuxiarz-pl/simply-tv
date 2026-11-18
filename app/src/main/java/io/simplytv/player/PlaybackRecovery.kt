package io.simplytv.player

import android.os.Handler

/** One pending reconnect and one buffering timeout per active live player. */
internal class PlaybackRecovery(private val handler: Handler) {
    private var retryTask: Runnable? = null
    private var bufferingTask: Runnable? = null

    /** Retry indefinitely (one attempt every 5 seconds until playback succeeds). */
    fun retry(action: () -> Unit) {
        cancelBuffering()
        if (retryTask != null) return
        val task = Runnable {
            retryTask = null
            action()
        }
        retryTask = task
        handler.postDelayed(task, RETRY_DELAY_MS)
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
        const val RETRY_DELAY_MS = 5_000L
        const val BUFFERING_TIMEOUT_MS = 20_000L
    }
}
