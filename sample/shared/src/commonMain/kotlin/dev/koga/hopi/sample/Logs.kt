package dev.koga.hopi.sample

import dev.koga.hopi.logs.HopiLogLevel
import dev.koga.hopi.logs.HopiLogs
import kotlin.time.TimeSource
import kotlinx.coroutines.delay

private const val TAG = "SampleCheckout"

/**
 * Lines for the logs view (docs/design/logs-viewer.md): the platform's own output, which Hopi reads
 * by itself, then [HopiLogs.log], as a log writer would call it. The credentials are made up, and
 * Hopi shows them redacted.
 */
private fun logSamples(): String {
    println("Sample standard output: cart opened")
    HopiLogs.log(HopiLogLevel.VERBOSE, TAG, "recomposed the cart")
    HopiLogs.log(HopiLogLevel.DEBUG, TAG, "loading cart items=3")
    HopiLogs.log(HopiLogLevel.INFO, TAG, "checkout started {\"cart\":7,\"total\":19.9,\"currency\":\"BRL\"}")
    HopiLogs.log(HopiLogLevel.WARN, TAG, "retrying with token=sample-token-77aa after a slow reply")
    HopiLogs.log(HopiLogLevel.ERROR, TAG, "payment failed", IllegalStateException("card declined"))
    return if (HopiLogs.isActive) "Logged sample lines: see `hopi logs`." else "Logs are off in this build."
}

internal val logSamplesAction: PlatformAction = PlatformAction("Write log lines") { logSamples() }

/**
 * The cost of [HopiLogs.log] (docs/design/logs-viewer.md, "Cost"): Android `--es logsBench <n>`,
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
            HopiLogs.log(HopiLogLevel.DEBUG, "bench", message)
            done++
        }
        spent += mark.elapsedNow().inWholeNanoseconds
        delay(20)
    }
    delay(500)
    val cpuAfter = benchThreadCpuNs("hopi-logs")
    val cpu = if (cpuBefore < 0 || cpuAfter < 0) -1 else (cpuAfter - cpuBefore) / total
    val line = "{\"logsBench\":\"log\",\"n\":$total,\"active\":${HopiLogs.isActive},\"meanNs\":${spent / total},\"workerCpuNsPerLine\":$cpu}"
    sampleLog(line)
    return line
}
