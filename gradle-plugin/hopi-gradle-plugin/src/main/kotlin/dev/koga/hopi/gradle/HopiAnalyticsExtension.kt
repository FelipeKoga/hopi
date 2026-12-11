package dev.koga.hopi.gradle

import org.gradle.api.provider.Property

/**
 * `hopi { analytics { } }`: the analytics debugger (docs/design/analytics-debugger.md). The app gets it by declaring
 * `debugImplementation("io.github.felipekoga.hopi:hopi-analytics:<v>")` and calling `HopiAnalytics.track` from its own
 * wrapper. Off by default: with [enabled] false no tool is generated, and a `track` call records nothing.
 */
public abstract class HopiAnalyticsExtension {
    /** True starts the analytics tool in every debuggable variant that declares `hopi-analytics`; false (the default) does not. */
    public abstract val enabled: Property<Boolean>

    internal fun applyDefaults() {
        enabled.convention(false)
    }
}
