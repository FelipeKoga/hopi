package dev.koga.hopi.core.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AnalyticsPipelineTest {
    private fun event(approxBytes: Long = 1) = AnalyticsEvent(0, 1, "p", "n", emptyMap(), emptyMap(), false, approxBytes)

    @Test
    fun queueRefusesTheItemAfterTheCapAndCountsIt() {
        // The worker is not started, so the queue only fills.
        val pipeline = AnalyticsPipeline(AnalyticsStore(), summaryLog = false)
        repeat(AnalyticsLimits.QUEUE_ITEMS) { assertTrue(pipeline.offer(event())) }
        assertFalse(pipeline.offer(event()))
        assertEquals(1L, pipeline.dropped)
    }

    @Test
    fun queueRefusesByBytes() {
        val pipeline = AnalyticsPipeline(AnalyticsStore(), summaryLog = false)
        val half = AnalyticsLimits.QUEUE_BYTES / 2
        assertTrue(pipeline.offer(event(half)))
        assertTrue(pipeline.offer(event(half)))
        assertFalse(pipeline.offer(event(1)))
        assertEquals(1L, pipeline.dropped)
    }

    @Test
    fun theWorkerStoresAQueuedEventRedacted() {
        val store = AnalyticsStore()
        val pipeline = AnalyticsPipeline(store, summaryLog = false)
        pipeline.start()
        pipeline.offer(AnalyticsEvent(0, 1, "p", "n", mapOf("token" to "secret-value", "plan" to "pro"), emptyMap(), false, 1))
        val deadline = System.currentTimeMillis() + 5_000
        while (store.size == 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
        val stored = assertNotNull(store.get(1L), "the worker stored the event")
        assertEquals("<redacted>", stored.params["token"])
        assertEquals("pro", stored.params["plan"])
    }
}
