package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.json.JsonWriter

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
        var chars = minOf(entry.message.length, budget)
        while (true) {
            val out = StringBuilder(chars + 128)
            out.append("{\"hopi\":1,\"log\":\"entry\",\"seq\":").append(entry.seq)
            out.append(",\"level\":\"").append(entry.level.wire)
            out.append("\",\"tag\":")
            JsonWriter.appendQuoted(out, entry.tag.take(LINE_TAG_CHARS))
            out.append(",\"message\":")
            JsonWriter.appendQuoted(out, entry.message.take(chars))
            if (chars < entry.message.length) out.append(",\"cut\":true")
            out.append('}')
            val line = out.toString()
            val bytes = line.encodeToByteArray().size
            if (bytes <= budget || chars == 0) return line
            // At least one byte a char, so this lands at or near the fit in a few rounds.
            chars = maxOf(0, chars - maxOf(1, (bytes - budget) / 2))
        }
    }

    private const val LINE_TAG_CHARS = 64
}
