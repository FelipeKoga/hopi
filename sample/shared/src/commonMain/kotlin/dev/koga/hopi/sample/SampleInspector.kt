package dev.koga.hopi.sample

/** Optional instrumentation for the sample workloads. The shared app has no library dependency. */
public interface SampleInspector {
    public val analyticsActive: Boolean
    public fun track(provider: String, event: String, params: Map<String, Any?>, extras: Map<String, Any?> = emptyMap())

    public val logsActive: Boolean
    public fun logSamples()
    public fun logBenchmarkLine(message: String)

    public val running: List<String>
    public fun startMonitors(monitors: Set<String>, heartbeat: Boolean)
    public fun stopMonitors()
    public fun screen(name: String?)
}

internal val inspector: SampleInspector? get() = SampleBuild.inspector
