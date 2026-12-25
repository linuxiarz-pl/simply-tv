package io.simplytv.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ResumeTest {
    @Test
    fun keepsOnlyUsefulPositions() {
        assertEquals(0L, Resume.worth(10_000, 3_600_000))
        assertEquals(600_000L, Resume.worth(600_000, 3_600_000))
        assertEquals(0L, Resume.worth(3_570_000, 3_600_000))
        assertEquals(600_000L, Resume.worth(600_000, -1)) // length unknown
    }
}
