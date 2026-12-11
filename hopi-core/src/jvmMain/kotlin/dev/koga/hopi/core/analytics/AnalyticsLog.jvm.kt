package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi

@HopiInternalApi
public actual fun emitAnalyticsLogLine(line: String) {
    System.err.println(line)
}

@HopiInternalApi
public actual val analyticsLineBudget: Int = 3999
