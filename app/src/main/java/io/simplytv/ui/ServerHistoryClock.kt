package io.simplytv.ui

/**
 * Server statistics use server epoch seconds, but [SparkView] displays points relative to the
 * Android device's current time. Keep one offset for the current server/tuner so a clock skew
 * doesn't leave the newest samples stranded in the middle of the chart.
 *
 * Only the timestamps used for drawing are translated. HTTP `since` parameters are always in
 * raw server time and must never be passed through this clock.
 */
internal class ServerHistoryClock {
    private var offsetSeconds: Long? = null

    fun reset() {
        offsetSeconds = null
    }

    /** Establish the offset once; later polls must not slide already displayed samples. */
    fun observe(newestServerSeconds: Long, localNowSeconds: Long) {
        if (newestServerSeconds > 0 && offsetSeconds == null) {
            offsetSeconds = localNowSeconds - newestServerSeconds
        }
    }

    fun onDeviceTimeline(serverSeconds: Long): Long = serverSeconds + (offsetSeconds ?: 0L)
}
