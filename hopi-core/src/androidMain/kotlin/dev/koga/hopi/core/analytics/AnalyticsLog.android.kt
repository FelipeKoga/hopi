package dev.koga.hopi.core.analytics

import android.util.Log
import dev.koga.hopi.api.HopiInternalApi

private const val TAG = "HopiAnalytics"

@HopiInternalApi
public actual fun emitAnalyticsLogLine(line: String) {
    Log.i(TAG, line)
}

@HopiInternalApi
public actual val analyticsLineBudget: Int = 3999
