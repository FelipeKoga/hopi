package dev.koga.hopi.analytics.internal

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsLimits

/**
 * Copies one `track` call's values on the caller's thread, under the caller bounds of
 * docs/design/analytics-debugger.md ("Cost"): 256 entries per map, 4,096 characters per string
 * (keys included), 512 values per event, 8 levels of nesting, 64 KiB of text per event. Whatever a
 * bound cuts marks the event partial. After the copy the caller may reuse its maps. Values come out
 * as String, Long, Double, Boolean, null, Map and List; a number of another type is widened, and
 * anything else is shown as its type name in angle brackets (`<Uri>`).
 */
@HopiInternalApi
public object AnalyticsCopy {
    public fun event(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>, timeMs: Long): AnalyticsEvent {
        val budget = Budget(params as? SdkParams)
        val copiedProvider = budget.text(provider)
        val copiedName = budget.text(name)
        val copiedParams = budget.map(params, 0)
        val copiedExtras = budget.map(extras, 0)
        return AnalyticsEvent(
            seq = 0,
            timeMs = timeMs,
            provider = copiedProvider,
            name = copiedName,
            params = copiedParams,
            extras = copiedExtras,
            partial = budget.partial,
            approxBytes = APPROX_OVERHEAD_BYTES + budget.chars * 2 + budget.values * VALUE_OVERHEAD_BYTES,
        )
    }

    private const val APPROX_OVERHEAD_BYTES = 64L
    private const val VALUE_OVERHEAD_BYTES = 16L

    /** Marks a value a bound removed, so its entry is left out of the copy. */
    private object Cut

    /** The bounds one event spends: its values, its characters, and whether any bound cut something. */
    private class Budget(private val sdk: SdkParams?) {
        var values = 0
        var chars = 0
        var partial = false

        fun text(s: String): String {
            var kept = s
            if (kept.length > AnalyticsLimits.MAX_STRING_CHARS) {
                partial = true
                kept = kept.substring(0, AnalyticsLimits.MAX_STRING_CHARS)
            }
            val room = AnalyticsLimits.MAX_EVENT_CHARS - chars
            if (kept.length > room) {
                partial = true
                kept = kept.substring(0, room.coerceAtLeast(0))
            }
            chars += kept.length
            return kept
        }

        /** Spends one value; false, marking the event partial, once the event has spent them all. */
        fun take(): Boolean {
            if (values >= AnalyticsLimits.MAX_NESTED_VALUES) {
                partial = true
                return false
            }
            values++
            return true
        }

        fun map(source: Map<*, *>, depth: Int): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            var entries = 0
            for ((key, value) in source) {
                if (entries >= AnalyticsLimits.MAX_ENTRIES) {
                    partial = true
                    break
                }
                // With the text spent, every later key would be cut to "" and overwrite the one before.
                if (chars >= AnalyticsLimits.MAX_EVENT_CHARS) {
                    partial = true
                    break
                }
                if (!take()) break
                entries++
                // The key first: at the cap the value is what gets cut, not its name.
                val name = text(key.toString())
                val copied = value(value, depth + 1)
                if (copied === Cut) continue
                out[name] = copied
            }
            return out
        }

        private fun list(source: Iterable<*>, depth: Int): List<Any?> {
            val out = ArrayList<Any?>()
            var entries = 0
            for (item in source) {
                if (entries >= AnalyticsLimits.MAX_ENTRIES) {
                    partial = true
                    break
                }
                if (!take()) break
                entries++
                val copied = value(item, depth + 1)
                if (copied !== Cut) out.add(copied)
            }
            return out
        }

        private fun value(value: Any?, depth: Int): Any? = when (value) {
            null -> null
            is String -> text(value)
            is Boolean -> value
            is Long -> value
            is Int -> value.toLong()
            is Short -> value.toLong()
            is Byte -> value.toLong()
            is Double -> value
            // Through its text: 0.1f stays 0.1, not 0.10000000149.
            is Float -> value.toString().toDouble()
            is Map<*, *> -> if (depth >= AnalyticsLimits.MAX_DEPTH) cut() else map(value, depth)
            is Iterable<*> -> if (depth >= AnalyticsLimits.MAX_DEPTH) cut() else list(value, depth)
            is Array<*> -> if (depth >= AnalyticsLimits.MAX_DEPTH) cut() else list(value.asList(), depth)
            else -> other(value, depth)
        }

        /** A platform's own value (iOS: what a Swift caller passes), else the type's name. */
        private fun other(value: Any, depth: Int): Any? {
            val plain = if (sdk == null) plainPlatformValue(value) else sdk.plainValue(value)
            return if (plain === value) text("<" + (value::class.simpleName ?: "object") + ">") else value(plain, depth)
        }

        private fun cut(): Any {
            partial = true
            return Cut
        }
    }
}
