package dev.koga.hopi.core.logs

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
 * Where log lines enter Hopi (docs/design/logs-viewer.md, "Pipeline").
 *
 * [offer] is for the app's threads: one lock, one bounds check, no wait; when the queue is full the
 * line is dropped and counted. A worker thread redacts and stores what was queued, and parks with
 * no timer while there is nothing.
 *
 * [ingest] is for Hopi's own reader threads (logcat, a standard stream's pipe): it redacts and
 * stores on that thread, so a burst waits in the platform's buffer instead of being dropped here.
 */
@OptIn(ExperimentalAtomicApi::class)
@HopiInternalApi
public class LogPipeline(
    public val store: LogStore,
    private val summaryLog: Boolean,
    private val redaction: LogRedaction = LogRedaction(),
) {
    private val lock = PerfLock()
    private val queue = ArrayDeque<LogEntry>()
    private var queuedBytes = 0L
    private val droppedCount = AtomicLong(0)
    private val wake = WakeSignal()
    private val started = AtomicBoolean(false)

    /** Lines dropped because the queue was full, since the session started. */
    public val dropped: Long get() = droppedCount.load()

    /** Starts the worker thread once; later calls do nothing. */
    public fun start() {
        if (!started.compareAndSet(expectedValue = false, newValue = true)) return
        startBackgroundThread(THREAD_NAME) {
            while (true) {
                wake.await()
                drain()
            }
        }
    }

    /** Runs [read], a platform source's blocking loop, on a Hopi thread of its own. */
    public fun startSource(name: String, read: () -> Unit) {
        startBackgroundThread(name) {
            try {
                read()
            } catch (e: Throwable) {
                notice("reading $name stopped: " + (e::class.simpleName ?: "error"))
            }
        }
    }

    /** One `HopiLogs` notice line where the platform's log shows it; [text] is Hopi's own, with no quotes. */
    public fun notice(text: String) {
        emitLogsLine(HopiNotice.PREFIX + text + "\"}")
    }

    /** Queues [entry] for Hopi's thread, or counts it dropped. Never waits, never throws. */
    public fun offer(entry: LogEntry): Boolean {
        val queued = lock.locked {
            if (queue.size >= LogLimits.QUEUE_ITEMS || queuedBytes + entry.approxBytes > LogLimits.QUEUE_BYTES) {
                false
            } else {
                queue.addLast(entry)
                queuedBytes += entry.approxBytes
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

    /** Redacts and stores [entry] on the calling thread, one of Hopi's. */
    public fun ingest(entry: LogEntry) {
        try {
            val tag = redaction.redact(entry.tag, truncated = entry.tag.length == LogLimits.MAX_TAG_CHARS)
            val message = redaction.redact(entry.message, entry.truncated)
            // A marker can be longer than the credential it replaces.
            val stored = store.add(
                entry.copy(
                    tag = tag.take(LogLimits.MAX_TAG_CHARS),
                    message = message.take(LogLimits.MAX_MESSAGE_CHARS),
                    truncated = entry.truncated || message.length > LogLimits.MAX_MESSAGE_CHARS,
                ),
            )
            // The other sources' lines are in the platform's log already; only the app's calls are not.
            if (summaryLog && stored.source == LogSource.APP) emitLogsLine(LogJson.logLine(stored, logsLineBudget))
        } catch (e: Throwable) {
            // The reader must outlive a bad line: one notice, never a crash in the app.
            notice((e::class.simpleName ?: "error") + " while storing a line")
        }
    }

    private fun drain() {
        while (true) {
            val entry = lock.locked {
                val next = queue.removeFirstOrNull()
                if (next != null) queuedBytes -= next.approxBytes
                next
            } ?: return
            ingest(entry)
        }
    }

    private object HopiNotice {
        const val PREFIX = "{\"hopi\":1,\"notice\":\"logs: "
    }

    private companion object {
        const val THREAD_NAME = "hopi-logs"
    }
}

/** The pipeline the logs tool registered, read by the bridge and by the runtime `HopiLogs` calls. */
@HopiInternalApi
public object LogsHook {
    private val registered = AtomicReference<LogPipeline?>(null)

    /** The pipeline in force, or null when no logs tool started in this process. */
    public val pipeline: LogPipeline? get() = registered.load()

    /** Registers [pipeline] unless one is; true when it did. */
    public fun register(pipeline: LogPipeline): Boolean = registered.compareAndSet(null, pipeline)

    /** Tests only. */
    public fun resetForTests() {
        registered.store(null)
    }
}
