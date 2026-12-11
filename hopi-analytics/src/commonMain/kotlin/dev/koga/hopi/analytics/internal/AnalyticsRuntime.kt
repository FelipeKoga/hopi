package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalyticsRuntime
import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.perf.perfWallClockMs

/**
 * The runtime `HopiAnalytics.track` delegates to once [AnalyticsEntry] registers it: copies the
 * call's values under the caller bounds ([AnalyticsCopy]) and queues the event for Hopi's thread,
 * which redacts and stores it. Never throws to the app; a full queue counts the event as dropped.
 */
@HopiInternalApi
public class AnalyticsRuntime(private val pipeline: AnalyticsPipeline) : HopiAnalyticsRuntime {
    override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
        try {
            pipeline.offer(AnalyticsCopy.event(provider, name, params, extras, perfWallClockMs()))
        } catch (_: Throwable) {
            // The app's analytics call must never fail because of Hopi: the event is counted as lost.
            pipeline.countDropped()
        }
    }
}
