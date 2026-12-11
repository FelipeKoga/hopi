package dev.koga.hopi.core.bridge

import dev.koga.hopi.core.json.parseFlatJsonObject
import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.core.logs.LogStore
import dev.koga.hopi.core.logs.LogsHook
import dev.koga.hopi.core.store.HopiStore
import dev.koga.hopi.logs.HopiLogLevel
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel

class LogsBridgeSessionTest {
    private val storeExecutor = Executors.newSingleThreadExecutor()
    private val storeScope = CoroutineScope(SupervisorJob() + storeExecutor.asCoroutineDispatcher())
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun setUp() = LogsHook.resetForTests()

    @AfterTest
    fun tearDown() {
        sessionScope.cancel()
        storeScope.cancel()
        storeExecutor.shutdownNow()
        LogsHook.resetForTests()
    }

    private fun fields(line: String): Map<String, Any?> = assertNotNull(parseFlatJsonObject(line, Int.MAX_VALUE), line)

    private fun assertError(code: BridgeError, line: String) {
        val f = fields(line)
        assertEquals("error", f["type"], line)
        assertEquals(code.name, f["code"], line)
    }

    private fun logs(maxEntries: Int = 100): LogPipeline =
        LogPipeline(LogStore(maxEntries = maxEntries), summaryLog = false).also { check(LogsHook.register(it)) }

    private fun LogPipeline.log(message: String, level: HopiLogLevel = HopiLogLevel.INFO, tag: String = "App") =
        ingest(LogEntry.bounded(5, level, tag, message, LogSource.APP))

    private fun serve(connection: MemoryConnection = MemoryConnection()): MemoryConnection {
        val store = HopiStore(100, 1L shl 20, storeScope)
        thread(name = "test-session") {
            BridgeSession(connection, store, BridgeInfo("dev.koga.sample", "jvm"), null, sessionScope).run()
        }
        return connection
    }

    private fun MemoryConnection.request(line: String): String {
        send(line)
        return nextLine()
    }

    private fun client(): MemoryConnection = serve().also { it.request("{\"cmd\":\"hello\"}") }

    private fun MemoryConnection.message() = fields(nextLine())["message"]

    @Test
    fun helloSaysWhetherLogsAreOn() {
        assertEquals(false, fields(serve().request("{\"cmd\":\"hello\"}"))["logs"])
        logs()
        assertEquals(true, fields(serve().request("{\"cmd\":\"hello\"}"))["logs"])
    }

    @Test
    fun commandsBeforeHelloAreRefused() {
        logs()
        val client = serve()
        for (request in listOf("logs.list\"", "logs.get\",\"seq\":1", "logs.tail\"", "logs.clear\"")) {
            val reply = client.request("{\"cmd\":\"$request}")
            assertError(BridgeError.BAD_REQUEST, reply)
            assertEquals("hello first", fields(reply)["message"], request)
        }
    }

    @Test
    fun withoutTheRuntimeEveryCommandSaysUnsupported() {
        val client = client()
        for (request in listOf("logs.list\"", "logs.get\",\"seq\":1", "logs.tail\"", "logs.clear\"")) {
            assertError(BridgeError.UNSUPPORTED, client.request("{\"cmd\":\"$request}"))
        }
    }

    @Test
    fun listSendsTheStatusTheMatchingEntriesAndEnd() {
        val logs = logs()
        logs.log("one", HopiLogLevel.DEBUG)
        logs.log("two token=abc", HopiLogLevel.ERROR)
        val client = client()
        val status = fields(client.request("""{"cmd":"logs.list","level":"warn"}"""))
        assertEquals(mapOf("type" to "logs", "held" to 2L, "evicted" to 0L, "dropped" to 0L, "limit" to 100L), status)
        assertEquals("two token=<redacted>", client.message())
        assertEquals(mapOf("type" to "end"), fields(client.nextLine()))
        assertEquals("one", fields(client.request("""{"cmd":"logs.get","seq":1}"""))["message"])
        assertError(BridgeError.NOT_FOUND, client.request("""{"cmd":"logs.get","seq":9}"""))
    }

    @Test
    fun clearDropsTheEntries() {
        val logs = logs()
        logs.log("one")
        val client = client()
        assertEquals(mapOf("type" to "ok", "cleared" to 1L), fields(client.request("""{"cmd":"logs.clear"}""")))
        assertEquals(0L, fields(client.request("""{"cmd":"logs.list"}"""))["held"])
        assertEquals(mapOf("type" to "end"), fields(client.nextLine()))
    }

    @Test
    fun tailSendsTheBacklogThenWhatIsLogged() {
        val logs = logs()
        logs.log("one", tag = "Net")
        logs.log("other")
        val client = client()
        client.send("""{"cmd":"logs.tail","tag":"Net"}""")
        assertEquals("one", client.message())
        logs.log("skipped")
        logs.log("two", tag = "Net")
        assertEquals("two", client.message())
    }

    @Test
    fun aTailStartedOnAWrappedRingReportsNoGapForTheBacklog() {
        val logs = logs(maxEntries = 2)
        for (message in listOf("a", "b", "c")) logs.log(message)
        val client = client()
        client.send("""{"cmd":"logs.tail"}""")
        assertEquals("b", client.message())
        assertEquals("c", client.message())
    }

    @Test
    fun aHalfClosedTailStillGetsWhatWasStored() {
        val logs = logs(maxEntries = 1000)
        repeat(600) { logs.log("line $it") }
        val connection = MemoryConnection()
        connection.send("""{"cmd":"hello"}""")
        connection.send("""{"cmd":"logs.tail"}""")
        connection.endInput()
        serve(connection)
        connection.nextLine()
        repeat(600) { assertEquals("line $it", connection.message()) }
        connection.awaitClosed()
    }
}
