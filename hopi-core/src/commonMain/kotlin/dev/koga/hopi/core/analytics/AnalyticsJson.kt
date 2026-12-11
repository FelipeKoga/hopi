package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.json.JsonWriter

/**
 * The analytics lines: the bridge's event object and status, and the realtime log line. Values are
 * written as the copy normalised them, and the redaction has run before any of these is written.
 */
@HopiInternalApi
public object AnalyticsJson {
    /** Room kept for a line's closing fields, after the entries that fit. */
    private const val TAIL_RESERVE: Int = 64

    /** A log line's provider and name are cut to this many chars, so the head always fits a budget. */
    private const val LOG_TEXT_CHARS: Int = 200

    /** Appends [value] as JSON. Strings are quoted, maps and lists nest, and a value of another type is shown by its name. */
    public fun appendValue(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> JsonWriter.appendQuoted(out, value)
            is Boolean -> out.append(if (value) "true" else "false")
            is Long -> out.append(value)
            is Int -> out.append(value)
            is Double -> if (value.isFinite()) out.append(value) else out.append("null")
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, nested) in value) {
                    if (!first) out.append(',')
                    JsonWriter.appendQuoted(out, key as? String ?: "?")
                    out.append(':')
                    appendValue(out, nested)
                    first = false
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    appendValue(out, item)
                    first = false
                }
                out.append(']')
            }
            else -> JsonWriter.appendQuoted(out, UNKNOWN_VALUE)
        }
    }

    /** One `events.list`, `events.tail` or `events.get` line: `{"type":"event",…}`. */
    public fun eventLine(event: AnalyticsEvent): String {
        val out = StringBuilder(256)
        out.append("{\"type\":\"event\",\"seq\":").append(event.seq)
        out.append(",\"time\":").append(event.timeMs)
        out.append(",\"provider\":")
        JsonWriter.appendQuoted(out, event.provider)
        out.append(",\"name\":")
        JsonWriter.appendQuoted(out, event.name)
        out.append(",\"params\":")
        appendValue(out, event.params)
        out.append(",\"extras\":")
        appendValue(out, event.extras)
        if (event.partial) out.append(",\"partial\":true")
        out.append('}')
        return out.toString()
    }

    /** The status line an `events.*` reply starts with: what the ring holds and what it lost. */
    public fun statusLine(held: Int, evicted: Long, dropped: Long, limit: Int): String =
        JsonWriter().beginObject()
            .field("type", "analytics")
            .field("held", held)
            .field("evicted", evicted)
            .field("dropped", dropped)
            .field("limit", limit)
            .endObject()
            .toString()

    /**
     * The realtime log line of [event] within [budget] UTF-8 bytes: `{"hopi":1,"analytics":"event",…}`.
     * Entries that do not fit are left out, from the end of each map, and the line says so with
     * `"cut":true`; the bridge has the whole event.
     */
    public fun logLine(event: AnalyticsEvent, budget: Int): String =
        // Most lines fit whole: write one and measure it once. Measuring entry by entry, which finds
        // where to cut, is only for a line that does not fit.
        writeLogLine(event, budget, measureEntries = false) ?: writeLogLine(event, budget, measureEntries = true)!!

    /** [logLine]; null when [measureEntries] is false and the entries do not all fit. */
    private fun writeLogLine(event: AnalyticsEvent, budget: Int, measureEntries: Boolean): String? {
        // Short enough that two of them fit the smallest budget even when every char is escaped.
        val textChars = minOf(LOG_TEXT_CHARS, budget / 16)
        val out = StringBuilder(minOf(budget, 512))
        out.append("{\"hopi\":1,\"analytics\":\"event\",\"seq\":").append(event.seq)
        out.append(",\"provider\":")
        val provider = event.provider.take(textChars)
        JsonWriter.appendQuoted(out, provider)
        out.append(",\"name\":")
        val name = event.name.take(textChars)
        JsonWriter.appendQuoted(out, name)
        var cut = provider.length < event.provider.length || name.length < event.name.length
        val limit = budget - TAIL_RESERVE
        val line = Line(out, limit, measureEntries)
        out.append(",\"params\":{")
        cut = line.appendWithin(event.params, textChars) || cut
        out.append('}')
        out.append(",\"extras\":{")
        cut = line.appendWithin(event.extras, textChars) || cut
        if (!measureEntries && !fits(out, limit)) return null
        out.append('}')
        if (event.partial) out.append(",\"partial\":true")
        if (cut) out.append(",\"cut\":true")
        out.append('}')
        return out.toString()
    }

    /**
     * Whether [out] takes at most [limit] UTF-8 bytes. Encoded in one call, not counted char by char:
     * in a debuggable app each StringBuilder call of such a loop is interpreted, and it was over half
     * of Hopi's CPU per event.
     */
    private fun fits(out: StringBuilder, limit: Int): Boolean =
        out.length <= limit && (out.length * 3 <= limit || out.toString().encodeToByteArray().size <= limit)

    /**
     * A line being written. With [measureEntries] its UTF-8 size is counted as it grows and an entry
     * over the limit is left out; without, writing stops once the chars alone exceed the limit.
     */
    private class Line(private val out: StringBuilder, private val limit: Int, private val measureEntries: Boolean) {
        private var counted = 0
        private var bytes = 0

        /** Writes `"key":value` pairs while the line stays within the limit; true when one was left out or cut. */
        fun appendWithin(map: Map<String, Any?>, keyChars: Int): Boolean {
            var first = true
            var cut = false
            for ((key, value) in map) {
                if (measureEntries) count()
                val mark = out.length
                val markBytes = bytes
                if (!first) out.append(',')
                val shownKey = key.take(keyChars)
                if (shownKey.length < key.length) cut = true
                JsonWriter.appendQuoted(out, shownKey)
                out.append(':')
                appendValue(out, value)
                first = false
                if (!measureEntries) {
                    if (out.length > limit) return true
                    continue
                }
                count()
                if (bytes > limit) {
                    out.setLength(mark)
                    counted = mark
                    bytes = markBytes
                    return true
                }
            }
            return cut
        }

        private fun count() {
            bytes += out.substring(counted).encodeToByteArray().size
            counted = out.length
        }
    }

    private const val UNKNOWN_VALUE: String = "<unsupported value>"
}
