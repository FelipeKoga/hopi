package dev.koga.hopi.connect

import dev.koga.hopi.api.HopiInternalApi
import kotlinx.serialization.json.JsonObject

/** The `{"type":"logs",…}` line that starts a `logs.list`: what the ring holds and what it lost. */
@HopiInternalApi
public class RemoteLogsStatus(
    public val held: Int,
    /** Entries the ring pushed out to keep its size. */
    public val evicted: Long,
    /** `HopiLogs.log` lines the queue refused before they reached the store. */
    public val dropped: Long,
    /** How many entries the ring keeps at most. */
    public val limit: Long,
) {
    public companion object {
        public fun decode(json: JsonObject): RemoteLogsStatus? {
            if (json.str("type") != "logs") return null
            return RemoteLogsStatus(
                held = json.long("held")?.toInt() ?: return null,
                evicted = json.long("evicted") ?: 0,
                dropped = json.long("dropped") ?: 0,
                limit = json.long("limit") ?: 0,
            )
        }
    }
}

/** A `{"type":"log",…}` line: one log line of the app, redacted by the app. */
@HopiInternalApi
public class RemoteLogEntry(
    public val seq: Long,
    /** Epoch ms. */
    public val timeMs: Long,
    /** `verbose`, `debug`, `info`, `warn`, `error` or `fatal`. */
    public val level: String,
    public val tag: String,
    public val message: String,
    /** `logcat`, `stdout`, `stderr` or `app` (`HopiLogs.log`). */
    public val source: String,
    /** The thread, where the platform says. */
    public val tid: Long?,
    /** The app cut the message to its size cap. */
    public val truncated: Boolean,
) {
    public companion object {
        public fun decode(json: JsonObject): RemoteLogEntry? {
            if (json.str("type") != "log") return null
            return RemoteLogEntry(
                seq = json.long("seq") ?: return null,
                timeMs = json.long("time") ?: return null,
                level = json.str("level") ?: return null,
                tag = json.str("tag") ?: return null,
                message = json.str("message") ?: return null,
                source = json.str("source").orEmpty(),
                tid = json.long("tid"),
                truncated = json.bool("truncated") == true,
            )
        }
    }
}
