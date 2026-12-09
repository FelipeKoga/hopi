package dev.koga.hopi.perf.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** The sampler's cheaper tick: slow memory figures read at most every 5 s of the sampler's clock. */
class SlowReadsTest {
    @Test
    fun aOneSecondIntervalReadsFreshEveryFifthSecondAndRepeatsBetween() {
        var reads = 0
        val cache = RefreshEvery(SLOW_MEMORY_READ_PERIOD_MS) { ++reads }
        var now = 100_000L
        val seen = (1..11).map { cache.next(now).also { now += 1_000 } }
        // Seconds 0, 5 and 10 read; the four between repeat.
        assertEquals(listOf(1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 3), seen)
        assertEquals(3, reads)
    }

    @Test
    fun anIntervalOfFiveSecondsOrMoreReadsEveryTick() {
        for (intervalMs in listOf(5_000L, 10_000L)) {
            var reads = 0
            val cache = RefreshEvery(SLOW_MEMORY_READ_PERIOD_MS) { ++reads }
            var now = 0L
            repeat(6) {
                assertEquals(it + 1, cache.next(now))
                now += intervalMs
            }
            assertEquals(6, reads)
        }
    }

    @Test
    fun aValueIsNeverOlderThanThePeriodPlusOneTick() {
        var reads = 0
        val cache = RefreshEvery(SLOW_MEMORY_READ_PERIOD_MS) { ++reads }
        // 4999 ms after a read: still the old one; 5000 ms: fresh.
        assertEquals(1, cache.next(0))
        assertEquals(1, cache.next(4_999))
        assertEquals(2, cache.next(5_000))
    }

    @Test
    fun resetMakesTheNextTickReadFresh() {
        var reads = 0
        val cache = RefreshEvery(SLOW_MEMORY_READ_PERIOD_MS) { ++reads }
        assertEquals(1, cache.next(0))
        assertEquals(1, cache.next(1_000))
        cache.reset()
        assertEquals(2, cache.next(2_000))
        // The period restarts from the fresh read.
        assertEquals(2, cache.next(6_999))
        assertEquals(3, cache.next(7_000))
    }

    @Test
    fun aNullReadIsCachedToo() {
        var reads = 0
        val cache = RefreshEvery<Long?>(SLOW_MEMORY_READ_PERIOD_MS) { reads++; null }
        for (t in 0L..4L) assertEquals(null, cache.next(t * 1_000))
        assertEquals(1, reads)
    }
}
