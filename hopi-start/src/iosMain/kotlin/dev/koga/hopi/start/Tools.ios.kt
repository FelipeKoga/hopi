package dev.koga.hopi.start

import dev.koga.hopi.a11y.internal.A11yEntry
import dev.koga.hopi.analytics.internal.AnalyticsEntry
import dev.koga.hopi.core.start.HopiTool
import dev.koga.hopi.logs.internal.LogsEntry
import dev.koga.hopi.network.internal.NetworkTool
import dev.koga.hopi.perf.internal.PerfEntry

/**
 * URLSession capture first, so it records from the start on, then perf's tool, with
 * [HopiStartConfig.perfRemoteControl], then the accessibility audit with [HopiStartConfig.a11y],
 * each unless [HopiStartConfig.network] or [HopiStartConfig.perf] is false (the audit is off unless
 * set); last the analytics debugger's, only with [HopiStartConfig.analytics].
 */
internal actual fun tools(config: HopiStartConfig): List<HopiTool> {
    return listOfNotNull(
        if (config.network) NetworkTool(rules = config.rules) else null,
        if (config.perf) PerfEntry(remoteControl = config.perfRemoteControl) else null,
        if (config.a11y) A11yEntry() else null,
        if (config.analytics) AnalyticsEntry() else null,
        if (config.logs) LogsEntry() else null,
    )
}
