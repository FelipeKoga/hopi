package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.logs.LogRedaction

/**
 * Masks credential fields at any depth and credentials embedded in text before the event reaches
 * the ring, bridge or summary log. [extraKeys] includes the app's configured headers and query
 * parameters. Session IDs stay visible unless configured explicitly.
 */
@HopiInternalApi
public class AnalyticsRedaction(
    extraKeys: Collection<String> = emptyList(),
    private val enabled: Boolean = true,
) {
    private val strings = LogRedaction(extraKeys)

    /** True for a key that names a credential: case, `_` and `-` do not count. */
    public fun isCredential(key: String): Boolean = enabled && strings.isCredential(key)

    /** A redacted copy of [map], including nested maps, lists and text. */
    public fun redact(map: Map<String, Any?>): Map<String, Any?> = if (enabled) Copy(false).map(map) else map

    /** Shared calls and destinations always mask credentials, even with unsafeDisableRedaction(). */
    internal fun redact(event: AnalyticsEvent, appEvent: Boolean): AnalyticsEvent {
        if (!enabled && !appEvent) return event
        val copy = Copy(event.partial)
        return AnalyticsEvent(
            seq = event.seq,
            timeMs = event.timeMs,
            provider = copy.text(event.provider),
            name = copy.text(event.name),
            params = copy.map(event.params),
            extras = copy.map(event.extras),
            partial = event.partial || copy.cut,
            approxBytes = event.approxBytes + 2L * copy.growth,
        )
    }

    /** Replacement markers can expand a bounded event. Charge that growth to the ring as well. */
    private inner class Copy(private val partial: Boolean) {
        private var chars = 0
        var growth = 0
        var cut = false

        fun text(value: String, hidden: Boolean = false): String {
            val safe = if (hidden) AnalyticsLimits.REDACTED else strings.redact(value, truncated = partial)
            val room = minOf(AnalyticsLimits.MAX_STRING_CHARS, AnalyticsLimits.MAX_EVENT_CHARS - chars)
            val kept = if (safe.length > room) {
                cut = true
                safe.take(room)
            } else safe
            chars += kept.length
            growth += (kept.length - value.length).coerceAtLeast(0)
            return kept
        }

        fun map(source: Map<*, *>): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>(source.size)
            for ((key, nested) in source) {
                if (key !is String) continue
                if (chars == AnalyticsLimits.MAX_EVENT_CHARS) {
                    cut = true
                    break
                }
                val name = text(key)
                out[name] = if (strings.isCredential(key)) text(nested as? String ?: "", hidden = true) else value(nested)
            }
            return out
        }

        private fun value(value: Any?): Any? = when (value) {
            is String -> text(value)
            is Map<*, *> -> map(value)
            is List<*> -> value.map { value(it) }
            else -> value
        }
    }
}
