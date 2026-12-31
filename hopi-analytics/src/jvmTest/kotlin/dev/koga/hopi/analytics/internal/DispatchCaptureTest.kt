package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsLimits
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.start.HopiToolContext
import dev.koga.hopi.core.start.StartConfig
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.Collections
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
import kotlin.time.TestTimeSource

/** Kotlin app events and destinations through the real runtime, queue and store. */
class DispatchCaptureTest {
    private val destination = HopiAnalytics.destination("value")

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
            val purchase = HopiAnalytics.destination("value", "token", "partner_id", "_", "X-Api-Key", "partnerHeader")
            purchase("early", mapOf("value" to 1))
            AnalyticsEntry().start(
                HopiToolContext(
                    StartConfig(
                        redactedQueryParameters = listOf("partner_id", "_"),
                        redactedHeaders = listOf("partnerHeader"),
                        redactionDisabled = true,
                        summaryLog = true,
                    ),
                    null,
                ),
            )
            val store = assertNotNull(AnalyticsHook.pipeline).store
            val params = mapOf("value" to 2, "token" to "s3cr3t", "partner_id" to "p4rtner", "_" to "sensitive", "email" to "a@b.c")
            val all = params + mapOf("X-Api-Key" to "private-key", "partnerHeader" to "private-header")
            purchase("quiet_purchase", all)
            HopiAnalytics.track("app_purchase", all)
            HopiAnalytics.track("app_open")
            HopiAnalytics.track("amplitude", "loud_purchase", mapOf("token" to "manual-token"))
            // A single worker processes all four events in order.
            await { "loud_purchase" in stderr.toString("UTF-8") }
            store
        } finally {
            System.setErr(previous)
        }
        val event = assertNotNull(store.get(1))
        assertEquals("app", event.provider)
        val secrets = listOf("token", "partner_id", "_", "X-Api-Key", "partnerHeader")
        assertEquals(mapOf("value" to 2L) + secrets.associateWith { "<redacted>" }, event.params)
        val app = assertNotNull(store.get(2))
        assertEquals("app", app.provider)
        assertEquals("app_purchase", app.name)
        assertEquals(event.params + ("email" to "a@b.c"), app.params)
        assertTrue(app.extras.isEmpty())
        assertFalse(app.partial)
        val nameOnly = assertNotNull(store.get(3))
        assertEquals("app", nameOnly.provider)
        assertEquals("app_open", nameOnly.name)
        assertTrue(nameOnly.params.isEmpty())
        assertFalse(nameOnly.partial)
        // An explicit provider keeps its own rules, including the requested summary log.
        assertEquals("manual-token", store.get(4)?.params?.get("token"))
        assertEquals(4, store.size)
        val log = stderr.toString("UTF-8")
        assertTrue("analytics: 1 destination call(s) before Hopi started are lost" in log, log)
        assertFalse("track call(s)" in log, log)
        val hidden = listOf("quiet_purchase", "app_purchase", "app_open", "s3cr3t", "p4rtner", "sensitive", "a@b.c", "early")
        for (value in hidden) assertFalse(value in log, log)
    }

    @Test
    fun configuredHeadersAndEmbeddedCredentialsReachNeitherStoreNorSummaryLog() {
        val stderr = ByteArrayOutputStream()
        val previous = System.err
        System.setErr(PrintStream(stderr, true, "UTF-8"))
        try {
            val config = StartConfig(redactedHeaders = listOf("Client-Ref"), redactedQueryParameters = listOf("Partner-ID"), summaryLog = true)
            AnalyticsEntry().start(HopiToolContext(config, null))
            val store = assertNotNull(AnalyticsHook.pipeline).store
            val url = "https://user:hiddenPass@example.test?partner_id=hiddenId&page=2"
            val params = mapOf("value" to url, "clientRef" to "hiddenRef", "x_auth_token" to "hiddenAuth")
            destination("selected", params)
            HopiAnalytics.track("shared", params)
            HopiAnalytics.track("amplitude", "page_view", params, mapOf("details" to """{"token":"hiddenJson","ok":true}"""))
            await { "page_view" in stderr.toString("UTF-8") }
            for (seq in 1L..3L) {
                val event = assertNotNull(store.get(seq))
                assertEquals("https://<redacted>@example.test?partner_id=<redacted>&page=2", event.params["value"])
                if (seq > 1L) {
                    assertEquals("<redacted>", event.params["clientRef"])
                    assertEquals("<redacted>", event.params["x_auth_token"])
                }
            }
            assertEquals("""{"token":"<redacted>","ok":true}""", store.get(3)?.extras?.get("details"))
            assertFalse("hidden" in stderr.toString("UTF-8"))
        } finally {
            System.setErr(previous)
        }
    }

    @Test
    fun unsafeOptOutAppliesOnlyToExplicitProviders() {
        AnalyticsEntry().start(HopiToolContext(StartConfig(redactionDisabled = true, summaryLog = false), null))
        val store = assertNotNull(AnalyticsHook.pipeline).store
        val params = mapOf("value" to "Bearer private")
        destination("selected", params)
        HopiAnalytics.track("shared", params)
        HopiAnalytics.track("app", "explicit", params)
        await { store.size == 3 }
        assertEquals("Bearer <redacted>", store.get(1)?.params?.get("value"))
        assertEquals("Bearer <redacted>", store.get(2)?.params?.get("value"))
        assertEquals("Bearer private", store.get(3)?.params?.get("value"))
    }

    @Test
    fun twoEqualCallsAreTwoEvents() {
        val pipeline = register(start = true)
        repeat(2) { destination("purchase", mapOf("value" to 1)) }
        await { pipeline.store.size == 2 }
        assertEquals(0L, pipeline.dropped)
    }

    @Test
    fun aCaptureInsideACaptureIsDroppedAndTheOuterOneIsKept() {
        val pipeline = register(start = true)
        val params = ReadHook {
            destination("inner", mapOf("value" to 2))
            HopiAnalytics.track("amplitude", "manual")
        }
        destination("outer", params)
        assertEquals(1L, pipeline.dropped)
        destination("next", emptyMap())
        await { pipeline.store.size == 3 }
        assertEquals(listOf("manual", "outer", "next"), names(pipeline.store))
        assertEquals(1L, pipeline.dropped)
    }

    @Test
    fun appCallsShareTheGuardWithDestinationsAndReleaseItAfterErrors() {
        val pipeline = register(start = true)
        HopiAnalytics.track("outer", ReadHook {
            HopiAnalytics.track("inner")
            destination("nested", emptyMap())
        })
        destination("other", ReadHook { HopiAnalytics.track("inner", emptyMap()) })
        HopiAnalytics.track("broken", ReadHook { throw Error("map") })
        HopiAnalytics.track("next")
        await { pipeline.store.size == 3 }
        assertEquals(listOf("outer", "other", "next"), names(pipeline.store))
        assertEquals(4L, pipeline.dropped)
    }

    @Test
    fun anotherThreadsCaptureIsNotTakenForAReentrantOne() {
        val pipeline = register(start = true)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow = thread {
            destination("slow", ReadHook { reading.countDown(); release.await(5, TimeUnit.SECONDS) })
        }
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        destination("other", mapOf("value" to 1))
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
        destination("broken", ReadHook { throw StackOverflowError("app map") })
        assertEquals(1L, pipeline.dropped)
        destination("next", mapOf("value" to 1))
        await { pipeline.store.size == 1 }
        assertEquals(listOf("next"), names(pipeline.store))
    }

    /** On a map in access order a lookup is a write: it moves the entry and breaks the app's open iterators. */
    @Test
    fun aMapInAccessOrderIsLeftAsItWas() {
        val pipeline = register(start = true)
        val purchase = HopiAnalytics.destination("currency", "value", "token", "absent")
        val wrappers = listOf<(Map<String, Any?>) -> Map<String, Any?>>(
            { it }, { Collections.unmodifiableMap(it) }, { Collections.synchronizedMap(it) }, { object : Map<String, Any?> by it {} },
        )
        wrappers.forEachIndexed { index, wrap ->
            val source = LinkedHashMap<String, Any?>(16, 0.75f, true)
            source.putAll(linkedMapOf("value" to 1, "token" to "s3cr3t", "currency" to "EUR", "email" to "a@b.c"))
            val open = source.entries.iterator()
            open.next()
            purchase("purchase", wrap(source))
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
    fun appTrackSnapshotsTheMapInAccessOrderBeforeReturning() {
        val pipeline = register(start = false)
        val source = LinkedHashMap<String, Any?>(16, 0.75f, true)
        source.putAll(linkedMapOf("amount" to 1, "token" to "private", "currency" to "BRL"))
        val open = source.entries.iterator()
        open.next()
        repeat(2) { HopiAnalytics.track("purchase", Collections.unmodifiableMap(source)) }
        assertEquals(listOf("token", "currency"), open.asSequence().map { it.key }.toList())
        source.clear()
        pipeline.start()
        await { pipeline.store.size == 2 }
        val expected = linkedMapOf("amount" to 1L, "token" to "<redacted>", "currency" to "BRL")
        for (seq in 1L..2L) {
            val event = assertNotNull(pipeline.store.get(seq))
            assertEquals(expected, event.params)
            assertEquals(expected.keys.toList(), event.params.keys.toList())
        }
    }

    @Test
    fun byDefaultOnlyTheNameIsCapturedAndTheMapIsNeverRead() {
        val pipeline = register(start = true)
        val params = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() = error("read")
        }
        HopiAnalytics.destination()("purchase", params)
        await { pipeline.store.size == 1 }
        val event = assertNotNull(pipeline.store.get(1))
        assertEquals("app", event.provider)
        assertEquals("purchase", event.name)
        assertTrue(event.params.isEmpty())
        assertFalse(event.partial)
    }

    @Test
    fun callsToAFullQueueAreCounted() {
        val pipeline = register(start = false)
        val namesOnly = HopiAnalytics.destination()
        repeat(AnalyticsLimits.QUEUE_ITEMS + 2) { namesOnly("purchase", emptyMap()) }
        assertEquals(2L, pipeline.dropped)
        HopiAnalytics.track("purchase", mapOf("value" to 1))
        assertEquals(3L, pipeline.dropped)
    }

    /** The caller may change its map as soon as the call returns. */
    @Test
    fun theCallersMapIsNotKept() {
        val pipeline = register(start = false)
        val params = hashMapOf<String, Any?>("value" to "before")
        destination("purchase", params)
        params["value"] = "after"
        pipeline.start()
        await { pipeline.store.size == 1 }
        assertEquals("before", pipeline.store.get(1)?.params?.get("value"))
    }

    private fun register(start: Boolean): AnalyticsPipeline {
        val pipeline = AnalyticsPipeline(AnalyticsStore(), summaryLog = false)
        if (start) pipeline.start()
        // A scheduling pause must not exhaust the map budget before ReadHook runs.
        // DispatchProjectionTest advances this same clock to exercise the cutoff.
        val projection = DispatchProjection(emptyList(), TestTimeSource())
        assertTrue(HopiRuntimes.registerAnalytics(AnalyticsRuntime(pipeline, projection)))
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
