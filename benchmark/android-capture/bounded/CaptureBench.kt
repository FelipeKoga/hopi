package dev.koga.hopi.bench

import dev.koga.hopi.android.internal.AndroidCapture
import dev.koga.hopi.android.internal.BoundedCapture
import dev.koga.hopi.android.internal.OkHttpRecord
import dev.koga.hopi.core.store.HopiStore
import java.util.Arrays
import java.util.Locale
import java.util.Random
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer

private const val DEFAULT = 256 * 1024
private const val MEDIUM = 2 * 1024 * 1024
private const val LARGE = 8 * 1024 * 1024

/** In-memory reads with a fixed upper bound on the bytes returned per source read. */
fun main(args: Array<String>) {
    val (round, version, path) = args
    val label = "$round,$version"
    when (path) {
        "direct" -> runDirect(label)
        "response" -> ResponseTrial().use { it.run(label) }
        else -> error("Unknown benchmark path: $path")
    }
}

private inline fun forEachCase(run: (bytes: Int, chunk: Int) -> Unit) {
    for (bytes in intArrayOf(64 * 1024, DEFAULT, MEDIUM, LARGE)) {
        for (chunk in intArrayOf(8192, 1024, 128)) run(bytes, chunk)
    }
}

private inline fun measure(label: String, size: Int, chunk: Int, cap: Int, trial: () -> Long) {
    trial()
    val times = LongArray(7) { trial() }
    times.sort()
    System.out.printf(
        Locale.ROOT, "%s,%d,%d,%d,%.4f,%.4f,%.4f%n",
        label, size, chunk, cap, times[3] / 1e6, times.first() / 1e6, times.last() / 1e6,
    )
}

private fun fragment(size: Int): ByteArray = ByteArray(size).also { Random(4901L).nextBytes(it) }

private fun verify(bytes: ByteArray, total: Int, fragment: ByteArray) {
    check(bytes.size == total) { "Wrong length" }
    for (i in 0 until total step maxOf(1, total / 4000)) {
        check(bytes[i] == fragment[i % fragment.size]) { "Wrong byte at $i" }
    }
}

private fun runDirect(label: String) {
    repeat(10) {
        copy(DEFAULT, 1024, retain = false, passes = 10)
        copy(DEFAULT, 1024, retain = true, passes = 10)
    }
    // Warm the large path too. Otherwise JIT recompilation spills into the first large cases.
    repeat(24) {
        copy(MEDIUM, 128, retain = false, passes = 1)
        copy(MEDIUM, 128, retain = true, passes = 1)
    }
    forEachCase { bytes, chunk ->
        val passes = maxOf(1, 1024 * 1024 / bytes)
        measure("$label,retained", bytes, chunk, bytes) { copy(bytes, chunk, retain = true, passes) }
        measure("$label,drained", bytes, chunk, bytes) { copy(bytes, chunk, retain = false, passes) }
    }
}

private fun copy(total: Int, chunk: Int, retain: Boolean, passes: Int): Long {
    val data = fragment(chunk)
    var elapsed = 0L
    repeat(passes) {
        val capture = BoundedCapture(total, total.toLong())
        val sink = Buffer()
        val start = System.nanoTime()
        var pos = 0
        while (pos < total) {
            val n = minOf(chunk, total - pos)
            sink.write(data, 0, n)
            capture.take(sink, sink.size - n, n.toLong())
            if (!retain) sink.skip(n.toLong())
            pos += n
        }
        capture.freeze()
        elapsed += System.nanoTime() - start
        check(capture.total == total.toLong())
        check(sink.size == if (retain) total.toLong() else 0L)
        verify(capture.bytes(), total, data)
        sink.clear()
    }
    return elapsed / passes
}

private class ResponseTrial : AutoCloseable {
    private val client = OkHttpClient()
    private val request = Request.Builder().url("https://hopi.invalid/").build()
    private val store = HopiStore()

    override fun close() = store.close()

    fun run(label: String) {
        repeat(64) { read(DEFAULT, 1024, DEFAULT) }
        repeat(24) { read(MEDIUM, 128, LARGE) }
        forEachCase { bytes, chunk ->
            for (cap in intArrayOf(0, DEFAULT, LARGE)) {
                if (cap == LARGE && bytes <= DEFAULT) continue
                measure("$label,bytes", bytes, chunk, cap) { read(bytes, chunk, cap) }
            }
        }
    }

    private fun read(total: Int, chunk: Int, cap: Int): Long {
        val data = fragment(chunk)
        val fragments = object : Source {
            private var remaining = total

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (remaining == 0) return -1L
                val n = minOf(byteCount, minOf(chunk, remaining).toLong()).toInt()
                sink.write(data, 0, n)
                remaining -= n
                return n.toLong()
            }

            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }
        var body = fragments.buffer().asResponseBody(contentLength = total.toLong())
        if (cap > 0) {
            val record = OkHttpRecord(AndroidCapture.Target(store, cap), request, client.newCall(request))
            record.started()
            val response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .body(body)
                .build()
            body = checkNotNull(record.responded(response).body)
        }
        val start = System.nanoTime()
        val bytes = body.bytes()
        val elapsed = System.nanoTime() - start
        verify(bytes, total, data)
        if (cap > 0) {
            check(store.awaitApplied(3000)) { "Store timeout" }
            val kept = checkNotNull(store.transactions.value.last().responseBody)
            val n = minOf(cap, total)
            check(kept.totalBytes == total.toLong() && kept.truncated == (total > cap))
            check(kept.bytes.size == n && Arrays.equals(kept.bytes, 0, n, bytes, 0, n)) { "Wrong capture" }
        }
        return elapsed
    }
}
