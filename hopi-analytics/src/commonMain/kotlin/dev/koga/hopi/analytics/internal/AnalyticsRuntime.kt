package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalyticsRuntime
import dev.koga.hopi.analytics.HopiDispatchRuntime
import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.perf.perfWallClockMs

/**
 * The runtime `HopiAnalytics.track` delegates to once [AnalyticsEntry] registers it: copies the
 * call's values under the caller bounds ([AnalyticsCopy]) and queues the event for Hopi's thread,
 * which redacts and stores it. Never throws to the app; a full queue counts the event as dropped.
 *
 * It also records `HopiDispatch.capture`, the instrumented dispatcher's calls, through
 * [DispatchProjection]: only the selected scalars are read, credentials ([credentialKeys] and the
 * defaults) are masked before anything is copied, even after `unsafeDisableRedaction()`, and the
 * event is never written to the summary log.
 */
@HopiInternalApi
public class AnalyticsRuntime(
    private val pipeline: AnalyticsPipeline,
    credentialKeys: Collection<String>,
) : HopiAnalyticsRuntime, HopiDispatchRuntime {
    public constructor(pipeline: AnalyticsPipeline) : this(pipeline, emptyList())

    private val projection = DispatchProjection(credentialKeys)

    override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
        try {
            pipeline.offer(AnalyticsCopy.event(provider, name, params, extras, perfWallClockMs()))
        } catch (_: Throwable) {
            // The app's analytics call must never fail because of Hopi: the event is counted as lost.
            pipeline.countDropped()
        }
    }

    override fun capture(name: String?, params: Map<*, *>?, fields: String) {
        // Reading the app's map may run app code, which may reach the dispatcher again.
        if (!enterDispatchCapture()) {
            pipeline.countDropped()
            return
        }
        try {
            val event = projection.event(name, params, fields, perfWallClockMs())
            if (event == null) pipeline.countDropped() else pipeline.offer(event, logged = false)
        } catch (_: Throwable) {
            pipeline.countDropped()
        } finally {
            exitDispatchCapture()
        }
    }
}
