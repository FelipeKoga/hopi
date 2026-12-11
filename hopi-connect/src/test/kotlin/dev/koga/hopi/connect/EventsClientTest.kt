package dev.koga.hopi.connect

import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.bridge.JvmAgentBridge
import dev.koga.hopi.core.store.HopiStore
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.jsonPrimitive

/** The `events.*` commands from the host side ([EventsClient]) against the real JVM bridge (docs/design/analytics-debugger.md, "Bridge"). */
class EventsClientTest {
    private val root: Path = Files.createTempDirectory("hopi-events-client")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = HopiStore(maxEntries = 100, scope = scope)
    private val bridge = JvmAgentBridge.start(store, root, app = APP)
    private val closeables = mutableListOf<AutoCloseable>()

    @BeforeTest
    fun setUp() = AnalyticsHook.resetForTests()

    @AfterTest
    fun tearDown() {
        closeables.asReversed().forEach { it.close() }
        AnalyticsHook.resetForTests()
        bridge.close()
        store.close()
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun endpoint(): BridgeEndpoint {
        val (port, token) = readBridgeFile(root.resolve(JvmAgentBridge.BRIDGE_FILE_NAME), missing = "no bridge file")
        return BridgeEndpoint(port, token, Platform.Jvm, APP, unreachableMessage = "nothing serves $APP")
    }

    private fun connect(): BridgeClient = BridgeClient.connect(endpoint(), 10_000).also {
        closeables += it
        it.handshake(null)
    }

    /** Registers a pipeline whose store the test fills directly: the worker thread is not started, so nothing races. */
    private fun registerAnalytics(maxEvents: Int = 1000): AnalyticsStore {
        val analytics = AnalyticsStore(maxEvents = maxEvents)
        assertTrue(AnalyticsHook.register(AnalyticsPipeline(analytics, summaryLog = false)), "the test registers its pipeline")
        return analytics
    }

    private fun add(
        analytics: AnalyticsStore,
        provider: String,
        name: String,
        params: Map<String, Any?> = emptyMap(),
        extras: Map<String, Any?> = emptyMap(),
        partial: Boolean = false,
    ): AnalyticsEvent = analytics.add(AnalyticsEvent(0, 1_700_000_000_000, provider, name, params, extras, partial, 1))

    private fun seqs(lines: List<Reply>): List<Long> = lines.mapNotNull { RemoteAnalyticsEvent.decode(it.json)?.seq }

    @Test
    fun anAppWithoutAnalyticsIsUnsupportedBeforeAnyEventsLine() {
        val client = connect()
        assertEquals(false, client.hello.json.bool("analytics"))
        val refused = assertFailsWith<CliException> { EventsClient(client) }
        assertEquals(ExitCode.UNSUPPORTED, refused.exitCode)
        assertEquals(EventsClient.ANALYTICS_UNSUPPORTED, refused.message)
    }

    @Test
    fun listReadsTheStatusThenTheEventsOldestFirst() {
        val analytics = registerAnalytics(maxEvents = 5)
        add(analytics, "amplitude", "purchase", params = mapOf("plan" to "pro"))
        add(analytics, "mixpanel", "view")
        val lines = EventsClient(connect()).list(limit = 10)

        val status = assertNotNull(RemoteAnalyticsStatus.decode(lines.first().json), "the first line is the status")
        assertEquals(2, status.held)
        assertEquals(5L, status.limit, "the status reports the ring's own size, not the default")
        assertEquals(listOf(1L, 2L), seqs(lines.drop(1)))
    }

    @Test
    fun listFiltersByProviderNameSinceAndLimit() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "purchase") // 1
        add(analytics, "mixpanel", "purchase") // 2
        add(analytics, "amplitude", "view") // 3
        val client = EventsClient(connect())

        assertEquals(listOf(1L, 3L), seqs(client.list(limit = 10, provider = "amplitude")))
        assertEquals(listOf(2L), seqs(client.list(limit = 10, provider = "mixpanel", name = "purchase")))
        assertEquals(listOf(3L), seqs(client.list(since = 2, limit = 10)))
        // The bridge keeps the oldest matches: a limit of 2 gives 1 and 2, not 2 and 3.
        assertEquals(listOf(1L, 2L), seqs(client.list(limit = 2)))
    }

    @Test
    fun getReturnsOneEventWithItsValuesAndAMissingSeqIsNotFound() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "purchase", params = mapOf("plan" to "pro"), extras = mapOf("campaign" to "spring"), partial = true)
        val client = EventsClient(connect())

        val event = assertNotNull(RemoteAnalyticsEvent.decode(client.get(1).json))
        assertEquals("purchase", event.name)
        assertEquals("pro", event.params["plan"]?.jsonPrimitive?.content)
        assertEquals("spring", event.extras["campaign"]?.jsonPrimitive?.content)
        assertTrue(event.partial)

        val missing = assertFailsWith<CliException> { client.get(99) }
        assertEquals(ExitCode.NOT_FOUND, missing.exitCode)
        assertTrue("no event 99" in missing.message.orEmpty(), missing.message.orEmpty())
    }

    @Test
    fun clearDropsEveryHeldEvent() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "a")
        add(analytics, "amplitude", "b")
        val client = EventsClient(connect())

        val cleared = client.clear()
        assertEquals("ok", cleared.type)
        assertEquals(2L, cleared.json["cleared"]?.jsonPrimitive?.content?.toLong())
        assertEquals(emptyList(), seqs(client.list(limit = 10)))
    }

    @Test
    fun tailReplaysTheHeldEventsThenStreamsNewOnesThatMatch() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "purchase") // 1, held
        val client = EventsClient(connect())
        client.tail(since = 0, provider = "mixpanel")

        // Seq 1 is amplitude, so the filter leaves it out of the backlog; seq 3 is amplitude too. Whether seq 2 arrives
        // in the backlog or live depends on timing, but it is the first reply either way.
        add(analytics, "mixpanel", "view") // 2
        add(analytics, "amplitude", "purchase") // 3, filtered out
        assertEquals(2L, RemoteAnalyticsEvent.decode(client.next("the bridge closed").json)?.seq)
    }

    private companion object {
        const val APP = "dev.koga.events.test"
    }
}
