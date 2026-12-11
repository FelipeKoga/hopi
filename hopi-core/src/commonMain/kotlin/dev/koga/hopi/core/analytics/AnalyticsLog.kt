package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi

/**
 * Writes one analytics line where agents read it, apart from the HTTP and perf lines: logcat tag
 * `HopiAnalytics` on Android, os_log subsystem `dev.koga.hopi` category `analytics` on iOS, stderr
 * on the JVM. An analytics line never carries `"id"`.
 */
@HopiInternalApi
public expect fun emitAnalyticsLogLine(line: String)

/** The most bytes one analytics line may take: 3,999 on Android and the JVM, 1,000 on iOS (the os_log limit per message). */
@HopiInternalApi
public expect val analyticsLineBudget: Int
