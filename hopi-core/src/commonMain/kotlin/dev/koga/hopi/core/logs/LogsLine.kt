package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi

/**
 * Writes one of Hopi's own logs lines: logcat tag `HopiLogs` on Android, os_log subsystem
 * `dev.koga.hopi` category `logs` on iOS, stderr on the JVM. The sources skip these, so a line
 * never feeds itself back.
 */
@HopiInternalApi
public expect fun emitLogsLine(line: String)

/** The most bytes one logs line may take: 3,999 on Android and the JVM, 1,000 on iOS. */
@HopiInternalApi
public expect val logsLineBudget: Int
