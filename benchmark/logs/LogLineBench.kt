@file:OptIn(dev.koga.hopi.api.HopiInternalApi::class)

package dev.koga.hopi.core.logs

import com.sun.management.ThreadMXBean
import dev.koga.hopi.logs.HopiLogLevel
import java.lang.management.ManagementFactory

private const val WARMUP = 5
private const val RUNS = 9

@Volatile
private var line = ""

/** Run on JDK 17 against either core jar. Only the APP summary formatting is timed. */
fun main() {
    val threads = ManagementFactory.getPlatformMXBean(ThreadMXBean::class.java)
    check(threads.isThreadAllocatedMemoryEnabled)
    val messages = listOf(
        "short" to "retrying",
        "ascii" to "x".repeat(5000),
        "cjk" to "日".repeat(5000),
        "escaped" to "\n".repeat(5000),
    )
    println("case,budget,median_ns_per_line,median_allocated_bytes_per_line,output_bytes")
    for ((name, message) in messages) {
        val entry = LogEntry.bounded(0, HopiLogLevel.INFO, "t", message, LogSource.APP)
        val batch = if (name == "short") 20_000 else 500
        for (budget in listOf(1000, 3999)) {
            val times = LongArray(RUNS)
            val allocations = LongArray(RUNS)
            for (i in -WARMUP until RUNS) {
                val before = threads.currentThreadAllocatedBytes
                val start = System.nanoTime()
                repeat(batch) { line = LogJson.logLine(entry, budget) }
                val elapsed = System.nanoTime() - start
                val bytes = threads.currentThreadAllocatedBytes - before
                if (i >= 0) {
                    times[i] = elapsed / batch
                    allocations[i] = bytes / batch
                }
            }
            val size = line.encodeToByteArray().size
            check(size <= budget)
            check(line.endsWith(",\"cut\":true}") == (name != "short"))
            println("$name,$budget,${times.sorted()[RUNS / 2]},${allocations.sorted()[RUNS / 2]},$size")
        }
    }
}
