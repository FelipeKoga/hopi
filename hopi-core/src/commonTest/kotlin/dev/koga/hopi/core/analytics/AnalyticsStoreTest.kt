package dev.koga.hopi.core.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalyticsStoreTest {
    private fun event(name: String, approxBytes: Long = 100) = AnalyticsEvent(
        seq = 0,
        timeMs = 1,
        provider = "amplitude",
        name = name,
        params = mapOf("plan" to "pro"),
        extras = emptyMap(),
        partial = false,
        approxBytes = approxBytes,
    )

    @Test
    fun ringKeepsTheNewestEventsAndCountsEvictions() {
        val store = AnalyticsStore()
        repeat(AnalyticsLimits.RING_EVENTS + 1) { store.add(event("e$it")) }
        assertEquals(AnalyticsLimits.RING_EVENTS, store.size)
        assertEquals(1, store.evictedCount.toInt())
        assertNull(store.get(1L))
        assertEquals(2L, store.get(2L)?.seq)
        val newest = AnalyticsLimits.RING_EVENTS + 1L
        assertEquals(newest, store.get(newest)?.seq)
        assertNull(store.get(newest + 1))
        store.clear()
        assertNull(store.get(newest))
    }

    @Test
    fun ringEvictsByBytesToo() {
        val store = AnalyticsStore()
        val big = AnalyticsLimits.RING_BYTES / 4
        repeat(10) { store.add(event("big$it", approxBytes = big)) }
        assertTrue(store.size <= 4, "held ${store.size}")
        assertTrue(store.evictedCount >= 6)
    }

    @Test
    fun sinceAndFilterReturnMatchingEventsInOrder() {
        val store = AnalyticsStore()
        store.add(event("purchase"))
        store.add(event("open"))
        store.add(event("purchase"))
        val found = store.since(0L, 100, provider = "amplitude", name = "purchase")
        assertEquals(listOf(1L, 3L), found.map { it.seq })
    }
}
