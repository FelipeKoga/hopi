package dev.koga.hopi.core.logs

import dev.koga.hopi.logs.HopiLogLevel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogPipelineTest {
    private fun entry(message: String) = LogEntry.bounded(1, HopiLogLevel.INFO, "App", message, LogSource.APP)

    @Test
    fun offeredLinesAreRedactedAndStoredOnHopisThread() {
        val pipeline = LogPipeline(LogStore(), summaryLog = false)
        val stored = CountDownLatch(2)
        pipeline.store.subscribe { stored.countDown() }
        pipeline.start()
        pipeline.start()
        assertTrue(pipeline.offer(entry("password=hunter2")))
        assertTrue(pipeline.offer(entry("two")))
        assertTrue(stored.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("password=<redacted>", "two"), pipeline.store.since(0, 10).entries.map { it.message })
        assertEquals(0, pipeline.dropped)
    }

    @Test
    fun aFullQueueDropsAndCountsWithoutWaiting() {
        // Not started: nothing drains the queue.
        val pipeline = LogPipeline(LogStore(), summaryLog = false)
        repeat(LogLimits.QUEUE_ITEMS) { assertTrue(pipeline.offer(entry("x"))) }
        repeat(3) { assertEquals(false, pipeline.offer(entry("x"))) }
        assertEquals(3, pipeline.dropped)
    }

    @Test
    fun ingestStoresOnTheCallingThread() {
        val pipeline = LogPipeline(LogStore(), summaryLog = false)
        pipeline.ingest(entry("token=abc"))
        assertEquals("token=<redacted>", pipeline.store.get(1)?.message)
    }
}
