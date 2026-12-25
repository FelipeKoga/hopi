package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.concurrent.WakeSignal
import dev.koga.hopi.core.concurrent.startBackgroundThread
import dev.koga.hopi.core.perf.PerfLock
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * The queue between the app's `track` calls and Hopi's thread (docs/design/analytics-debugger.md,
 * "Cost"). [offer] runs on the caller's thread: one lock, one bounds check, no wait. When the queue
 * holds [AnalyticsLimits.QUEUE_ITEMS] events, or [AnalyticsLimits.QUEUE_BYTES] of them, the new one is
 * dropped and counted, never blocked on. The worker thread redacts each event, stores it in [store]
 * and writes its log line when [summaryLog] is on, unless it was offered as not logged; it parks with
 * no timer while the queue is empty.
 */
@OptIn(ExperimentalAtomicApi::class)
@HopiInternalApi
public class AnalyticsPipeline(
    public val store: AnalyticsStore,
    private val summaryLog: Boolean,
    private val redaction: AnalyticsRedaction = AnalyticsRedaction(),
) {
    private val lock = PerfLock()
    private val queue = ArrayDeque<Queued>()
    private var queuedBytes = 0L
    private val droppedCount = AtomicLong(0)
    private val wake = WakeSignal()
    private val started = AtomicBoolean(false)

    /** Events dropped because the queue was full, since the session started. */
    public val dropped: Long get() = droppedCount.load()

    /** Counts an event that was lost before it could be queued. */
    public fun countDropped() {
        droppedCount.incrementAndFetch()
    }

    /** Starts the worker thread once; later calls do nothing. */
    public fun start() {
        if (!started.compareAndSet(expectedValue = false, newValue = true)) return
        startBackgroundThread(THREAD_NAME) { loop() }
    }

    /** Queues [event] for Hopi's thread, or counts it dropped when the queue is full. Never waits, never throws. */
    public fun offer(event: AnalyticsEvent): Boolean = offer(event, logged = true)

    /** [offer]; with [logged] false the event never gets a log line, whatever [summaryLog] says. */
    public fun offer(event: AnalyticsEvent, logged: Boolean): Boolean {
        val queued = lock.locked {
            if (queue.size >= AnalyticsLimits.QUEUE_ITEMS || queuedBytes + event.approxBytes > AnalyticsLimits.QUEUE_BYTES) {
                false
            } else {
                queue.addLast(Queued(event, logged))
                queuedBytes += event.approxBytes
                true
            }
        }
        if (!queued) {
            droppedCount.incrementAndFetch()
            return false
        }
        wake.mark()
        return true
    }

    private fun loop() {
        while (true) {
            wake.await()
            drain()
        }
    }

    private fun drain() {
        while (true) {
            val queued = lock.locked {
                val next = queue.removeFirstOrNull()
                if (next != null) queuedBytes -= next.event.approxBytes
                next
            } ?: return
            process(queued.event, queued.logged)
        }
    }

    private fun process(event: AnalyticsEvent, logged: Boolean) {
        try {
            val redacted = AnalyticsEvent(
                seq = event.seq,
                timeMs = event.timeMs,
                provider = event.provider,
                name = event.name,
                params = redaction.redact(event.params),
                extras = redaction.redact(event.extras),
                partial = event.partial,
                approxBytes = event.approxBytes,
            )
            val stored = store.add(redacted)
            if (summaryLog && logged) emitAnalyticsLogLine(AnalyticsJson.logLine(stored, analyticsLineBudget))
        } catch (e: Throwable) {
            // The worker must outlive a bad event: one notice line, never a crash in the app.
            emitAnalyticsLogLine(NOTICE_PREFIX + (e::class.simpleName ?: "error") + " while storing an event")
        }
    }

    private class Queued(val event: AnalyticsEvent, val logged: Boolean)

    private companion object {
        const val THREAD_NAME = "hopi-analytics"
        const val NOTICE_PREFIX = "{\"hopi\":1,\"notice\":\"analytics: "
    }
}

/** The pipeline the analytics tool registered, read by the bridge and by the runtime that `track` calls. */
@HopiInternalApi
public object AnalyticsHook {
    private val registered = AtomicReference<AnalyticsPipeline?>(null)

    /** The pipeline in force, or null when no analytics tool started in this process. */
    public val pipeline: AnalyticsPipeline? get() = registered.load()

    /** Registers [pipeline] unless one is; true when it did. */
    public fun register(pipeline: AnalyticsPipeline): Boolean = registered.compareAndSet(null, pipeline)

    /** Tests only. */
    public fun resetForTests() {
        registered.store(null)
    }
}
