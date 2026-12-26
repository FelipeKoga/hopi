package dev.koga.hopi.bench

import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.bridge.BridgeConnection
import dev.koga.hopi.core.bridge.BridgeInfo
import dev.koga.hopi.core.bridge.BridgeSession
import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogStore
import dev.koga.hopi.core.logs.LogsHook
import dev.koga.hopi.core.perf.PerfLock
import dev.koga.hopi.core.store.HopiStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel

private const val CYCLES = 12

private class Client(command: String) : BridgeConnection {
    private val commands = "{\"cmd\":\"hello\"}\n{\"cmd\":\"$command\",\"since\":0}\n".byteInputStream()
    private val hello = CompletableFuture<Thread>()
    @Volatile private var disconnected = false
    @Volatile var closed = 0
    @Volatile var lateWrites = 0
    @Volatile var unexpectedReply: String? = null
    lateinit var writer: Thread
        private set

    override fun read(buffer: ByteArray): Int {
        val count = commands.read(buffer)
        if (count < 0) {
            // Both commands were handled. Ensure hello was written before signalling EOF.
            writer = try {
                hello.get(10, TimeUnit.SECONDS)
            } catch (failure: Exception) {
                // BridgeLineReader treats an Exception from read as a normal disconnect.
                throw AssertionError("Missing hello", failure)
            }
            disconnected = true
        }
        return count
    }

    override fun write(bytes: ByteArray, length: Int) {
        if (disconnected) {
            lateWrites++
            error("disconnected")
        }
        val line = bytes.decodeToString(0, length)
        if ("\"type\":\"hello\"" !in line) unexpectedReply = line
        hello.complete(Thread.currentThread())
    }

    override fun shutdown() = Unit
    override fun close() {
        closed++
    }
}

// Neither store exposes a public count on the baseline. Read both under their own lock.
private fun listenerCount(store: Any): Int {
    fun field(name: String) = store.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(store)
    val lock = field("lock") as PerfLock
    val listeners = field("listeners") as List<*>
    return lock.locked { listeners.size }
}

private fun report(phase: String, store: Any, clients: List<Client>) {
    // A single observation window per group, even when all the writers are stranded.
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
    for (client in clients) {
        val left = deadline - System.nanoTime()
        if (left > 0) TimeUnit.NANOSECONDS.timedJoin(client.writer, left)
        client.unexpectedReply?.let { throw AssertionError(it) }
    }
    println(
        "$phase clients=${clients.size} writers=${clients.count { it.writer.isAlive }} " +
            "listeners=${listenerCount(store)} closed=${clients.sumOf { it.closed }} " +
            "writesAfterEOF=${clients.sumOf { it.lateWrites }}",
    )
}

/** One fresh JVM per profile. See benchmark/bridge/README.md. */
fun main() {
    val events = AnalyticsStore()
    val logs = LogStore()
    check(AnalyticsHook.register(AnalyticsPipeline(events, summaryLog = false)))
    check(LogsHook.register(LogPipeline(logs, summaryLog = false)))
    val http = HopiStore()
    val scope = CoroutineScope(Dispatchers.Default)
    val info = BridgeInfo("dev.koga.test", "jvm")

    fun disconnect(command: String) = List(CYCLES) {
        val client = Client(command)
        // Run the reader synchronously. Each writer runs on its own bridge thread.
        BridgeSession(client, http, info, token = null, scope).run()
        client
    }

    try {
        report("logs.tail", logs, disconnect("logs.tail"))
        val clients = disconnect("events.tail")
        report("events.tail", events, clients)
        events.add(AnalyticsEvent(0, 1, "app", "view", emptyMap(), emptyMap(), false, 96))
        report("after-event", events, clients)
    } finally {
        scope.cancel()
        http.close()
    }
}
