package io.simplytv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryBackoffTest {
    @Test
    fun slowsDownAndStaysAtFiveSeconds() {
        val b = RetryBackoff()
        assertEquals(listOf(300L, 1000L, 2000L, 5000L, 5000L), List(5) { b.next(it * 1000L) })
    }

    @Test
    fun startsOverOnlyAfterStablePlayback() {
        val b = RetryBackoff()
        b.next(0)
        b.playing(1_000)
        assertTrue(b.failedBefore(5_000))
        assertEquals(1000L, b.next(5_000)) // broke again after 4 s
        b.playing(10_000)
        b.playing(24_000) // repeated calls do not move the start
        assertFalse(b.failedBefore(25_000))
        assertEquals(300L, b.next(25_000))
    }
}
