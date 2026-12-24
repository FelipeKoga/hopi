package dev.koga.hopi.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes

/**
 * Hopi's log viewer (docs/design/logs-viewer.md): your app's log lines in the bridge
 * (`hopi logs`) and the macOS viewer's Logs section, next to its requests and analytics events.
 *
 * Off by default and debug-only. On Android the app adds `debugImplementation` of `hopi-logs` and
 * sets `hopi { logs { enabled = true } }`; on iOS and the JVM `hopi-start` brings the runtime and
 * `logs` turns it on. Keep calls in debug sources or tests. [log] drops lines until the
 * logs runtime registers.
 *
 * Hopi reads some lines by itself: this process's logcat on Android (which includes `println`),
 * standard output and standard error on the JVM, standard output on iOS. Use [log] for what those
 * do not carry, usually from a log writer of your logging library (an iOS app's `os_log` lines, for
 * example). On Android, do not pass to [log] what you also write to logcat: it would show twice.
 *
 * The value of a key that names a credential (`api_key`, `api_secret`, `token`, `password`,
 * `secret`, `authorization` and the other secret fields HTTP bodies redact, ignoring case, `_` and
 * `-`) is shown as `<redacted>`. This is a best effort over free text, and it covers what Hopi
 * shows: the platform's own log (logcat, the console) keeps the line as the app wrote it.
 *
 * [log] never throws, returns at once and does its work off the calling thread.
 */
public object HopiLogs {
    /** True when a debug build registered the logs runtime, so [log] records. */
    public val isActive: Boolean get() = HopiRuntimes.logs != null

    /** Records one line; [throwable]'s stack trace is appended to [message]. */
    public fun log(level: HopiLogLevel, tag: String, message: String, throwable: Throwable? = null) {
        HopiRuntimes.logs?.log(level, tag, message, throwable)
    }
}

/** How severe a log line is, least first. */
public enum class HopiLogLevel { VERBOSE, DEBUG, INFO, WARN, ERROR, FATAL }

/**
 * The logs runtime [HopiLogs] delegates to once one is registered
 * ([dev.koga.hopi.api.HopiRuntimes.logs]): `hopi-logs`'s, which its tool registers when a debug
 * build's start starts it. It bounds the line and queues it for its own thread; it never throws.
 */
@HopiInternalApi
public interface HopiLogsRuntime {
    /** Records one line. */
    public fun log(level: HopiLogLevel, tag: String, message: String, throwable: Throwable?)
}
