package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalyticsRuntime
import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsRedaction
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.analytics.emitAnalyticsLogLine
import dev.koga.hopi.core.start.HopiTool
import dev.koga.hopi.core.start.HopiToolContext

/**
 * `hopi-analytics`' tool in the start sequence (docs/design/analytics-debugger.md). The Gradle
 * plugin's generated configuration lists it when the plugin put `hopi-analytics` in the variant
 * (`analytics { enabled = true }`); `hopi-start`'s Hopi.start lists it on iOS and the JVM unless its
 * `analytics` is false. It creates the store and the pipeline with the start's `summaryLog`,
 * registers the pipeline (once per process), starts its thread, and registers the runtime
 * `HopiAnalytics` and `HopiDispatch` delegate to. Nothing else: no note in the start line, no bridge
 * of its own (the start sequence's `agentBridge` serves `events.*`).
 */
@HopiInternalApi
public class AnalyticsEntry : HopiTool {
    override val name: String get() = "analytics"

    override fun start(context: HopiToolContext): String? {
        val config = context.config
        val redaction = AnalyticsRedaction(config.redactedQueryParameters, enabled = !config.redactionDisabled)
        val pipeline = AnalyticsPipeline(AnalyticsStore(), config.summaryLog, redaction)
        if (!AnalyticsHook.register(pipeline)) return null
        pipeline.start()
        val runtime: HopiAnalyticsRuntime = AnalyticsRuntime(pipeline, config.redactedQueryParameters)
        if (!HopiRuntimes.registerAnalytics(runtime)) return null
        val lost = HopiRuntimes.droppedAnalyticsCalls
        if (lost > 0) {
            emitAnalyticsLogLine("{\"hopi\":1,\"notice\":\"analytics: $lost track call(s) before Hopi started are lost\"}")
        }
        val lostDispatches = HopiRuntimes.droppedDispatchCalls
        if (lostDispatches > 0) {
            emitAnalyticsLogLine("{\"hopi\":1,\"notice\":\"analytics: $lostDispatches dispatcher call(s) before Hopi started are lost\"}")
        }
        return null
    }
}
