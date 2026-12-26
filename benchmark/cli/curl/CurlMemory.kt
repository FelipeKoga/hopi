package dev.koga.hopi.cli

import com.sun.management.ThreadMXBean
import dev.koga.hopi.core.bridge.AgentBridgeServer
import dev.koga.hopi.core.bridge.BridgeConnection
import dev.koga.hopi.core.bridge.BridgeInfo
import dev.koga.hopi.core.bridge.BridgeListener
import dev.koga.hopi.core.bridge.BridgeToken
import dev.koga.hopi.core.bridge.bridgeFileJson
import dev.koga.hopi.core.model.CapturedBody
import dev.koga.hopi.core.model.HttpTransaction
import dev.koga.hopi.core.store.HopiStore
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

private const val WARMUP = 2
private const val RUNS = 5
private const val JSON = "application/json"
private val requestBody = System.getenv("HOPI_BENCH_GET_REQUEST") == "1"
private const val EXPECTED = "curl -X POST 'https://example.test/cart?token=<redacted>' -H 'Content-Type: application/json' " +
    """-H 'Authorization: <redacted>' --data-raw '{"q":"tea","password":"<redacted>"}'""" + "\n"

private val threads = ManagementFactory.getPlatformMXBean(ThreadMXBean::class.java).apply {
    check(isThreadAllocatedMemoryEnabled) { "Enable JVM thread allocation counters" }
}

private fun transaction(id: Long, size: Int): HttpTransaction {
    fun body(text: String) = text.encodeToByteArray().let { CapturedBody(it, it.size.toLong(), false, JSON, null) }
    val row = """{"id":123,"name":"widget","qty":8,"price":75},"""
    val end = "{}]}"
    val response = buildString(size) {
        append("""{"token":"OMIT_ME","items":[""")
        while (length + row.length + end.length <= size) append(row)
        append(end)
        append(" ".repeat(size - length))
    }
    val type = "Content-Type" to JSON
    return HttpTransaction.pending(
        id, 1, "POST", "https://example.test/cart?token=OMIT_ME",
        listOf(type, "Authorization" to "Bearer OMIT_ME"), body("""{"q":"tea","password":"OMIT_ME"}"""), source = "ktor",
    ).completed(200, listOf(type, "Set-Cookie" to "OMIT_ME"), body(response), 9, "HTTP/1.1")
}

/** Run in a separate JVM so only the CLI faces the small heap limit. */
private object CurlClient {
    @JvmStatic
    fun main(args: Array<String>) {
        val file = Path.of(args.single())
        val dir = file.parent
        val command = if (requestBody) listOf("get", "1", "--body", "request") else listOf("curl", "1")
        val argv = command + listOf("--bridge-file", file.toString())
        val expected = (if (requestBody) """{"q":"tea","password":"<redacted>"}""" else EXPECTED).encodeToByteArray()
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val environment = CliEnvironment(
            out, err, env = emptyMap(), userHome = dir.toString(), isMac = false, isExecutable = { false },
            usbmuxdSocket = dir, jvmBridgeRoot = dir, apksimSockets = dir, uid = 1,
        )
        val allocated = LongArray(RUNS)
        val elapsed = LongArray(RUNS)
        for (i in -WARMUP until RUNS) {
            out.reset()
            val before = threads.currentThreadAllocatedBytes
            val start = System.nanoTime()
            val exit = runCli(argv, environment)
            val nanos = System.nanoTime() - start
            val bytes = threads.currentThreadAllocatedBytes - before
            check(exit == 0 && err.size() == 0 && out.toByteArray().contentEquals(expected)) {
                "$command failed or redacted stdout changed"
            }
            if (i >= 0) {
                allocated[i] = bytes
                elapsed[i] = nanos
            }
        }
        println("${allocated.sorted()[RUNS / 2]} ${out.size()} ${elapsed.sorted()[RUNS / 2] / 1000}")
    }
}

private data class Sample(val request: Int, val reply: Int, val writer: Long)

/** Count the actual get lines, including LF, at the socket boundary of each bridge session. */
private class CurlMeter(private val socket: LoopbackListener = LoopbackListener()) : BridgeListener by socket {
    val port get() = socket.port
    val samples = CopyOnWriteArrayList<Sample>()

    override fun accept(): BridgeConnection? {
        val peer = socket.accept() ?: return null
        return object : BridgeConnection by peer {
            private var lines = 0
            private var request = 0
            private var reply = 0
            private var sentHello = false

            override fun read(buffer: ByteArray): Int = peer.read(buffer).also { count ->
                for (i in 0 until count) {
                    if (lines == 2) request++ // Skip the token and hello.
                    if (buffer[i] == '\n'.code.toByte()) lines++
                }
            }

            override fun write(bytes: ByteArray, length: Int) {
                // BridgeSession writes at most one line per slice, with LF on its final slice.
                if (sentHello) reply += length
                if (length > 0 && bytes[length - 1] == '\n'.code.toByte()) {
                    if (sentHello) samples += Sample(request, reply, threads.currentThreadAllocatedBytes)
                    sentHello = true
                }
                peer.write(bytes, length)
            }
        }
    }
}

fun main(args: Array<String>) {
    val (directory, pair, classpath, kib, heap) = args
    val size = kib.toInt() * 1024
    val file = Path.of(directory, "bridge.json")
    val store = HopiStore()
    val meter = CurlMeter()
    val token = BridgeToken.generate()
    val server = AgentBridgeServer(meter, store, BridgeInfo("mem", "jvm"), token)
    try {
        val tx = transaction(store.nextId(), size)
        check(store.redactor.enabled && store.submit(tx) && store.awaitApplied(2000))
        check(store.get(tx.id)?.responseBody?.capturedBytes == size) { "Full response missing" }
        Files.writeString(file, bridgeFileJson(meter.port, token))
        server.start()
        print("$pair $kib $heap ")
        val child = ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-XX:ActiveProcessorCount=2", "-Xmx${heap}m", "-cp", classpath, CurlClient::class.java.name, file.toString(),
        ).start()
        if (!child.waitFor(60, TimeUnit.SECONDS)) {
            child.destroyForcibly()
            error("CLI timed out")
        }
        check(store.get(tx.id) == tx) { "Store changed" }
        val stderr = child.errorReader().readText()
        val constrainedBase = pair == "base/base" && kib == "8192" && heap == "32"
        if (constrainedBase && child.exitValue() != 0 && "java.lang.OutOfMemoryError: Java heap space" in stderr) {
            println("OOM")
            return
        }
        check(child.exitValue() == 0 && stderr.isEmpty()) { "CLI failed: $stderr" }
        val samples = meter.samples
        check(samples.size == WARMUP + RUNS) { "Unexpected reply count" }
        val (request, reply) = samples.first()
        // Both runtimes in the get benchmark already understand omitResponseBody.
        val omitted = if (requestBody) pair.startsWith("candidate/") else pair == "candidate/candidate"
        check(samples.all { it.request == request && it.reply == reply } && (reply < size) == omitted) {
            "Unexpected wire size, check classpaths"
        }
        val writer = samples.drop(WARMUP).map { it.writer }.sorted()[RUNS / 2]
        val result = checkNotNull(child.inputReader().readLine()) { "Missing CLI measurements" }
        println("$request $reply $writer $result")
    } finally {
        server.close()
        store.close()
        Files.deleteIfExists(file)
    }
}
