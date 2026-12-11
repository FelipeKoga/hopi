package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.internal.oslog.hopi_os_log_analytics_line
import kotlinx.cinterop.ExperimentalForeignApi

@OptIn(ExperimentalForeignApi::class)
@HopiInternalApi
public actual fun emitAnalyticsLogLine(line: String) {
    hopi_os_log_analytics_line(line)
}

@HopiInternalApi
public actual val analyticsLineBudget: Int = 1000
