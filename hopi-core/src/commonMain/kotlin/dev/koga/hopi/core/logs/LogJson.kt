package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.json.JsonWriter
import dev.koga.hopi.core.json.TransactionJson

/** The log lines: the bridge's entry object, status and gap, and the platform log line of an app entry. */
@HopiInternalApi
public object LogJson {
    /** One `logs.list`, `logs.tail` or `logs.get` line: `{"type":"log",…}`. */
    public fun entryLine(entry: LogEntry): String {
        val out = StringBuilder(entry.message.length + 160)
        out.append("{\"type\":\"log\",\"seq\":").append(entry.seq)
        out.append(",\"time\":").append(entry.timeMs)
        out.append(",\"level\":\"").append(entry.level.wire)
        out.append("\",\"tag\":")
        JsonWriter.appendQuoted(out, entry.tag)
        out.append(",\"message\":")
        JsonWriter.appendQuoted(out, entry.message)
        out.append(",\"source\":\"").append(entry.source.wire).append('"')
        if (entry.tid != null) out.append(",\"tid\":").append(entry.tid)
        if (entry.truncated) out.append(",\"truncated\":true")
        out.append('}')
        return out.toString()
    }

    /** The status line a `logs.list` reply starts with: what the ring holds and what it lost. */
    public fun statusLine(held: Int, evicted: Long, dropped: Long, limit: Int): String =
        JsonWriter().beginObject()
            .field("type", "logs")
            .field("held", held)
            .field("evicted", evicted)
            .field("dropped", dropped)
            .field("limit", limit)
            .endObject()
            .toString()

    /** `logs.tail`: [count] entries left the ring before this client read them. */
    public fun gapLine(count: Long): String =
        JsonWriter().beginObject().field("type", "gap").field("skipped", count).endObject().toString()

    /** `{"hopi":1,"log":"entry",…}` within [budget] UTF-8 bytes, the message cut (and `"cut":true`) to fit. */
    public fun logLine(entry: LogEntry, budget: Int): String {
        val message = entry.message
        val out = StringBuilder(minOf(message.length, budget) + 128)
        out.append("{\"hopi\":1,\"log\":\"entry\",\"seq\":").append(entry.seq)
        out.append(",\"level\":\"").append(entry.level.wire)
        out.append("\",\"tag\":\"")
        val tag = entry.tag
        var tagEnd = minOf(tag.length, LINE_TAG_CHARS)
        if (tagEnd < tag.length && JsonWriter.codePointChars(tag, tagEnd - 1) == 2) tagEnd--
        JsonWriter.appendEscaped(out, tag, 0, tagEnd)
        out.append("\",\"message\":\"")

        val available = budget - 2 // Closing quote and brace.
        // Skip measuring short lines. Each char already written costs at most three bytes,
        // each message char at most six after escaping.
        val end = if (message.length <= (available - 3 * out.length) / 6) {
            message.length
        } else {
            messageEnd(message, available - TransactionJson.utf8Length(out))
        }
        JsonWriter.appendEscaped(out, message, 0, end)
        out.append('"')
        if (end < message.length) out.append(CUT)
        return out.append('}').toString()
    }

    /** Try the entire message while remembering the last prefix that leaves room for [CUT]. */
    private fun messageEnd(message: String, available: Int): Int {
        var remaining = available
        var end = 0
        var cut = 0
        while (end < message.length) {
            remaining -= JsonWriter.escapedCodePointBytes(message, end)
            if (remaining < 0) return cut
            end += JsonWriter.codePointChars(message, end)
            if (remaining >= CUT.length) cut = end
        }
        return end
    }

    private const val CUT = ",\"cut\":true"
    private const val LINE_TAG_CHARS = 64
}
