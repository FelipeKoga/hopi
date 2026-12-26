package dev.koga.hopi.cli

import dev.koga.hopi.core.bridge.AgentBridgeServer
import dev.koga.hopi.core.bridge.BridgeConnection
import dev.koga.hopi.core.bridge.BridgeInfo
import dev.koga.hopi.core.bridge.BridgeListener
import dev.koga.hopi.core.bridge.BridgeToken
import dev.koga.hopi.core.json.TransactionJson
import dev.koga.hopi.core.model.HttpTransaction
import dev.koga.hopi.core.store.HopiStore
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.security.SecureRandom
import java.util.HexFormat
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Each sample opens a fresh loopback connection to the app's bridge in the same JVM. */
fun main() {
    println("held command listReplyB allRepliesB stdoutB cliThreadAllocatedB medianMs")
    for (held in listOf(0, 1, 500, 10_001)) benchmark(held)
}

private class ReplyMeter(private val socket: LoopbackListener = LoopbackListener()) : BridgeListener by socket {
    val port get() = socket.port
    val finished = LinkedBlockingQueue<Pair<Long, Long>>()

    override fun accept(): BridgeConnection? {
        val peer = socket.accept() ?: return null
        return object : BridgeConnection by peer {
            private var total = 0L
            private var hello = 0L

            override fun write(bytes: ByteArray, length: Int) {
                peer.write(bytes, length)
                // BridgeSession sends each line in one write, starting with hello.
                if (total == 0L) hello = length.toLong()
                total += length
            }

            override fun close() {
                peer.close()
                finished.add((total - hello) to total)
            }
        }
    }
}

private fun benchmark(held: Int) {
    val capacity = maxOf(1, held)
    val store = HopiStore(maxEntries = capacity, terminalChannelCapacity = capacity)
    val meter = ReplyMeter()
    val token = HexFormat.of().formatHex(SecureRandom().generateSeed(BridgeToken.BYTES))
    val file = Files.createTempFile("hopi-latest-", ".json")
    val server = AgentBridgeServer(meter, store, BridgeInfo("dev.koga.test", "jvm"), BridgeToken.of(token))
    try {
        repeat(held) {
            val id = store.nextId()
            val row = HttpTransaction.pending(id, 1_700_000_000_000L + id, "GET", "https://api.example.com/items/$id", emptyList(), null)
            check(store.submit(row.completed(200, emptyList(), null, 12, "HTTP/1.1")))
        }
        check(store.awaitApplied(10_000) && store.since(0).size == held)
        Files.writeString(file, """{"port":${meter.port},"token":"$token"}""")
        server.start()
        val expectedList = buildString {
            for (id in maxOf(1, held - 19)..held) {
                val row = checkNotNull(store.get(id.toLong()))
                appendLine(TransactionJson.bridgeSummary(row, store.redactor))
            }
        }
        fun sample(expected: String, vararg command: String) {
            val argv = arrayOf(*command, "--bridge-file", file.toString())
            val replies = mutableSetOf<Pair<Long, Long>>()
            val times = LongArray(7)
            val allocations = LongArray(times.size)
            val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
            if (bean.isThreadAllocatedMemorySupported) bean.isThreadAllocatedMemoryEnabled = true
            val thread = Thread.currentThread().id
            for (i in -3 until times.size) {
                val before = bean.getThreadAllocatedBytes(thread)
                val start = System.nanoTime()
                val run = runCapturing(*argv)
                val elapsed = System.nanoTime() - start
                val allocated = bean.getThreadAllocatedBytes(thread) - before
                check(run.exitCode == 0 && run.stderr.isEmpty() && run.stdout == expected) { run }
                replies += checkNotNull(meter.finished.poll(5, TimeUnit.SECONDS))
                if (i >= 0) {
                    times[i] = elapsed
                    allocations[i] = if (before < 0) -1 else allocated
                }
            }
            val (listBytes, total) = replies.single()
            val ms = String.format(Locale.ROOT, "%.3f", times.sorted()[times.size / 2] / 1e6)
            val bytes = allocations.sorted()[times.size / 2]
            println("$held ${command.first()} $listBytes $total ${expected.encodeToByteArray().size} $bytes $ms")
        }
        sample(expectedList, "list", "--limit", "20", "--json")
        sample("$held\n", "mark")
    } finally {
        server.close()
        store.close()
        Files.deleteIfExists(file)
    }
}
