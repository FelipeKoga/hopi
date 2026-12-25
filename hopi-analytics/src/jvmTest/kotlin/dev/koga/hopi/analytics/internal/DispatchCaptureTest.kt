package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.analytics.HopiDispatch
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsLimits
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.start.HopiToolContext
import dev.koga.hopi.core.start.StartConfig
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.Collections
import java.util.TreeMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `HopiDispatch.capture` through the real runtime, queue and store. */
class DispatchCaptureTest {
    @BeforeTest
    fun startClean() = reset()

    @AfterTest
    fun leaveClean() = reset()

    private fun reset() {
        HopiRuntimes.resetForTests()
        AnalyticsHook.resetForTests()
    }

    /** With redaction off and the summary log on, the settings that show the most. */
    @Test
    fun credentialsStayMaskedAndNothingIsLoggedWhateverTheStartSays() {
        val stderr = ByteArrayOutputStream()
        val previous = System.err
        System.setErr(PrintStream(stderr, true, "UTF-8"))
        val store = try {
            HopiDispatch.capture("early", mapOf("value" to 1), "value")
            AnalyticsEntry().start(
                HopiToolContext(StartConfig(redactedQueryParameters = listOf("partner_id", "_"), redactionDisabled = true, summaryLog = true), null),
            )
            val store = assertNotNull(AnalyticsHook.pipeline).store
            val params = mapOf("value" to 2, "token" to "s3cr3t", "partner_id" to "p4rtner", "_" to "sensitive", "email" to "a@b.c")
            HopiDispatch.capture("quiet_purchase", params, "value,token,partner_id,_")
            HopiAnalytics.track("amplitude", "loud_purchase", mapOf("token" to "manual-token"))
            // One worker, in order: once the manual line is there, the dispatcher's would be too.
            await { "loud_purchase" in stderr.toString("UTF-8") }
            store
        } finally {
            System.setErr(previous)
        }
        val event = assertNotNull(store.get(1))
        assertEquals("app", event.provider)
        assertEquals(mapOf<String, Any?>("value" to 2L, "token" to "<redacted>", "partner_id" to "<redacted>", "_" to "<redacted>"), event.params)
        // The manual event keeps its own rules: shown and logged as the start asked.
        assertEquals("manual-token", store.get(2)?.params?.get("token"))
        assertEquals(2, store.size)
        val log = stderr.toString("UTF-8")
        assertTrue("analytics: 1 dispatcher call(s) before Hopi started are lost" in log, log)
        assertFalse("track call(s)" in log, log)
        for (hidden in listOf("quiet_purchase", "s3cr3t", "p4rtner", "sensitive", "a@b.c", "early")) assertFalse(hidden in log, log)
    }

    @Test
    fun twoEqualCallsAreTwoEvents() {
        val pipeline = register(start = true)
        repeat(2) { HopiDispatch.capture("purchase", mapOf("value" to 1), "value") }
        await { pipeline.store.size == 2 }
        assertEquals(0L, pipeline.dropped)
    }

    @Test
    fun aCaptureInsideACaptureIsDroppedAndTheOuterOneIsKept() {
        val pipeline = register(start = true)
        val params = ReadHook {
            HopiDispatch.capture("inner", mapOf("value" to 2), "value")
            HopiAnalytics.track("amplitude", "manual")
        }
        HopiDispatch.capture("outer", params, "value")
        assertEquals(1L, pipeline.dropped)
        HopiDispatch.capture("next", emptyMap<String, Any?>(), "value")
        await { pipeline.store.size == 3 }
        assertEquals(listOf("manual", "outer", "next"), names(pipeline.store))
        assertEquals(1L, pipeline.dropped)
    }

    @Test
    fun anotherThreadsCaptureIsNotTakenForAReentrantOne() {
        val pipeline = register(start = true)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow = thread {
            HopiDispatch.capture("slow", ReadHook { reading.countDown(); release.await(5, TimeUnit.SECONDS) }, "value")
        }
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        HopiDispatch.capture("other", mapOf("value" to 1), "value")
        await { pipeline.store.size == 1 }
        release.countDown()
        slow.join(5_000)
        await { pipeline.store.size == 2 }
        assertEquals(listOf("other", "slow"), names(pipeline.store))
        assertEquals(0L, pipeline.dropped)
    }

    @Test
    fun anErrorWhileReadingIsCountedAndTheThreadCapturesAgain() {
        val pipeline = register(start = true)
        HopiDispatch.capture("broken", ReadHook { throw StackOverflowError("app map") }, "value")
        assertEquals(1L, pipeline.dropped)
        HopiDispatch.capture("next", mapOf("value" to 1), "value")
        await { pipeline.store.size == 1 }
        assertEquals(listOf("next"), names(pipeline.store))
    }

    /** On a map in access order a lookup is a write: it moves the entry and breaks the app's open iterators. */
    @Test
    fun aMapInAccessOrderIsLeftAsItWas() {
        val pipeline = register(start = true)
        val wrappers = listOf<(Map<String, Any?>) -> Map<String, Any?>>(
            { it }, { Collections.unmodifiableMap(it) }, { Collections.synchronizedMap(it) }, { object : Map<String, Any?> by it {} },
        )
        wrappers.forEachIndexed { index, wrap ->
            val source = LinkedHashMap<String, Any?>(16, 0.75f, true)
            source.putAll(linkedMapOf("value" to 1, "token" to "s3cr3t", "currency" to "EUR", "email" to "a@b.c"))
            val open = source.entries.iterator()
            open.next()
            HopiDispatch.capture("purchase", wrap(source), "currency,value,token,absent")
            // The iterator the app had open goes on, over the same order.
            assertEquals(listOf("token", "currency", "email"), open.asSequence().map { it.key }.toList(), "wrapper $index")
            assertEquals(listOf("value", "token", "currency", "email"), source.keys.toList(), "wrapper $index")
            await { pipeline.store.size == index + 1 }
            val event = assertNotNull(pipeline.store.get(index + 1L))
            assertEquals(mapOf<String, Any?>("currency" to "EUR", "value" to 1L, "token" to "<redacted>"), event.params)
            assertFalse(event.partial)
        }
    }

    @Test
    fun aMapWhoseKeysAreNotStringsKeepsTheNameOnly() {
        val pipeline = register(start = true)
        HopiDispatch.capture("sorted", TreeMap(mapOf(1 to "one")), "value")
        await { pipeline.store.size == 1 }
        val event: AnalyticsEvent = assertNotNull(pipeline.store.get(1))
        assertTrue(event.params.isEmpty())
        assertFalse(event.partial, "the call had no such field")
    }

    @Test
    fun aFullQueueAndAnInvalidListAreCounted() {
        val pipeline = register(start = false)
        HopiDispatch.capture("invalid", mapOf("value" to 1), "value, currency")
        assertEquals(1L, pipeline.dropped)
        repeat(AnalyticsLimits.QUEUE_ITEMS + 2) { HopiDispatch.capture("purchase", null, "") }
        assertEquals(3L, pipeline.dropped)
    }

    /** The caller may change its map as soon as the call returns. */
    @Test
    fun theCallersMapIsNotKept() {
        val pipeline = register(start = false)
        val params = hashMapOf<String, Any?>("value" to "before")
        HopiDispatch.capture("purchase", params, "value")
        params["value"] = "after"
        pipeline.start()
        await { pipeline.store.size == 1 }
        assertEquals("before", pipeline.store.get(1)?.params?.get("value"))
    }

    private fun register(start: Boolean): AnalyticsPipeline {
        val pipeline = AnalyticsPipeline(AnalyticsStore(), summaryLog = false)
        if (start) pipeline.start()
        assertTrue(HopiRuntimes.registerAnalytics(AnalyticsRuntime(pipeline)))
        return pipeline
    }

    private fun names(store: AnalyticsStore): List<String> = store.since(0, 100, null, null).map { it.name }

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            assertTrue(System.currentTimeMillis() < deadline, "timed out")
            Thread.sleep(5)
        }
    }

    /** A map of the app's own that runs [onRead] when its one value is read. */
    private class ReadHook(private val onRead: () -> Unit) : AbstractMap<String, Any?>() {
        override val entries: Set<Map.Entry<String, Any?>> = setOf(
            object : Map.Entry<String, Any?> {
                override val key: String get() = "value"
                override val value: Any?
                    get() {
                        onRead()
                        return 1
                    }
            },
        )
    }
}
