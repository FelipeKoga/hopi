package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.logs.HopiLogLevel

/** The bounds of the log viewer (docs/design/logs-viewer.md, "Cost"). */
@HopiInternalApi
public object LogLimits {
    /** Characters kept per message; the rest is cut and the entry marked truncated. */
    public const val MAX_MESSAGE_CHARS: Int = 16 * 1024

    /** Characters kept per tag. */
    public const val MAX_TAG_CHARS: Int = 128

    /** Lines the app's threads queued for Hopi's thread: this many, or [QUEUE_BYTES], whichever comes first. */
    public const val QUEUE_ITEMS: Int = 2000
    public const val QUEUE_BYTES: Long = 4L * 1024 * 1024

    /** Entries the ring keeps: 5,000, or [RING_BYTES] of their approximate size, oldest evicted first. */
    public const val RING_ENTRIES: Int = 5000
    public const val RING_BYTES: Long = 4L * 1024 * 1024

    /** Entries a bridge `logs.list` returns by default, and at most. */
    public const val DEFAULT_LIMIT: Int = 100
    public const val MAX_LIMIT: Int = 10_000
}

/** Where a line was read from. [wire] is its name on the bridge. */
@HopiInternalApi
public enum class LogSource(public val wire: String) {
    LOGCAT("logcat"),
    STDOUT("stdout"),
    STDERR("stderr"),

    /** `HopiLogs.log`. */
    APP("app"),
}

/** The level's name on the bridge: `verbose` to `fatal`. */
@HopiInternalApi
public val HopiLogLevel.wire: String get() = name.lowercase()

/** The level named [wire] (case does not count), or null. */
@HopiInternalApi
public fun logLevelFromWire(wire: String): HopiLogLevel? = HopiLogLevel.entries.firstOrNull { it.name.equals(wire, ignoreCase = true) }

/**
 * One log line as Hopi holds it. [tid] is the thread that wrote it where the platform says
 * (logcat), [truncated] when a bound cut the message. [seq] is 0 until the store keeps it.
 */
@HopiInternalApi
public class LogEntry(
    public val seq: Long,
    public val timeMs: Long,
    public val level: HopiLogLevel,
    public val tag: String,
    public val message: String,
    public val source: LogSource,
    public val tid: Long?,
    public val truncated: Boolean,
) {
    /** What the queue and the ring count against their byte caps: two bytes a char, plus the object. */
    public val approxBytes: Long get() = 96L + 2L * (tag.length + message.length)

    internal fun copy(
        seq: Long = this.seq,
        tag: String = this.tag,
        message: String = this.message,
        truncated: Boolean = this.truncated,
    ): LogEntry = LogEntry(seq, timeMs, level, tag, message, source, tid, truncated)

    public companion object {
        /** An entry with its tag and message cut to [LogLimits]. */
        public fun bounded(
            timeMs: Long,
            level: HopiLogLevel,
            tag: String,
            message: String,
            source: LogSource,
            tid: Long? = null,
        ): LogEntry {
            val cut = message.length > LogLimits.MAX_MESSAGE_CHARS
            return LogEntry(
                seq = 0,
                timeMs = timeMs,
                level = level,
                tag = if (tag.length > LogLimits.MAX_TAG_CHARS) tag.take(LogLimits.MAX_TAG_CHARS) else tag,
                message = if (cut) message.take(LogLimits.MAX_MESSAGE_CHARS) else message,
                source = source,
                tid = tid,
                truncated = cut,
            )
        }
    }
}
