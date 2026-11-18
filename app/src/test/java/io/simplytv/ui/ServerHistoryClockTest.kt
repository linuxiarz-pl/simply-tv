package io.simplytv.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerHistoryClockTest {
    @Test fun alignsSlowerServerToDeviceTime() {
        val clock = ServerHistoryClock()
        clock.observe(newestServerSeconds = 1_000L, localNowSeconds = 1_145L)
        assertEquals(1_145L, clock.onDeviceTimeline(1_000L))
        assertEquals(965L, clock.onDeviceTimeline(820L))
    }

    @Test fun preservesOffsetBetweenPolls() {
        val clock = ServerHistoryClock()
        clock.observe(1_000L, 1_145L)
        clock.observe(1_002L, 1_151L)
        assertEquals(1_147L, clock.onDeviceTimeline(1_002L))
    }

    @Test fun resetsOffsetForNewServer() {
        val clock = ServerHistoryClock()
        clock.observe(1_000L, 1_145L)
        clock.reset()
        clock.observe(1_210L, 1_215L)
        assertEquals(1_215L, clock.onDeviceTimeline(1_210L))
    }

    @Test fun ignoresEmptyHistoryUntilFirstSample() {
        val clock = ServerHistoryClock()
        clock.observe(0L, 1_145L)
        clock.observe(1_000L, 1_145L)
        assertEquals(1_145L, clock.onDeviceTimeline(1_000L))
    }
}
