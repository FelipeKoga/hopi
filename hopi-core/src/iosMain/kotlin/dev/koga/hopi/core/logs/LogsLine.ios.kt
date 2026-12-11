package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.internal.oslog.hopi_os_log_logs_line
import kotlinx.cinterop.ExperimentalForeignApi

@OptIn(ExperimentalForeignApi::class)
@HopiInternalApi
public actual fun emitLogsLine(line: String) {
    hopi_os_log_logs_line(line)
}

@HopiInternalApi
public actual val logsLineBudget: Int = 1000
