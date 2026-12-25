package dev.koga.hopi.gradle

import org.gradle.api.Action
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Nested

/**
 * The optional `hopi { }` block of an Android application module or a Kotlin Multiplatform module.
 * Declare the tools as `debugImplementation` dependencies. Every setting here has a default.
 * Storage, redaction, logging and bridge settings apply to all tools. Configure capture in
 * [network] and performance monitors in [perf].
 *
 * In a KMP module the debug-only `Hopi` passes these settings to `Hopi.start` on iOS.
 * Call it from a Debug-only iOS Kotlin source or a Debug Swift host. Release has no generated entry point.
 */
public abstract class HopiExtension {
    /**
     * When false, the plugin skips runtime installation, instrumentation and generated classes.
     * Release guards allow only the standalone hopi-track noop. The full API and Ktor plugin stay blocked.
     */
    public abstract val enabled: Property<Boolean>

    /** Set by the plugin in a KMP module: this Gradle invocation is an iOS Debug build (`IosBuild`). */
    internal var iosDebug: Boolean = false

    /** Set by the plugin in a KMP module: whether its `debugImplementation` declares a Hopi runtime. */
    internal var iosDeclared: Provider<Boolean>? = null

    /**
     * Read-only, for a KMP module's own build logic (a debug-only source set, a build label): true
     * when this Gradle invocation gives the module's iOS compilations `hopi-start` and the generated
     * `Hopi.start()` starts Hopi, which is a Debug build (`-Phopi.enabled=true`, or without the
     * property Xcode's Debug configuration) with [enabled] and a runtime declared as
     * `debugImplementation`; false in any other build, and in an Android application module.
     */
    public val iosRuntime: Provider<Boolean>
        get() = iosDeclared?.let { declared -> enabled.zip(declared) { on, any -> on && any && iosDebug } } ?: enabled.map { false }

    public abstract val maxEntries: Property<Int>
    public abstract val maxTotalBytes: Property<Long>
    public abstract val maxBodyBytes: Property<Long>

    /**
     * One NDJSON line per recorded request in logcat (tag `Hopi`), the start's own line, and the
     * performance monitors' rate-limited lines (tag `HopiPerf`, whose notices are written whatever
     * this says).
     */
    public abstract val summaryLog: Property<Boolean>

    /**
     * The device-local bridge the CLI and the macOS viewer connect to, in debug builds only; on
     * by default (it authenticates every connection, and a release build has no runtime to serve it).
     */
    public abstract val agentBridge: Property<Boolean>

    /**
     * Keeps the rules, their bodies included, across restarts of a debug build; on by default.
     * Bodies can hold tokens and personal data. Set it to false for your own test runs.
     */
    public abstract val persistRules: Property<Boolean>
    public abstract val redactedHeaders: ListProperty<String>
    public abstract val redactedQueryParameters: ListProperty<String>
    public abstract val redactionDisabled: Property<Boolean>

    /** Automatic OkHttp and `HttpURLConnection` capture (docs/design/android-capture.md); on unless `network { enabled = false }`. */
    @get:Nested
    public abstract val network: HopiNetworkExtension

    public fun network(action: Action<HopiNetworkExtension>) {
        action.execute(network)
    }

    /** The performance monitors (docs/design/perf-monitors.md); off unless `perf { enabled = true }`. */
    @get:Nested
    public abstract val perf: HopiPerfExtension

    public fun perf(action: Action<HopiPerfExtension>) {
        action.execute(perf)
    }

    /** Opt in to manual analytics events or Firebase observation with `analytics { firebase.set(true) }`. */
    @get:Nested
    public abstract val analytics: HopiAnalyticsExtension

    public fun analytics(action: Action<HopiAnalyticsExtension>) {
        action.execute(analytics)
    }

    /** The log viewer (docs/design/logs-viewer.md); off unless `logs { enabled = true }`. */
    @get:Nested
    public abstract val logs: HopiLogsExtension

    public fun logs(action: Action<HopiLogsExtension>) {
        action.execute(logs)
    }

    /** Adds header names (case-insensitive) to the default redaction list. */
    public fun redactHeaders(vararg names: String) {
        redactedHeaders.addAll(*names)
    }

    /** Redacts the values of these query parameters (case-insensitive). */
    public fun redactQueryParameters(vararg names: String) {
        redactedQueryParameters.addAll(*names)
    }

    /** Turns redaction off for this installation's contribution. */
    public fun unsafeDisableRedaction() {
        redactionDisabled.set(true)
    }

    internal fun applyDefaults() {
        enabled.convention(true)
        maxEntries.convention(500)
        maxTotalBytes.convention(16L * 1024 * 1024)
        maxBodyBytes.convention(256L * 1024)
        summaryLog.convention(true)
        agentBridge.convention(true)
        persistRules.convention(true)
        redactionDisabled.convention(false)
        network.applyDefaults()
        perf.applyDefaults()
        analytics.applyDefaults()
        logs.applyDefaults()
    }
}
