package dev.koga.hopi.sample

import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.logs.HopiLogLevel
import dev.koga.hopi.logs.HopiLogs
import dev.koga.hopi.perf.HopiPerf

/** Shared only by Android Debug and enabled iOS Debug, never part of commonMain. */
internal object Inspector : SampleInspector {
    override val analyticsActive: Boolean get() = HopiAnalytics.isActive

    override fun track(provider: String, event: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
        HopiAnalytics.track(provider, event, params, extras)
    }

    override val logsActive: Boolean get() = HopiLogs.isActive

    override fun logSamples() {
        HopiLogs.log(HopiLogLevel.VERBOSE, TAG, "recomposed the cart")
        HopiLogs.log(HopiLogLevel.DEBUG, TAG, "loading cart items=3")
        HopiLogs.log(HopiLogLevel.INFO, TAG, "checkout started {\"cart\":7,\"total\":19.9,\"currency\":\"BRL\"}")
        HopiLogs.log(HopiLogLevel.WARN, TAG, "retrying with token=sample-token-77aa after a slow reply")
        HopiLogs.log(HopiLogLevel.ERROR, TAG, "payment failed", IllegalStateException("card declined"))
    }

    override fun logBenchmarkLine(message: String) {
        HopiLogs.log(HopiLogLevel.DEBUG, "bench", message)
    }

    override val running: List<String> get() = HopiPerf.running.map { it.name }

    override fun startMonitors(monitors: Set<String>, heartbeat: Boolean) {
        HopiPerf.start {
            frames = "frames" in monitors
            hangs = "hangs" in monitors
            cpu = "cpu" in monitors
            memory = "memory" in monitors
            hangHeartbeat = heartbeat
        }
    }

    override fun stopMonitors() { HopiPerf.stop() }
    override fun screen(name: String?) { HopiPerf.screen(name) }

    private const val TAG = "SampleCheckout"
}
