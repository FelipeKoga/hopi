package dev.koga.hopi.sample

import kotlin.time.TimeSource
import kotlinx.coroutines.delay

internal val logSamplesAction: PlatformAction = PlatformAction("Write log lines") {
    println("Sample standard output: cart opened")
    inspector?.logSamples()
    if (inspector?.logsActive == true) "Logged sample lines: see `hopi logs`." else "Logs are off in this build."
}

/**
 * The cost of a log call (docs/design/logs-viewer.md, "Cost"): Android `--es logsBench <n>`,
 * iOS `-logsBench <n>`. [count] calls in batches small enough for Hopi's queue, with a pause
 * between batches, then one `{"logsBench":…}` line with the mean time of a call and the CPU time of
 * Hopi's logs thread per line (-1 when not read).
 */
public suspend fun runLogsBench(count: Int): String {
    delay(3_000)
    val total = count.coerceIn(100, 1_000_000)
    val message = "x".repeat(120)
    val cpuBefore = benchThreadCpuNs("hopi-logs")
    var spent = 0L
    var done = 0
    while (done < total) {
        val end = minOf(done + 100, total)
        val mark = TimeSource.Monotonic.markNow()
        while (done < end) {
            inspector?.logBenchmarkLine(message)
            done++
        }
        spent += mark.elapsedNow().inWholeNanoseconds
        delay(20)
    }
    delay(500)
    val cpuAfter = benchThreadCpuNs("hopi-logs")
    val cpu = if (cpuBefore < 0 || cpuAfter < 0) -1 else (cpuAfter - cpuBefore) / total
    val line = "{\"logsBench\":\"log\",\"n\":$total,\"active\":${inspector?.logsActive == true},\"meanNs\":${spent / total},\"workerCpuNsPerLine\":$cpu}"
    sampleLog(line)
    return line
}
