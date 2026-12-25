package dev.koga.hopi.start

import dev.koga.hopi.a11y.internal.A11yEntry
import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.analytics.internal.AnalyticsEntry
import dev.koga.hopi.analytics.internal.installFirebaseAnalyticsObserver
import dev.koga.hopi.core.start.HopiTool
import dev.koga.hopi.core.start.HopiToolContext
import dev.koga.hopi.logs.internal.LogsEntry
import dev.koga.hopi.network.internal.NetworkTool
import dev.koga.hopi.perf.internal.PerfEntry

/**
 * URLSession capture first, so it records from the start on, then perf's tool, with
 * [HopiStartConfig.perfRemoteControl], then the accessibility audit with [HopiStartConfig.a11y],
 * each unless [HopiStartConfig.network] or [HopiStartConfig.perf] is false (the audit is off unless
 * set). The Firebase observer depends on the analytics runtime and must follow it.
 */
internal actual fun tools(config: HopiStartConfig): List<HopiTool> {
    return listOfNotNull(
        if (config.network) NetworkTool(rules = config.rules) else null,
        if (config.perf) PerfEntry(remoteControl = config.perfRemoteControl) else null,
        if (config.a11y) A11yEntry() else null,
        if (config.analytics) AnalyticsEntry() else null,
        if (config.analytics && config.firebaseAnalytics) FirebaseObserver else null,
        if (config.logs) LogsEntry() else null,
    )
}

// HopiStart calls tools once, in order, and isolates failures. Never install a process-wide
// observer if the analytics runtime failed to register.
private object FirebaseObserver : HopiTool {
    override val name: String = "firebase"

    override fun start(context: HopiToolContext): String? {
        if (!HopiAnalytics.isActive) return null
        check(installFirebaseAnalyticsObserver()) { "Firebase Analytics logEvent is missing or incompatible" }
        return null
    }
}
