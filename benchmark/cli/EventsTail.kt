package dev.koga.hopi.cli

import dev.koga.hopi.bench.measure
import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsJson
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.bridge.AgentBridgeServer
import dev.koga.hopi.core.bridge.BridgeConnection
import dev.koga.hopi.core.bridge.BridgeInfo
import dev.koga.hopi.core.bridge.BridgeListener
import dev.koga.hopi.core.bridge.BridgeToken
import dev.koga.hopi.core.store.HopiStore
import java.nio.file.Files
import java.security.SecureRandom
import java.util.HexFormat
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Run separately from the test suite. See events-tail.md for the two JVM profiles. */
fun main() {
    println("held chars since delayMsPer8KiB listReplyB allRepliesB requestsB totalB cliThreadAllocatedB elapsedMs")
    tail(held = 20, chars = 32, since = 19)
    tail(held = 1000, chars = 256, since = 999)
    tail(held = 1000, chars = 256, since = 999, delayMs = 1)
    tail(held = 1000, chars = 256, since = 0)
}

private data class Traffic(var requests: Int = 0, @Volatile var replies: Int = 0, @Volatile var hello: Int = 0)

private class Meter(val delayMs: Long, private val socket: LoopbackListener = LoopbackListener()) : BridgeListener by socket {
    val port get() = socket.port
    val finished = LinkedBlockingQueue<Traffic>()

    override fun accept(): BridgeConnection? {
        val peer = socket.accept() ?: return null
        val traffic = Traffic()
        return object : BridgeConnection by peer {
            override fun read(buffer: ByteArray): Int = peer.read(buffer).also {
                if (it > 0) traffic.requests += it
                if (it < 0) {
                    // The client has consumed the requested events and closed its socket.
                    peer.shutdown()
                    finished.add(traffic.copy())
                }
            }

            override fun write(bytes: ByteArray, length: Int) {
                // The bridge writes hello in one line before the CLI sends events.list.
                if (traffic.replies == 0) traffic.hello = length
                val blocks = (traffic.replies + length) / 8192 - traffic.replies / 8192
                if (delayMs > 0 && blocks > 0) Thread.sleep(delayMs * blocks)
                traffic.replies += length
                peer.write(bytes, length)
            }
        }
    }
}

private fun tail(held: Int, chars: Int, since: Int, delayMs: Long = 0) {
    val events = AnalyticsStore()
    val label = "x".repeat(chars)
    repeat(held) {
        events.add(AnalyticsEvent(0, 1_700_000_000_000L + it, "App", "view", mapOf("label" to label), emptyMap(), false, 160L + chars * 2))
    }
    check(events.size == held)
    val expected = events.since(since.toLong(), held, null, null)
        .joinToString("\n", postfix = "\n", transform = AnalyticsJson::eventLine)
    val meter = Meter(delayMs)
    val token = HexFormat.of().formatHex(SecureRandom().generateSeed(BridgeToken.BYTES))
    val file = Files.createTempFile("hopi-bench-", ".json")
    val store = HopiStore()
    val server = AgentBridgeServer(meter, store, BridgeInfo("dev.koga.test", "jvm"), BridgeToken.of(token))
    try {
        check(AnalyticsHook.register(AnalyticsPipeline(events, summaryLog = false)))
        Files.writeString(file, """{"port":${meter.port},"token":"$token"}""")
        server.start()
        val traffic = mutableSetOf<Traffic>()
        val samples = measure(runs = 7, warmup = 3, threadOnly = true) {
            val run = runCapturing(
                "events", "tail", "--since", "$since", "--max", "${held - since}",
                "--duration", "5s", "--json", "--bridge-file", "$file",
            )
            check(run.exitCode == 0 && run.stderr.isEmpty() && run.stdout == expected) { run }
            traffic += checkNotNull(meter.finished.poll(5, TimeUnit.SECONDS))
        }
        val (requests, replies, hello) = traffic.single()
        val listReply = replies - hello - expected.encodeToByteArray().size
        val ms = String.format(Locale.ROOT, "%.3f", samples.medianNanos / 1e6)
        println("$held $chars $since $delayMs $listReply $replies $requests ${replies + requests} ${samples.medianAllocated} $ms")
    } finally {
        server.close()
        // Wake any writers still waiting for a live event after the client disconnected.
        events.add(checkNotNull(events.get(held.toLong())))
        store.close()
        AnalyticsHook.resetForTests()
        Files.deleteIfExists(file)
    }
}
