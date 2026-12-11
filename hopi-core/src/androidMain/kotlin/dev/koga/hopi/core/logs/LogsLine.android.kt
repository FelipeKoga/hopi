package dev.koga.hopi.core.logs

import android.util.Log
import dev.koga.hopi.api.HopiInternalApi

private const val TAG = "HopiLogs"

@HopiInternalApi
public actual fun emitLogsLine(line: String) {
    Log.i(TAG, line)
}

@HopiInternalApi
public actual val logsLineBudget: Int = 3999
