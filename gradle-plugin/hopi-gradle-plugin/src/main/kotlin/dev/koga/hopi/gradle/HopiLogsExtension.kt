package dev.koga.hopi.gradle

import org.gradle.api.provider.Property

/**
 * `hopi { logs { } }`: the log viewer (docs/design/logs-viewer.md). The app gets it by declaring
 * `debugImplementation("io.github.felipekoga.hopi:hopi-logs:<v>")`. Off by default: with [enabled]
 * false no tool is generated, no log line is read and `HopiLogs.log` records nothing.
 */
public abstract class HopiLogsExtension {
    /** True starts the logs tool in every debuggable variant that declares `hopi-logs`; false (the default) does not. */
    public abstract val enabled: Property<Boolean>

    internal fun applyDefaults() {
        enabled.convention(false)
    }
}
