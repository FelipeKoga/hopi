package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.redact.Redactor

/**
 * The bounds of the analytics debugger (docs/design/analytics-debugger.md, "Cost"). The caller's
 * copy applies the per-event bounds on its own thread; the queue and the ring apply the rest.
 */
@HopiInternalApi
public object AnalyticsLimits {
    /** Entries kept per map (params, extras, and each nested map). */
    public const val MAX_ENTRIES: Int = 256

    /** Characters kept per string, keys included. */
    public const val MAX_STRING_CHARS: Int = 4096

    /** Values kept in one event, nested ones included. */
    public const val MAX_NESTED_VALUES: Int = 512

    /** How deep a map or list may nest; deeper values are cut. */
    public const val MAX_DEPTH: Int = 8

    /** Characters of text kept in one event, all strings and keys together. */
    public const val MAX_EVENT_CHARS: Int = 64 * 1024

    /** Events waiting for Hopi's thread: 256 items, or [QUEUE_BYTES], whichever comes first. */
    public const val QUEUE_ITEMS: Int = 256
    public const val QUEUE_BYTES: Long = 2L * 1024 * 1024

    /** Events the ring keeps: 1,000, or [RING_BYTES] of their approximate size, oldest evicted first. */
    public const val RING_EVENTS: Int = 1000
    public const val RING_BYTES: Long = 2L * 1024 * 1024

    /** Events a bridge `events.list` returns at most, and the default `limit`. */
    public const val DEFAULT_LIMIT: Int = 100
    public const val MAX_LIMIT: Int = 10_000

    /** The marker a credential's value shows as: the one HTTP records use. */
    public const val REDACTED: String = Redactor.REDACTED
}

/**
 * One `track` call as Hopi holds it: its provider and name as given, its parameters and extras
 * as copied (values normalised to String, Long, Double, Boolean, null, Map and List; anything else
 * shown by its type name), [partial] when a bound cut something, and [approxBytes] for the queue's
 * and the ring's caps. [seq] is 0 until the store keeps the event.
 */
@HopiInternalApi
public class AnalyticsEvent(
    public val seq: Long,
    public val timeMs: Long,
    public val provider: String,
    public val name: String,
    public val params: Map<String, Any?>,
    public val extras: Map<String, Any?>,
    public val partial: Boolean,
    public val approxBytes: Long,
) {
    /** The same event with the sequence number the store gave it. */
    public fun withSeq(seq: Long): AnalyticsEvent =
        AnalyticsEvent(seq, timeMs, provider, name, params, extras, partial, approxBytes)
}
