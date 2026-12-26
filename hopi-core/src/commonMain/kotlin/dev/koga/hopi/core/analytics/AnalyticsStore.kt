package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.perf.PerfLock

/**
 * The analytics events the session holds: a ring of at most [maxEvents] events and [maxBytes] of
 * their approximate size, the oldest evicted first. Sequence numbers start at 1 and never repeat
 * in a session, so a client asks for the events after one it has seen. Memory only.
 *
 * Live listeners ([subscribe]) are called on the thread that stores the event, after the lock is
 * released, so one must not block.
 */
@HopiInternalApi
public class AnalyticsStore(
    public val maxEvents: Int = AnalyticsLimits.RING_EVENTS,
    public val maxBytes: Long = AnalyticsLimits.RING_BYTES,
) {
    private val lock = PerfLock()
    private val held = ArrayDeque<AnalyticsEvent>()
    private var heldBytes = 0L
    private var nextSeq = 1L
    private var evicted = 0L
    private val listeners = ArrayList<Listener>()

    /** Active subscriptions (tests). */
    internal val listenerCount: Int get() = lock.locked { listeners.size }

    /** Called with each stored event, live. */
    public fun interface Listener {
        public fun onEvent(event: AnalyticsEvent)
    }

    /** Removes a listener from [subscribe]. */
    public fun interface Subscription {
        public fun cancel()
    }

    /** Keeps [event] with the next sequence number, evicting the oldest while the caps are exceeded, and returns it. */
    public fun add(event: AnalyticsEvent): AnalyticsEvent {
        var stored: AnalyticsEvent? = null
        var toNotify: List<Listener> = emptyList()
        lock.locked {
            val kept = event.withSeq(nextSeq++)
            held.addLast(kept)
            heldBytes += kept.approxBytes
            while (held.size > maxEvents || heldBytes > maxBytes) {
                val old = held.removeFirst()
                heldBytes -= old.approxBytes
                evicted++
            }
            stored = kept
            if (listeners.isNotEmpty()) toNotify = ArrayList(listeners)
        }
        val kept = stored ?: event
        for (listener in toNotify) listener.onEvent(kept)
        return kept
    }

    /**
     * Registers [listener] for each event stored from now on. A reader that needs a backlog too
     * subscribes first and then calls [since], skipping the live events it already sent.
     */
    public fun subscribe(listener: Listener): Subscription {
        lock.locked { listeners.add(listener) }
        return Subscription { lock.locked { listeners.remove(listener) } }
    }

    /** Up to [limit] events with a sequence number above [since], oldest first, matching [provider] and [name] when given. */
    public fun since(since: Long, limit: Int, provider: String?, name: String?): List<AnalyticsEvent> = lock.locked {
        val out = ArrayList<AnalyticsEvent>()
        for (event in held) {
            if (out.size >= limit) break
            if (event.seq <= since) continue
            if (provider != null && event.provider != provider) continue
            if (name != null && event.name != name) continue
            out.add(event)
        }
        out
    }

    /** The event with sequence number [seq], or null when it was evicted, cleared or never stored. */
    public fun get(seq: Long): AnalyticsEvent? = lock.locked {
        var low = 0
        var high = held.size - 1
        var found: AnalyticsEvent? = null
        while (low <= high) {
            val mid = (low + high) ushr 1
            val event = held[mid]
            when {
                event.seq < seq -> low = mid + 1
                event.seq > seq -> high = mid - 1
                else -> {
                    found = event
                    break
                }
            }
        }
        found
    }

    /** Drops every held event and returns how many; the sequence numbers go on. */
    public fun clear(): Int = lock.locked {
        val removed = held.size
        held.clear()
        heldBytes = 0
        removed
    }

    /** Events held now. */
    public val size: Int get() = lock.locked { held.size }

    /** Events the caps evicted since the session started. */
    public val evictedCount: Long get() = lock.locked { evicted }
}
