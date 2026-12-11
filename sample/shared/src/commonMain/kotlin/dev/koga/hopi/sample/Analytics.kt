package dev.koga.hopi.sample

import dev.koga.hopi.analytics.HopiAnalytics
import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The sample's own analytics wrapper (docs/design/analytics-debugger.md): where an app would call its
 * providers' SDKs, it also calls [HopiAnalytics.track]. The sample sends nothing to any provider.
 */
internal object SampleAnalytics {
    private val sessionId = "sample-${Random.nextInt(100_000, 999_999)}"

    private val extras: Map<String, Any?> get() = mapOf("session_id" to sessionId)

    fun screen(name: String) {
        HopiAnalytics.track("amplitude", "screen_view", mapOf("screen" to name), extras)
    }

    fun itemCreated(id: Long, title: String, price: Double) {
        HopiAnalytics.track("mixpanel", "item_created", mapOf("id" to id, "title" to title, "price" to price), extras)
    }

    /** One event per provider, with every kind of value and a credential that Hopi shows redacted. */
    fun samples(): String {
        screen("diagnostics")
        HopiAnalytics.track(
            "ga4",
            "purchase",
            mapOf(
                "value" to 19.9,
                "currency" to "BRL",
                "first_purchase" to true,
                "coupon" to null,
                "items" to listOf(mapOf("sku" to "A-1", "quantity" to 2), mapOf("sku" to "B-7", "quantity" to 1)),
            ),
            extras + ("api_key" to "sample-secret-91ac"),
        )
        return if (HopiAnalytics.isActive) "Tracked 2 events: see `hopi events`." else "Analytics is off in this build."
    }
}

internal val analyticsSamplesAction: PlatformAction = PlatformAction("Track analytics events") { SampleAnalytics.samples() }

/** The CPU time in nanoseconds of this process's thread named [name], -1 where it cannot be read. */
internal expect fun benchThreadCpuNs(name: String): Long

/**
 * The cost of one `track` call (docs/design/analytics-debugger.md, "Budget to measure"): Android
 * `--es analyticsBench <spec>`, iOS `-analyticsBench <spec>`, e.g. `n=10000;rounds=1`. Per round and
 * case, `n` calls on the main thread, each timed, after `warmup` uncounted ones, in batches small
 * enough for Hopi's queue, with a pause between batches. One `{"analyticsBench":…}` line each:
 * `active` says whether a runtime records (compare with a build without one), `workerCpuNsPerEvent`
 * is the CPU time of Hopi's analytics thread over the calls, divided by them (-1 when not read).
 */
public suspend fun runAnalyticsBench(spec: String): String {
    val fields = spec.split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
    val count = fields["n"]?.toIntOrNull()?.coerceIn(100, 1_000_000) ?: 10_000
    val warmup = fields["warmup"]?.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 2_000
    val rounds = fields["rounds"]?.toIntOrNull()?.coerceIn(1, 50) ?: 1
    val pauseMs = fields["pauseMs"]?.toLongOrNull()?.coerceIn(0, 1_000) ?: 50L
    val cases = listOf(
        "short10" to (0 until 10).associate { "param_$it" to "value_$it" },
        "long25" to (0 until 25).associate { "param_$it" to "x".repeat(100) },
    )
    delay(3_000)
    val lines = ArrayList<String>()
    repeat(rounds) { round ->
        for ((case, params) in cases) {
            timeTracks(params, warmup, pauseMs)
            delay(500)
            val cpuBefore = benchThreadCpuNs(WORKER_THREAD)
            val nanos = timeTracks(params, count, pauseMs)
            delay(500)
            val cpuAfter = benchThreadCpuNs(WORKER_THREAD)
            val cpu = if (cpuBefore < 0 || cpuAfter < 0) -1 else (cpuAfter - cpuBefore) / count
            nanos.sort()
            val line = "{\"analyticsBench\":\"track\",\"case\":\"$case\",\"round\":${round + 1},\"n\":$count," +
                "\"active\":${HopiAnalytics.isActive},\"medianNs\":${nanos[count / 2]},\"p90Ns\":${nanos[count * 9 / 10]}," +
                "\"p99Ns\":${nanos[count * 99 / 100]},\"workerCpuNsPerEvent\":$cpu}"
            sampleLog(line)
            lines += line
        }
    }
    val done = "{\"analyticsBench\":\"done\"}"
    sampleLog(done)
    lines += done
    return lines.joinToString("\n")
}

/** Times [count] calls with [params], in batches of [BATCH] on the main thread. */
private suspend fun timeTracks(params: Map<String, Any?>, count: Int, pauseMs: Long): LongArray {
    val nanos = LongArray(count)
    var done = 0
    while (done < count) {
        withContext(Dispatchers.Main) {
            val end = minOf(done + BATCH, count)
            while (done < end) {
                val mark = TimeSource.Monotonic.markNow()
                HopiAnalytics.track("bench", "bench_event", params)
                nanos[done++] = mark.elapsedNow().inWholeNanoseconds
            }
        }
        delay(pauseMs)
    }
    return nanos
}

private const val BATCH = 100
private const val WORKER_THREAD = "hopi-analytics"
