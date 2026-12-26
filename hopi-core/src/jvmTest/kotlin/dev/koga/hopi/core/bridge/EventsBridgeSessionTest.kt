package dev.koga.hopi.core.bridge

import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsJson
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.json.parseFlatJsonObject
import dev.koga.hopi.core.store.HopiStore
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class EventsBridgeSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = HopiStore()
    private val events = AnalyticsStore()
    private lateinit var client: MemoryConnection
    private lateinit var writer: Thread

    @BeforeTest
    fun setUp() = AnalyticsHook.resetForTests()

    @AfterTest
    fun tearDown() {
        if (::client.isInitialized) client.shutdown()
        scope.cancel()
        store.close()
        AnalyticsHook.resetForTests()
    }

    private fun add(provider: String = "app", name: String = "view") =
        events.add(AnalyticsEvent(0, 1, provider, name, emptyMap(), emptyMap(), false, 96))

    private fun startTail(
        command: String = """{"cmd":"events.tail"}""",
        analytics: Boolean = true,
        blockWritesAfterLines: Int = Int.MAX_VALUE,
        liveCapacity: Int = BridgeSession.liveCapacityFor(store),
    ): Thread {
        if (analytics) check(AnalyticsHook.register(AnalyticsPipeline(events, summaryLog = false)))
        client = MemoryConnection(blockWritesAfterLines)
        val connection = object : BridgeConnection by client {
            override fun write(bytes: ByteArray, length: Int) {
                writer = Thread.currentThread()
                client.write(bytes, length)
            }
        }
        val reader = thread(name = "test-session") {
            BridgeSession(connection, store, BridgeInfo("dev.koga.test", "jvm"), null, scope, liveCapacity).run()
        }
        client.send("""{"cmd":"hello"}""")
        assertEquals(analytics, parseFlatJsonObject(client.nextLine(), Int.MAX_VALUE)?.get("analytics"))
        client.send(command)
        return reader
    }

    private fun Thread.awaitEnd() {
        join(10_000)
        assertFalse(isAlive, "$name did not stop")
    }

    @Test
    fun anEmptyTailReleasesItsSubscriptionWriterAndTransportOnEof() {
        val reader = startTail()
        client.endInput()
        reader.awaitEnd()
        assertEquals(0, events.listenerCount)
        client.awaitShutdown()
        client.awaitClosed()
        writer.awaitEnd()
        assertEquals(1, client.closeCount)
        assertNull(client.nextLineOrEnd())
    }

    @Test
    fun halfCloseDrainsTheFilteredBacklogAndQueuedLiveEventsInOrder() {
        add() // Already seen.
        add(name = "other")
        val first = add()
        val second = add()
        val reader = startTail("""{"cmd":"events.tail","since":1,"provider":"app","name":"view"}""", blockWritesAfterLines = 1)
        client.awaitParkedWrite() // The writer is still on the first backlog event.
        assertEquals(1, events.listenerCount)
        add(provider = "other")
        val third = add()
        add(name = "other")
        val fourth = add()
        client.endInput()
        reader.awaitEnd()
        assertEquals(0, events.listenerCount)
        add() // After EOF, while the writer is still blocked.
        client.releaseWrites()
        for (event in listOf(first, second, third, fourth)) assertEquals(AnalyticsJson.eventLine(event), client.nextLine())
        assertNull(client.nextLineOrEnd())
        assertEquals(1, client.closeCount)
    }

    @Test
    fun unsupportedTailLeavesTheConnectionReadyForAnotherCommand() {
        val reader = startTail(analytics = false)
        client.send("""{"cmd":"list"}""")
        client.endInput()
        reader.awaitEnd()
        assertEquals("UNSUPPORTED", parseFlatJsonObject(client.nextLine(), Int.MAX_VALUE)?.get("code"))
        assertEquals("""{"type":"end"}""", client.nextLine())
        assertNull(client.nextLineOrEnd())
    }

    @Test
    fun overflowingTheLiveQueueEndsTheStreamAndCancelsTheSubscription() {
        val first = add()
        val reader = startTail(blockWritesAfterLines = 1, liveCapacity = 1)
        client.awaitParkedWrite()
        add()
        add()
        client.releaseWrites()
        assertEquals(AnalyticsJson.eventLine(first), client.nextLine())
        assertEquals("SLOW_CLIENT", parseFlatJsonObject(client.nextLine(), Int.MAX_VALUE)?.get("code"))
        assertNull(client.nextLineOrEnd())
        reader.awaitEnd()
        assertEquals(0, events.listenerCount)
    }

    @Test
    fun aSlowClientStuckInTheBacklogIsCutOffEvenAfterTheReaderWasCancelled() {
        // One write parked, a full reply queue and at least one backlog event still to enqueue.
        repeat(BridgeSession.DEFAULT_REPLY_CAPACITY + 2) { add() }
        val reader = startTail(blockWritesAfterLines = 1, liveCapacity = 1)
        client.awaitParkedWrite()
        repeat(2) { add() } // Overflow cancels the pending reply, without any input EOF.
        assertSlowClientIsCutOff(reader)
    }

    @Test
    fun eofAfterOverflowDoesNotStrandAWriterStuckOnALiveEvent() {
        val first = add()
        val reader = startTail(blockWritesAfterLines = 2, liveCapacity = 1)
        assertEquals(AnalyticsJson.eventLine(first), client.nextLine())
        add()
        client.awaitParkedWrite() // The writer has switched from the backlog to live events.
        repeat(2) { add() }
        client.endInput()
        assertSlowClientIsCutOff(reader)
    }

    private fun assertSlowClientIsCutOff(reader: Thread) {
        reader.awaitEnd()
        assertEquals(1, events.listenerCount)
        repeat(2) { add() } // Another queue of events cuts the parked write without releaseWrites().
        client.awaitShutdown()
        writer.awaitEnd()
        assertEquals(0, events.listenerCount)
        assertEquals(1, client.closeCount)
        assertNull(client.nextLineOrEnd())
    }

    @Test
    fun disconnectDuringAWriteCancelsTheSubscriptionAndClosesOnce() {
        add()
        val reader = startTail(blockWritesAfterLines = 1)
        client.awaitParkedWrite()
        client.shutdown()
        reader.awaitEnd()
        writer.awaitEnd()
        assertEquals(0, events.listenerCount)
        assertNull(client.nextLineOrEnd())
        assertEquals(1, client.closeCount)
    }
}
