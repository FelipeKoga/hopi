package dev.koga.hopi.logs.internal

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogRedaction
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.core.logs.LogStore
import dev.koga.hopi.core.logs.LogsHook
import dev.koga.hopi.core.perf.perfWallClockMs
import dev.koga.hopi.core.start.HopiTool
import dev.koga.hopi.core.start.HopiToolContext
import dev.koga.hopi.logs.HopiLogLevel
import dev.koga.hopi.logs.HopiLogsRuntime

/**
 * `hopi-logs`' tool in the start sequence (docs/design/logs-viewer.md). The Gradle plugin's
 * generated configuration lists it when the plugin put `hopi-logs` in the variant
 * (`logs { enabled = true }`); `hopi-start`'s Hopi.start lists it on iOS and the JVM when its
 * `logs` is true. It creates the store and the pipeline, registers them (once per process), starts
 * the platform's reader and registers the runtime `HopiLogs` delegates to.
 */
@HopiInternalApi
public class LogsEntry : HopiTool {
    override val name: String get() = "logs"

    override fun start(context: HopiToolContext): String? {
        val config = context.config
        val redaction = LogRedaction(config.redactedQueryParameters + config.redactedHeaders, enabled = !config.redactionDisabled)
        val pipeline = LogPipeline(LogStore(), config.summaryLog, redaction)
        if (!LogsHook.register(pipeline)) return null
        pipeline.start()
        startPlatformSources(pipeline)
        HopiRuntimes.registerLogs(LogsRuntime(pipeline))
        return null
    }
}

/** The runtime `HopiLogs.log` delegates to: bounds the line and queues it. Never throws to the app. */
@HopiInternalApi
public class LogsRuntime(private val pipeline: LogPipeline) : HopiLogsRuntime {
    override fun log(level: HopiLogLevel, tag: String, message: String, throwable: Throwable?) {
        try {
            val text = if (throwable == null) message else message + "\n" + throwable.stackTraceToString().trimEnd()
            pipeline.offer(LogEntry.bounded(perfWallClockMs(), level, tag, text, LogSource.APP))
        } catch (_: Throwable) {
            // The app's logging must never fail because of Hopi.
        }
    }
}

/** Starts what reads this platform's own log lines, each on a Hopi thread. */
internal expect fun startPlatformSources(pipeline: LogPipeline)
