package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.perf.PerfLock
import dev.koga.hopi.logs.HopiLogLevel

/** Which entries a reader wants: [minLevel] and above, and with [tag] that exact tag. */
@HopiInternalApi
public class LogFilter(public val minLevel: HopiLogLevel? = null, public val tag: String? = null) {
    public fun matches(entry: LogEntry): Boolean =
        (minLevel == null || entry.level >= minLevel) && (tag == null || entry.tag == tag)
}

/**
 * The log entries the session holds: a ring of at most [maxEntries] entries and [maxBytes] of
 * their approximate size, the oldest evicted first. Sequence numbers start at 1 and never repeat
 * in a session. Memory only.
 *
 * A live reader does not get entries pushed to it: [subscribe] only tells it that there is more,
 * and it pulls with [since], so a slow reader costs no memory.
 */
@HopiInternalApi
public class LogStore(
    public val maxEntries: Int = LogLimits.RING_ENTRIES,
    public val maxBytes: Long = LogLimits.RING_BYTES,
) {
    private val lock = PerfLock()
    private val held = ArrayDeque<LogEntry>()
    private var heldBytes = 0L
    private var nextSeq = 1L
    private var evicted = 0L
    private val listeners = ArrayList<Listener>()

    /** Called after an entry was stored, on the storing thread: it must not block. */
    public fun interface Listener {
        public fun onEntry()
    }

    /** Removes a listener from [subscribe]. */
    public fun interface Subscription {
        public fun cancel()
    }

    /** Keeps [entry] with the next sequence number, evicting the oldest while the caps are exceeded, and returns it. */
    public fun add(entry: LogEntry): LogEntry {
        var stored = entry
        var toNotify: List<Listener> = emptyList()
        lock.locked {
            stored = entry.copy(seq = nextSeq++)
            held.addLast(stored)
            heldBytes += stored.approxBytes
            while (held.size > maxEntries || heldBytes > maxBytes) {
                heldBytes -= held.removeFirst().approxBytes
                evicted++
            }
            if (listeners.isNotEmpty()) toNotify = ArrayList(listeners)
        }
        for (listener in toNotify) listener.onEntry()
        return stored
    }

    public fun subscribe(listener: Listener): Subscription {
        lock.locked { listeners.add(listener) }
        return Subscription { lock.locked { listeners.remove(listener) } }
    }

    /** What [since] read: the matching [entries], and the seq to pass next time. */
    public class Page(
        public val entries: List<LogEntry>,
        /** The last seq looked at, matching or not. */
        public val next: Long,
        /** Entries after the asked seq that are no longer held (evicted or cleared). */
        public val skipped: Long,
    )

    /** Up to [limit] entries matching [filter] with a sequence number above [since], oldest first. */
    public fun since(since: Long, limit: Int, filter: LogFilter = LogFilter()): Page = lock.locked {
        val out = ArrayList<LogEntry>()
        val first = held.firstOrNull()?.seq ?: nextSeq
        val skipped = maxOf(0L, first - since - 1)
        // Seqs in the ring are contiguous, so the first one wanted is found by its offset.
        var index = maxOf(0L, since + 1 - first).coerceAtMost(held.size.toLong()).toInt()
        var next = maxOf(since, first - 1)
        while (index < held.size && out.size < limit) {
            val entry = held[index++]
            next = entry.seq
            if (filter.matches(entry)) out.add(entry)
        }
        Page(out, next, skipped)
    }

    /** The entry with sequence number [seq], or null when it was evicted, cleared or never stored. */
    public fun get(seq: Long): LogEntry? = lock.locked {
        val first = held.firstOrNull()?.seq ?: return@locked null
        if (seq < first || seq - first >= held.size) null else held[(seq - first).toInt()]
    }

    /** Drops every held entry and returns how many; the sequence numbers go on. */
    public fun clear(): Int = lock.locked {
        val removed = held.size
        held.clear()
        heldBytes = 0
        removed
    }

    public val size: Int get() = lock.locked { held.size }

    /** Entries the caps evicted since the session started. */
    public val evictedCount: Long get() = lock.locked { evicted }

    /** The newest sequence number given, 0 before the first. */
    public val lastSeq: Long get() = lock.locked { nextSeq - 1 }
}
