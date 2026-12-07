package api.plugins

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SlidingWindowLimiterTest {
    @Test
    fun allowsUpToLimitThenDenies() {
        val limiter = SlidingWindowLimiter(limit = 3, windowMillis = 60_000)
        repeat(3) { assertTrue(limiter.allow("key")) }
        assertFalse(limiter.allow("key"))
        assertTrue(limiter.allow("other"))
    }

    @Test
    fun windowSlides() {
        val limiter = SlidingWindowLimiter(limit = 1, windowMillis = 50)
        assertTrue(limiter.allow("key"))
        assertFalse(limiter.allow("key"))
        Thread.sleep(80)
        assertTrue(limiter.allow("key"))
    }
}
