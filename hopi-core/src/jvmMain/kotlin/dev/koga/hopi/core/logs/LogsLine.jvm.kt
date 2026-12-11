package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi

@HopiInternalApi
public actual fun emitLogsLine(line: String) {
    System.err.println(line)
}

@HopiInternalApi
public actual val logsLineBudget: Int = 3999
