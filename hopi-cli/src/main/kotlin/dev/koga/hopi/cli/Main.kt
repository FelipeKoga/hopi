package dev.koga.hopi.cli

import dev.koga.hopi.connect.A11yClient
import dev.koga.hopi.connect.BridgeClient
import dev.koga.hopi.connect.BridgeTimeoutException
import dev.koga.hopi.connect.BridgeDecoder
import dev.koga.hopi.connect.BridgeEndpoint
import dev.koga.hopi.connect.ExportFormat
import dev.koga.hopi.connect.SessionExport
import dev.koga.hopi.connect.FoundApp
import dev.koga.hopi.connect.CliException
import dev.koga.hopi.connect.ExitCode
import dev.koga.hopi.connect.EventsClient
import dev.koga.hopi.connect.LogsClient
import dev.koga.hopi.connect.RemoteLogEntry
import dev.koga.hopi.connect.RemoteLogsStatus
import dev.koga.hopi.core.logs.logLevelFromWire
import dev.koga.hopi.core.logs.wire
import dev.koga.hopi.connect.RemoteAnalyticsEvent
import dev.koga.hopi.connect.RemoteAnalyticsStatus
import dev.koga.hopi.connect.Platform
import dev.koga.hopi.connect.RemoteRule
import dev.koga.hopi.connect.Reply
import dev.koga.hopi.connect.PerfClient
import dev.koga.hopi.connect.RemoteFrameSecond
import dev.koga.hopi.connect.RemotePerf
import dev.koga.hopi.connect.RemotePerfEvent
import dev.koga.hopi.connect.RemotePerfSample
import dev.koga.hopi.connect.RemotePerfSeries
import dev.koga.hopi.connect.RemotePerfStatus
import dev.koga.hopi.connect.RemotePerfSummary
import dev.koga.hopi.connect.RemotePerfThread
import dev.koga.hopi.connect.RuleClient
import dev.koga.hopi.connect.SlowClientException
import dev.koga.hopi.connect.Targets
import dev.koga.hopi.connect.str
import dev.koga.hopi.connect.long
import dev.koga.hopi.connect.bool
import dev.koga.hopi.connect.usageError
import dev.koga.hopi.connect.notReachable
import dev.koga.hopi.connect.visible
import dev.koga.hopi.core.bridge.BridgeSession
import dev.koga.hopi.core.curl.toCurl
import dev.koga.hopi.core.json.JsonWriter
import dev.koga.hopi.core.redact.Redactor
import dev.koga.hopi.core.rules.RuleLimits
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.serialization.json.JsonObject

public fun main(args: Array<String>) {
    exitProcess(runCli(args.asList(), CliEnvironment.system()))
}

/** The whole CLI behind [main], with its streams and subprocesses injected; returns the exit code. */
internal fun runCli(argv: List<String>, environment: CliEnvironment): Int {
    val out = LineOutput(environment.stdout)
    return try {
        when (val invocation = parseInvocation(argv)) {
            is Invocation.Help -> out.line(usageText(invocation.topic))
            is Invocation.Run -> Cli(environment, out, invocation.args).run()
        }
        out.flush()
        ExitCode.OK
    } catch (_: StdoutClosedException) {
        // `hopi tail | head -1`: the reader has what it wanted.
        ExitCode.OK
    } catch (e: Exception) {
        // Parsing, discovery and protocol exceptions can all contain private text.
        val command = argv.firstOrNull()
        if (command == "diagnose" || command == "errors") {
            val exit = (e as? CliException)?.exitCode ?: ExitCode.NOT_REACHABLE
            val error = JsonWriter().beginObject().field("type", "error").field("version", 1)
                .field("exit", exit).field("code", ExitCode.name(exit))
            // Keep hints fixed. App names, command arguments and exception text stay private.
            when (e) {
                is MissingDiagnosticJson -> error.field("hint", "Use hopi diagnose --json")
                is AmbiguousTargetException -> error.field("hint", "Run hopi apps and select one target")
                else -> if (exit == ExitCode.USAGE) error.field("hint", "Run hopi $command --help")
            }
            printError(environment.stderr, error.endObject().toString())
            return exit
        }
        if (e !is CliException) throw e
        try {
            out.flush()
        } catch (_: StdoutClosedException) {
            // Nobody reads stdout any more; the error still goes to stderr.
        }
        // Looked up in the raw arguments: a command line that failed to parse still asked for JSON.
        if ("--json" in argv) {
            printError(environment.stderr, errorLine(e))
        } else {
            val hint = if (e.exitCode == ExitCode.USAGE) usageHint(argv) else ""
            printError(environment.stderr, "hopi: ${e.message}$hint")
        }
        e.exitCode
    }
}

/**
 * With `--json`, a failure is also one JSON object, on stderr: `exit` and `code` name the exit
 * code, and the fields an agent acts on come apart from the prose (the apps to choose from, the
 * seq to resume a tail at).
 */
private fun errorLine(e: CliException): String {
    val w = JsonWriter().beginObject()
        .field("type", "error")
        .field("exit", e.exitCode)
        .field("code", ExitCode.name(e.exitCode))
        .field("message", e.message.orEmpty())
    when (e) {
        is SlowClientException -> e.since?.let { w.field("since", it) }
        is AmbiguousTargetException -> {
            w.name("apps").beginArray()
            e.apps.forEach { w.rawValue(appLine(it)) }
            w.endArray()
        }
        else -> Unit
    }
    return w.endObject().toString()
}

/** Several apps answer and the command line names none of them. */
internal class AmbiguousTargetException(val apps: List<FoundApp>, message: String) : CliException(ExitCode.USAGE, message)

internal class MissingDiagnosticJson : CliException(ExitCode.USAGE, "diagnose requires --json")

private fun appLine(app: FoundApp): String = JsonWriter().beginObject()
    .field("type", "app")
    .field("app", app.app)
    .field("platform", app.platform.id)
    .field("device", app.device)
    .field("deviceName", app.deviceName)
    .field("bridgeFile", app.bridgeFile?.toString())
    .endObject()
    .toString()

/** `get` without --body shows this much of each body unless --max-body says otherwise. */
internal const val DEFAULT_MAX_BODY: Long = 8 * 1024

/** `hangs` shows the newest this many, each stack cut to [DEFAULT_STACK_FRAMES] frames. */
internal const val DEFAULT_HANGS: Int = 5
internal const val DEFAULT_STACK_FRAMES: Int = 20

/** `perf snapshot` shows the newest this many events. */
internal const val DEFAULT_SNAPSHOT_EVENTS: Int = 20

internal const val NO_HOST_TRUST = "--no-trust-host-simulator"

private const val NO_APPS = "no app with a Hopi bridge found: run a debug build of the app (hopi devices lists the targets)"

/** Precedes a `curl` command whose request held control characters, now shown as `\uXXXX`. */
internal const val CONTROL_CHARACTERS_WARNING: String =
    "# warning: the request contains control characters, shown as \\uXXXX escapes; this command does not send them as captured"

private fun printError(stderr: OutputStream, line: String) {
    try {
        stderr.write("$line\n".encodeToByteArray())
        stderr.flush()
    } catch (_: IOException) {
        // stderr is gone too; the exit code still tells.
    }
}

private class Cli(private val environment: CliEnvironment, private val out: LineOutput, private val args: CliArgs) {
    fun run() {
        when (args.command) {
            Command.Devices -> devices()
            Command.Apps -> apps()
            Command.Export -> export()
            Command.Wait -> waitFor()
            Command.List -> list()
            Command.Errors -> errors()
            Command.Diagnose -> out.line(withBridge(request = null) { diagnose(it) })
            Command.Timeline -> timeline()
            Command.Tail -> tail()
            Command.Get -> get()
            Command.Curl -> curl()
            Command.Clear -> clear()
            Command.Viewer -> viewer()
            Command.Mark -> mark()
            Command.MockAdd, Command.FailAdd, Command.DelayAdd, Command.EditAdd -> addRule()
            Command.RulesLs -> listRules()
            Command.RulesRm -> removeRules()
            Command.RulesClear -> clearRules()
            Command.RulesEnable -> updateRules(enabled = true)
            Command.RulesDisable -> updateRules(enabled = false)
            Command.RulesReset -> updateRules(resetHits = true)
            Command.RulesSet -> setRules()
            Command.RulesPersist -> persistRules()
            Command.PerfStart -> perfStart()
            Command.PerfStop -> perfStop()
            Command.PerfStatus -> perfStatus()
            Command.PerfSnapshot -> perfSnapshot()
            Command.PerfTail -> perfTail()
            Command.Hangs -> hangs()
            Command.A11yAudit -> a11y(A11yClient::audit, A11yRender::audit)
            Command.A11yTree -> a11y(A11yClient::tree, A11yRender::tree)
            Command.Events -> events()
            Command.EventsTail -> eventsTail()
            Command.EventsGet -> eventsGet()
            Command.EventsClear -> eventsClear()
            Command.Logs -> logs()
            Command.LogsTail -> logsTail()
            Command.LogsGet -> logsGet()
            Command.LogsClear -> logsClear()
        }
    }

    /**
     * Opens Hopi.app. `open` hands arguments only to a process it starts, so a named target gets its
     * own window (`-n`), and with none it brings up the viewer already running.
     */
    private fun viewer() {
        if (!environment.host.isMac) throw usageError("viewer is macOS only: the viewer is a macOS app; on other systems use list, tail and get")
        val target = listOfNotNull(
            if (NO_HOST_TRUST in args.switches) listOf(NO_HOST_TRUST) else null,
            args.app?.let { listOf("--app", it) },
            args.platform?.let { listOf("--platform", it.id) },
            args.device?.let { listOf("--device", it) },
        ).flatten()
        val open = if (target.isEmpty()) listOf("/usr/bin/open", "-a", "Hopi") else listOf("/usr/bin/open", "-n", "-a", "Hopi", "--args") + target
        val opened = try {
            environment.host.processes.run(open).exitCode == 0
        } catch (_: IOException) {
            false
        }
        if (!opened) {
            throw notReachable("Hopi.app is not installed: download the .dmg from https://github.com/FelipeKoga/hopi/releases (or build it with scripts/mac-dmg.sh in Hopi's repository) and drag the app to Applications")
        }
    }

    /** One `a11y.*` round trip; findings do not change the exit code. */
    private fun a11y(request: (A11yClient) -> Reply, render: (JsonObject) -> List<String>) {
        withBridge(request = null) { client ->
            val reply = request(A11yClient(client))
            if (args.json) out.line(reply.raw) else render(reply.json).forEach(out::line)
        }
    }

    // ---- analytics (docs/design/analytics-debugger.md, "CLI")

    /**
     * The newest --limit events after --since, oldest first. The bridge keeps the oldest matches, so the whole ring is read
     * and its newest kept here. --provider and --name match exactly; a credential value is shown as the app redacted it.
     */
    private fun events() {
        val provider = args.values["--provider"]
        val name = args.values["--name"]
        withEvents { analytics ->
            val lines = analytics.list(since = args.since, limit = MAX_LIMIT, provider = provider, name = name)
            val status = lines.firstNotNullOfOrNull { RemoteAnalyticsStatus.decode(it.json) }
            val shown = lines.filter { it.json.str("type") == "event" }.takeLast(args.limit)
            val notice = status?.let(EventsRender::notice)
            if (args.json) {
                // On stderr: stdout holds events only, so each line is one event.
                shown.forEach { out.line(it.raw) }
                notice?.let { printError(environment.stderr, it) }
            } else {
                if (shown.isEmpty()) out.line(if (provider != null || name != null) "no matching events" else "no events")
                shown.forEach { out.line(EventsRender.line(event(it))) }
                notice?.let { out.line(it) }
            }
        }
    }

    /**
     * Events as they are tracked, until interrupted, --max lines or --duration. Without --since it starts after the newest held
     * event (only new ones); with --since N it replays the held ones after N first.
     */
    private fun eventsTail() {
        val provider = args.values["--provider"]
        val name = args.values["--name"]
        val max = args.values["--max"]?.let { positive(it, "--max") }
        val stopAt = args.values["--duration"]?.let { System.nanoTime() + tailDuration(it) * 1_000_000 }
        withEvents { analytics ->
            val cursor = args.since.takeIf { "--since" in args.values }
            val held = if (cursor == null) {
                // The list is oldest first, so finding the newest seq needs the whole ring.
                analytics.list(limit = MAX_LIMIT)
            } else {
                // Only the loss counts matter. Status precedes matches and no seq can exceed Long.MAX_VALUE.
                analytics.list(since = Long.MAX_VALUE, limit = 1)
            }
            held.firstNotNullOfOrNull { RemoteAnalyticsStatus.decode(it.json) }?.let(EventsRender::notice)?.let(::note)
            val since = cursor ?: held.lastOrNull { it.json.str("type") == "event" }?.json?.long("seq") ?: 0L
            analytics.tail(since = since, provider = provider, name = name)
            val closed = "the app closed the bridge connection (app stopped?)"
            var shown = 0
            while (max == null || shown < max) {
                val reply = try {
                    nextUntil(stopAt) { analytics.next(closed) } ?: return@withEvents
                } catch (e: SlowClientException) {
                    throw CliException(
                        e.exitCode,
                        "the bridge disconnected this client for reading too slowly (SLOW_CLIENT): " +
                            "run hopi events tail --since ${e.since ?: "<the last seq shown>"} to resume without losing an event",
                    )
                }
                shown++
                if (args.json) out.line(reply.raw) else out.line(EventsRender.line(event(reply)))
                out.flush()
            }
        }
    }

    /** One event with every param and extra, one per line; a missing seq is exit 3. */
    private fun eventsGet() {
        withEvents { analytics ->
            val reply = analytics.get(args.id)
            if (args.json) out.line(reply.raw) else EventsRender.detail(event(reply)).forEach(out::line)
        }
    }

    private fun eventsClear() {
        withEvents { analytics ->
            // Sent only after hello confirmed the app, like the other writes: the held events cannot be read back once dropped.
            val reply = analytics.clear()
            if (args.json) out.line(reply.raw) else out.line("cleared ${reply.json.long("cleared") ?: 0L} events")
        }
    }

    /** Analytics commands send nothing before `hello` was verified, and nothing at all to an app without analytics (exit 4). */
    private inline fun withEvents(block: (EventsClient) -> Unit) = withBridge(request = null) { client -> block(EventsClient(client)) }

    private fun event(reply: Reply): RemoteAnalyticsEvent =
        RemoteAnalyticsEvent.decode(reply.json) ?: throw notReachable("the bridge sent a malformed event")

    /** A note about the stream: stderr under --json (stdout holds events only), else a line of stdout. */
    private fun note(text: String) {
        if (args.json) printError(environment.stderr, text) else out.line(text)
    }

    // ---- logs (docs/design/logs-viewer.md, "CLI")

    /** --level as the bridge takes it, checked before connecting. */
    private fun logLevel(): String? = args.values["--level"]?.let {
        logLevelFromWire(it)?.wire ?: throw usageError("--level must be verbose, debug, info, warn, error or fatal, not '$it'")
    }

    /**
     * The newest --limit lines after --since, oldest first. The bridge filters by level and tag; --grep is applied here, so
     * the whole ring is read and its newest matches kept.
     */
    private fun logs() {
        val level = logLevel()
        val tag = args.values["--tag"]
        val grep = args.values["--grep"]
        withLogs { logs ->
            val lines = logs.list(since = args.since, limit = MAX_LIMIT, level = level, tag = tag)
            val status = lines.firstNotNullOfOrNull { RemoteLogsStatus.decode(it.json) }
            val shown = lines.filter { it.json.str("type") == "log" }
                .filter { grep == null || LogsRender.matches(logEntry(it), grep) }
                .takeLast(args.limit)
            val notice = status?.let(LogsRender::notice)
            if (args.json) {
                // On stderr: stdout holds entries only, so each line is one entry.
                shown.forEach { out.line(it.raw) }
                notice?.let { printError(environment.stderr, it) }
            } else {
                if (shown.isEmpty()) out.line(if (level != null || tag != null || grep != null) "no matching log lines" else "no log lines")
                shown.forEach { out.line(LogsRender.line(logEntry(it))) }
                notice?.let { out.line(it) }
            }
        }
    }

    /** Lines as they are logged. Without --since only new ones; with --since N the held ones after N come first. */
    private fun logsTail() {
        val level = logLevel()
        val tag = args.values["--tag"]
        val grep = args.values["--grep"]
        val max = args.values["--max"]?.let { positive(it, "--max") }
        val stopAt = args.values["--duration"]?.let { System.nanoTime() + tailDuration(it) * 1_000_000 }
        withLogs { logs ->
            // Read whole to find the newest seq; the ring holds fewer than MAX_LIMIT.
            val since = if (args.values["--since"] != null) {
                args.since
            } else {
                logs.list(limit = MAX_LIMIT).lastOrNull { it.json.str("type") == "log" }?.json?.long("seq") ?: 0L
            }
            logs.tail(since = since, level = level, tag = tag)
            val closed = "the app closed the bridge connection (app stopped?)"
            var shown = 0
            while (max == null || shown < max) {
                val reply = nextUntil(stopAt) { logs.next(closed) } ?: return@withLogs
                if (reply.type == "gap") {
                    note(LogsRender.gap(reply.json.long("skipped") ?: 0L))
                    out.flush()
                    continue
                }
                val entry = logEntry(reply)
                if (grep != null && !LogsRender.matches(entry, grep)) continue
                shown++
                out.line(if (args.json) reply.raw else LogsRender.line(entry))
                out.flush()
            }
        }
    }

    /** One line with every field; a missing seq is exit 3. */
    private fun logsGet() {
        withLogs { logs ->
            val reply = logs.get(args.id)
            if (args.json) out.line(reply.raw) else LogsRender.detail(logEntry(reply)).forEach(out::line)
        }
    }

    private fun logsClear() {
        withLogs { logs ->
            val reply = logs.clear()
            if (args.json) out.line(reply.raw) else out.line("cleared ${reply.json.long("cleared") ?: 0L} log lines")
        }
    }

    /** Log commands send nothing before `hello` was verified, and nothing at all to an app without logs (exit 4). */
    private inline fun withLogs(block: (LogsClient) -> Unit) = withBridge(request = null) { client -> block(LogsClient(client)) }

    private fun logEntry(reply: Reply): RemoteLogEntry =
        RemoteLogEntry.decode(reply.json) ?: throw notReachable("the bridge sent a malformed log line")

    // ---- perf (docs/design/perf-monitors.md, "CLI")

    /** Validated before connecting; the app holds the monitors for the lease (10 minutes unless --for or --no-expiry). */
    private fun perfStart() {
        val start = PerfArgs.start(args)
        withPerf { perf ->
            val reply = perf.start(start.monitors, start.hangMs, start.intervalMs, start.ttlSec)
            printStatus(perf, reply)
        }
    }

    private fun perfStop() {
        val monitors = PerfArgs.monitors(args)
        withPerf { perf -> printStatus(perf, perf.stop(monitors)) }
    }

    private fun perfStatus() {
        withPerf { perf -> printStatus(perf, perf.status()) }
    }

    /** `--json`: the bridge's line as received; else one line per monitor, with the counts of a one-point snapshot. */
    private fun printStatus(perf: PerfClient, reply: Reply) {
        if (args.json) {
            out.line(reply.raw)
            return
        }
        val status = RemotePerfStatus.decode(reply.json) ?: throw notReachable("the bridge sent a malformed perf status")
        val summary = perf.snapshot(series = listOf("cpu"), points = 1, events = false).firstNotNullOfOrNull { RemotePerfSummary.decode(it.json) }
        PerfRender.status(status, summary, System.currentTimeMillis()).forEach(out::line)
    }

    /** Summaries, series, the newest --events events after --since (20 unless --events all), threads. */
    private fun perfSnapshot() {
        val threads = "--threads" in args.switches
        val keep = args.values["--events"]?.let { if (it == "all") Int.MAX_VALUE else positive(it, "--events") } ?: DEFAULT_SNAPSHOT_EVENTS
        withPerf { perf ->
            val all = perf.snapshot(points = PerfClient.DEFAULT_POINTS, threads = threads, pss = "--pss" in args.switches, since = args.since)
            val events = all.filter { it.type == "perf.event" }
            val shownEvents = events.takeLast(keep).toSet()
            val lines = all.filter { it.type != "perf.event" || it in shownEvents }
            if (args.json) {
                lines.forEach { out.line(it.raw) }
                if (events.size > shownEvents.size) out.line(cutLine("events", shownEvents.size, events.size))
                return@withPerf
            }
            val series = lines.mapNotNull { RemotePerfSeries.decode(it.json) }.associateBy { it.name }
            val pss = lines.firstOrNull { it.type == "perf.pss" }?.let { it.json.long("kb") to it.json.str("refused") }
            PerfRender.snapshot(
                status = lines.firstNotNullOfOrNull { RemotePerfStatus.decode(it.json) },
                summary = lines.firstNotNullOfOrNull { RemotePerfSummary.decode(it.json) },
                events = events.mapNotNull { RemotePerfEvent.decode(it.json) },
                maxEvents = keep,
                threads = lines.firstOrNull { it.type == "perf.threads" }?.let { RemotePerfThread.decodeAll(it.json) },
                threadsAsked = threads,
                pss = pss,
                lastSample = RemotePerf.samplesOf(series["cpu"], series["memory"]).lastOrNull(),
            ).forEach(out::line)
        }
    }

    /**
     * Events from now on (all those held too with --since 0), until interrupted, until the app goes
     * away, after --max events or at the end of --duration; a monitor named in --start runs exactly as long.
     */
    private fun perfTail() {
        val start = PerfArgs.tailStart(args)
        val max = args.values["--max"]?.let { positive(it, "--max") }
        val stopAt = args.values["--duration"]?.let { System.nanoTime() + tailDuration(it) * 1_000_000 }
        withPerf { perf ->
            val since = if (args.values["--since"] != null) {
                args.since
            } else {
                perf.snapshot(series = listOf("cpu"), points = 1, events = true)
                    .filter { it.type == "perf.event" }.mapNotNull { it.json.long("seq") }.maxOrNull() ?: 0
            }
            perf.tail(
                since = since,
                samples = "--samples" in args.switches,
                fps = "--fps" in args.switches,
                threads = "--threads" in args.switches,
                start = start,
            )
            val closed = "the app closed the bridge connection (app stopped?)"
            var shown = 0
            while (max == null || shown < max) {
                val reply = try {
                    nextUntil(stopAt) { perf.next(closed) } ?: return@withPerf
                } catch (e: SlowClientException) {
                    throw CliException(
                        e.exitCode,
                        "the bridge disconnected this client for reading too slowly (SLOW_CLIENT): " +
                            "run hopi perf tail --since ${e.since ?: "<the last seq shown>"} to resume without losing an event",
                    )
                }
                if (reply.type == "perf.event") shown++
                if (args.json) {
                    out.line(reply.raw)
                } else {
                    val line = when (reply.type) {
                        "perf.status" -> RemotePerfStatus.decode(reply.json)?.let { PerfRender.status(it, null, System.currentTimeMillis()).joinToString("\n") }
                        "perf.event" -> RemotePerfEvent.decode(reply.json)?.let(PerfRender::event)
                        "perf.frames" -> RemoteFrameSecond.decode(reply.json)?.let(PerfRender::frames)
                        "perf.sample" -> RemotePerfSample.decode(reply.json)?.let(PerfRender::sample)
                        "perf.threads" -> RemotePerfThread.decodeAll(reply.json)?.let(PerfRender::threads)
                        else -> null
                    } ?: continue
                    out.line(line)
                }
                out.flush()
            }
        }
    }

    /** The newest --limit hangs after --since (5 unless given), each stack cut to --stack-frames (20; 0: all). */
    private fun hangs() {
        val limit = args.values["--limit"]?.let { args.limit } ?: DEFAULT_HANGS
        val frames = args.values["--stack-frames"]?.let { text ->
            text.toIntOrNull()?.takeIf { it >= 0 } ?: throw usageError("--stack-frames must be a whole number ≥ 0 (0: every frame), not '$text'")
        }?.takeIf { it > 0 } ?: if (args.values["--stack-frames"] != null) Int.MAX_VALUE else DEFAULT_STACK_FRAMES
        withPerf { perf ->
            val all = perf.snapshot(series = listOf("cpu"), points = 1, events = true, since = args.since, fullStacks = true)
                .filter { it.type == "perf.event" && it.json.str("kind") == "hang" }
            val lines = all.takeLast(limit)
            if (args.json) {
                lines.forEach { out.line(CliJson.write(CliJson.cutStacks(it.json, frames))) }
                if (all.size > lines.size) out.line(cutLine("hangs", lines.size, all.size))
            } else if (lines.isEmpty()) {
                out.line("no hangs" + if (args.since > 0) " after #${args.since}" else "")
            } else {
                if (all.size > lines.size) out.line("newest ${lines.size} of ${all.size} hangs (--limit ${all.size} for all)")
                lines.mapNotNull { RemotePerfEvent.decode(it.json) }.forEach { hang -> PerfRender.hang(hang, frames).forEach(out::line) }
            }
        }
    }

    /** `{"type":"cut",...}`: a `--json` list shows [shown] of [total] [what]. */
    private fun cutLine(what: String, shown: Int, total: Int): String =
        JsonWriter().beginObject().field("type", "cut").field("what", what).field("shown", shown).field("total", total).endObject().toString()

    /** Perf commands send nothing before `hello` was verified, and nothing at all to an app without perf (exit 4). */
    private inline fun withPerf(block: (PerfClient) -> Unit) = withBridge(request = null) { client -> block(PerfClient(client)) }

    /** Validated before connecting; bodies are read now, uploaded (inline or as blobs) once connected. */
    private fun addRule() {
        val parsed = RuleDraft.rule(args, ::readBody)
        withBridge(request = null) { client ->
            val rules = RuleClient(client)
            val draft = if (parsed.needsMatch) {
                // --from alone: match that request exactly, as the viewers' "Mock This Response".
                val from = args.values.getValue("--from").toLong()
                client.send(BridgeClient.request("get").field("id", from).endObject().toString())
                val detail = try {
                    client.reply().json
                } catch (e: CliException) {
                    if (e.exitCode == ExitCode.NOT_FOUND) throw CliException(ExitCode.NOT_FOUND, "transaction $from not found (hopi list shows what is retained)")
                    throw e
                }
                val method = detail.str("method")
                val url = detail.str("url")
                if (method == null || url == null) throw notReachable("the bridge sent a transaction without its method or URL")
                parsed.matchingExactly(method, url)
            } else {
                parsed
            }
            val reply = rules.add(draft.json(rules::body))
            val rule = RemoteRule.decode(reply.json) ?: throw notReachable("the bridge sent a malformed rule")
            out.line(if (args.json) reply.raw else Render.ruleLine(rule))
            out.flush()
            for (entry in rule.unsupported) printError(environment.stderr, "hopi: warning: ${visible(entry.toString())}")
        }
    }

    private fun listRules() {
        withRules { rules ->
            val listed = rules.list()
            if (args.json) {
                listed.forEach { out.line(it.raw) }
            } else if (listed.isEmpty()) {
                out.line("no rules")
            } else {
                Render.rulesTable(listed.mapNotNull { RemoteRule.decode(it.json) }).forEach(out::line)
            }
        }
    }

    /** Removes each id in order; the first that is missing stops with exit 3, after the ones before it. */
    private fun removeRules() {
        withRules { rules ->
            for (id in args.ids) {
                try {
                    rules.remove(id)
                } catch (e: CliException) {
                    if (e.exitCode == ExitCode.NOT_FOUND) throw CliException(ExitCode.NOT_FOUND, "rule $id not found (hopi rules ls shows the rules)")
                    throw e
                }
                out.line(if (args.json) okLine(id) else "removed #$id")
            }
        }
    }

    private fun clearRules() {
        withRules { rules ->
            val removed = rules.clear()
            out.line(if (args.json) JsonWriter().beginObject().field("type", "ok").field("removed", removed).endObject().toString() else "removed $removed rules")
        }
    }

    private fun updateRules(enabled: Boolean? = null, resetHits: Boolean = false) {
        withRules { rules ->
            for (id in args.ids) {
                val reply = try {
                    rules.update(id, enabled = enabled, resetHits = resetHits)
                } catch (e: CliException) {
                    if (e.exitCode == ExitCode.NOT_FOUND) throw CliException(ExitCode.NOT_FOUND, "rule $id not found (hopi rules ls shows the rules)")
                    throw e
                }
                val rule = RemoteRule.decode(reply.json) ?: throw notReachable("the bridge sent a malformed rule")
                out.line(if (args.json) reply.raw else Render.ruleLine(rule))
            }
        }
    }

    /** `rules set`: --times N or none (no limit), --priority N; checked before connecting. */
    private fun setRules() {
        val timesValue = args.values["--times"]
        val clearTimes = timesValue == "none"
        val times = if (timesValue == null || clearTimes) {
            null
        } else {
            timesValue.toIntOrNull()?.takeIf { it in 1..RuleLimits.MAX_TIMES }
                ?: throw usageError("--times must be 1..${RuleLimits.MAX_TIMES} or none")
        }
        val priority = args.values["--priority"]?.let { it.toIntOrNull() ?: throw usageError("--priority must be a whole number") }
        if (timesValue == null && priority == null) throw usageError("rules set needs --times N|none or --priority N")
        withRules { rules ->
            for (id in args.ids) {
                val reply = try {
                    rules.update(id, priority = priority, times = times, clearTimes = clearTimes)
                } catch (e: CliException) {
                    if (e.exitCode == ExitCode.NOT_FOUND) throw CliException(ExitCode.NOT_FOUND, "rule $id not found (hopi rules ls shows the rules)")
                    throw e
                }
                val rule = RemoteRule.decode(reply.json) ?: throw notReachable("the bridge sent a malformed rule")
                out.line(if (args.json) reply.raw else Render.ruleLine(rule))
            }
        }
    }

    /** `rules persist`: shows, or with --on or --off sets, whether the app saves its rules. */
    private fun persistRules() {
        val on = "--on" in args.switches
        val off = "--off" in args.switches
        if (on && off) throw usageError("rules persist takes --on or --off, not both")
        withRules { rules ->
            val reply = rules.persist(if (on) true else if (off) false else null)
            out.line(
                if (args.json) {
                    reply.raw
                } else if (reply.json.bool("enabled") == true) {
                    "rules and their bodies are saved across restarts"
                } else {
                    "rules are not saved or restored. Any previous file stays on disk. " +
                        "--on replaces it with current rules or deletes it if there are none."
                },
            )
        }
    }

    private fun okLine(id: Long) = JsonWriter().beginObject().field("type", "ok").field("removed", id).endObject().toString()

    /** `@file` (a host file), `@-` (stdin) or the literal text, as curl reads `--data`. */
    private fun readBody(value: String): ByteArray = when {
        value == "@-" -> environment.stdin.readAllBytes()
        value.startsWith("@") -> try {
            Files.readAllBytes(Paths.get(value.substring(1)))
        } catch (_: NoSuchFileException) {
            throw usageError("no such file: ${value.substring(1)}")
        } catch (e: IOException) {
            throw usageError("cannot read ${value.substring(1)}: ${e.message}")
        }
        else -> value.encodeToByteArray()
    }

    /** Rule commands send nothing before `hello` was verified: no request is pipelined with it. */
    private inline fun withRules(block: (RuleClient) -> Unit) = withBridge(request = null) { client -> block(RuleClient(client)) }

    private fun devices() {
        val targets = hostTargets()
        val lines = mutableListOf<List<String?>>()
        if (args.platform != Platform.Ios) {
            listOrNote("adb") { targets.androidDevices() }?.forEach {
                lines += listOf(Platform.Android.id, it.serial, it.state, it.model, null)
            }
        }
        if (args.platform != Platform.Android) {
            listOrNote("simctl") { targets.simulators() }?.forEach {
                lines += listOf(Platform.Ios.id, it.udid, "booted", it.name, it.os)
            }
            // After the simulators, so their lines keep their places.
            listOrNote("usbmuxd") { targets.usbIphones() }?.forEach {
                lines += listOf(Platform.Ios.id, it.udid, "usb", it.name, it.os)
            }
        }
        if (args.json) {
            lines.forEach { (platform, id, state, name, os) ->
                out.line(
                    JsonWriter().beginObject()
                        .field("type", "device")
                        .field("platform", platform)
                        .field("id", id)
                        .field("state", state)
                        .field("name", name)
                        .field("os", os)
                        .endObject()
                        .toString(),
                )
            }
        } else if (lines.isEmpty()) {
            out.line("no devices: start an emulator, connect a phone, or boot an iOS simulator")
        } else {
            val rows = lines.map { (platform, id, state, name, os) ->
                listOf(platform.orEmpty(), id.orEmpty(), state.orEmpty(), listOfNotNull(name, os?.let { "($it)" }).joinToString(" "))
            }
            Render.devices(rows).forEach(out::line)
        }
    }

    /** A tool that fails is noted on stderr, so the other platform's devices are still listed. */
    private fun <T> listOrNote(tool: String, list: () -> List<T>?): List<T>? = try {
        list()
    } catch (e: CliException) {
        printError(environment.stderr, "hopi: note: $tool: ${e.message}")
        null
    }

    private fun timeline() {
        val sources = timelineSources(args.values["--source"])
        val query = args.values["--grep"].orEmpty().trim()
        withBridge(request = null) { client ->
            val rows = mutableListOf<TimelineItem>()
            for (source in sources) {
                val capability = source.capability
                if (capability != null && client.hello.json.bool(capability) != true) {
                    note("${source.label} unavailable")
                    continue
                }
                val replies = when (source) {
                    TimelineSource.LOG -> LogsClient(client).list(limit = MAX_LIMIT)
                    TimelineSource.ANALYTICS -> EventsClient(client).list(limit = MAX_LIMIT)
                    TimelineSource.NETWORK -> {
                        client.send(listRequest(0))
                        summaries(client, null, MAX_LIMIT)
                    }
                }
                val first = replies.firstOrNull()?.json
                if (first != null) {
                    RemoteLogsStatus.decode(first)?.let(LogsRender::notice)?.let(::note)
                    RemoteAnalyticsStatus.decode(first)?.let(EventsRender::notice)?.let(::note)
                }
                var missingTime = 0
                for (reply in replies) {
                    if (source == TimelineSource.NETWORK && reply.json.long("startedAt") == null) missingTime++
                    source.item(reply.json, query)?.let(rows::add)
                }
                if (missingTime > 0) note("Skipped $missingTime requests without start times")
            }
            rows.sortWith(TimelineItem.order)
            rows.takeLast(args.limit).forEach { out.line(it.render(args.json)) }
        }
    }

    /** Filter and limit summaries first. Only an explicit response field needs a get. */
    private fun errors() {
        val filter = TransactionFilter.of(args)
        withBridge(listRequest(args.since)) { client ->
            val dropped = client.hello.json.long("dropped") ?: 0
            if (dropped > 0) printError(environment.stderr, BridgeSession.droppedNotice(dropped))
            for (summary in summaries(client, filter, args.limit)) {
                out.line(errorRow(summary.json, args.errorFields) { id ->
                    client.send(BridgeClient.request("get").field("id", id).endObject().toString())
                    try {
                        client.reply().json
                    } catch (e: CliException) {
                        if (e.exitCode != ExitCode.NOT_FOUND) throw e
                        null // Cleared or evicted after the list.
                    }
                })
            }
        }
    }

    /** The newest [CliArgs.limit] transactions above `--since`, paging through the bridge oldest first. */
    private fun list() {
        val filter = TransactionFilter.of(args)
        var kept = ArrayDeque<Reply>()
        var dropped = 0L
        withBridge(listRequest(args.since)) { client ->
            dropped = client.hello.json.long("dropped") ?: 0
            kept = summaries(client, filter, args.limit)
        }
        // Lost terminal writes leave transactions pending forever; say so, as tail's notice does.
        val notice = if (dropped > 0) BridgeSession.droppedNotice(dropped) else null
        if (args.json) {
            // On stderr: stdout holds transactions only, so `jq .id` reads every line.
            notice?.let { printError(environment.stderr, it) }
            kept.forEach { out.line(compact(it)) }
        } else {
            if (kept.isEmpty()) {
                out.line(if (filter != null) "no matching transactions" else "no transactions")
            } else if ("--brief" in args.switches) {
                kept.forEach { out.line(Render.brief(it.json)) }
            } else {
                Render.table(listOf(Render.SUMMARY_HEADER) + kept.map { Render.summaryCells(it.json) }).forEach(out::line)
            }
            if (notice != null) out.line(Render.droppedNotice(dropped))
        }
    }

    /** A bridge line for `--json`, without its null fields. */
    private fun compact(reply: Reply): String = CliJson.write(CliJson.withoutNulls(reply.json))

    /** The newest [limit] summaries above `--since` that pass [filter]; `list` was sent with the handshake. */
    private fun summaries(client: BridgeClient, filter: TransactionFilter?, limit: Int): ArrayDeque<Reply> =
        summaries(client, filter, limit) { it }

    private fun <T> summaries(client: BridgeClient, filter: TransactionFilter?, limit: Int, decode: (Reply) -> T): ArrayDeque<T> {
        val kept = ArrayDeque<T>()
        var after = args.since
        while (true) {
            var page = 0
            while (true) {
                val reply = client.reply()
                if (reply.type == "end") break
                if (reply.type != "transaction") throw notReachable("unexpected reply to list")
                val summary = decode(reply)
                page++
                after = reply.json.long("id")?.takeIf { it > after }
                    ?: throw notReachable("invalid transaction ID in list")
                if (filter != null && !filter.matches(reply.json)) continue
                kept.addLast(summary)
                if (kept.size > limit) kept.removeFirst()
            }
            if (page < MAX_LIMIT) return kept
            client.send(listRequest(after))
        }
    }

    /**
     * What the app holds now: the newest id, the oldest one still pending (null when none is), and
     * the ids after that one which have ended already. `list` from 0 was sent with the handshake.
     */
    private class Baseline(val newest: Long, val oldestPending: Long?, val endedAfterPending: Set<Long>)

    private fun baseline(client: BridgeClient): Baseline {
        var newest = 0L
        var oldestPending: Long? = null
        val ended = HashSet<Long>()
        while (true) {
            var page = 0
            while (true) {
                val reply = client.reply()
                if (reply.type == "end") break
                if (reply.type != "transaction") continue
                page++
                val id = reply.json.long("id") ?: continue
                newest = maxOf(newest, id)
                if (reply.json.str("state") == "pending") {
                    if (oldestPending == null) oldestPending = id
                } else if (oldestPending != null) {
                    ended += id
                }
            }
            if (page < MAX_LIMIT) return Baseline(newest, oldestPending, ended)
            client.send(listRequest(newest))
        }
    }

    /**
     * HAR 1.2 or NDJSON, as the viewers export: every retained transaction (or the newest --limit)
     * that passes the filters, each completed with `get` within the export budget. On stdout, or
     * in the --output file (what an agent should use: the bodies stay out of its context).
     */
    private fun export() {
        val format = when (val name = args.values["--format"] ?: "har") {
            "har" -> ExportFormat.Har
            "ndjson" -> ExportFormat.Ndjson
            else -> throw usageError("--format must be har or ndjson, not '$name'")
        }
        val output = args.values["--output"]?.let {
            if (it.isEmpty()) throw usageError("--output needs a path")
            Paths.get(it)
        }
        val filter = TransactionFilter.of(args)
        val limit = if (args.values["--limit"] != null) args.limit else MAX_LIMIT
        val result = withBridge(listRequest(args.since)) { client ->
            val transactions = summaries(client, filter, limit) {
                BridgeDecoder.summary(it.json, startedAtFallback = 0)
                    ?: throw notReachable("invalid transaction summary during export")
            }
            val fetch = { id: Long ->
                client.send(BridgeClient.request("get").field("id", id).endObject().toString())
                try {
                    BridgeDecoder.detail(client.reply().json)?.takeIf { it.id == id }
                        ?: throw notReachable("invalid detail for transaction $id during export")
                } catch (e: CliException) {
                    if (e.exitCode != ExitCode.NOT_FOUND) throw e
                    null
                }
            }
            // The bridge redacted every line already, as for curl.
            if (output == null) {
                SessionExport.write(format, transactions, Redactor.Disabled, out.writer(), fetch, creatorVersion = "hopi-cli")
            } else {
                val written = try {
                    writeExportFile(output, environment.host.shutdownHooks) { file ->
                        SessionExport.write(format, transactions, Redactor.Disabled, file, fetch, creatorVersion = "hopi-cli")
                    }
                } catch (e: IOException) {
                    throw usageError("cannot write $output: ${e.message}")
                }
                out.line(
                    if (args.json) {
                        JsonWriter().beginObject().field("type", "export").field("path", output.toString())
                            .field("transactions", written.transactions).field("withoutBodies", written.withoutBodies).endObject().toString()
                    } else {
                        "exported ${written.transactions} transactions to $output"
                    },
                )
                written
            }
        }
        if (result.withoutBodies > 0) {
            printError(environment.stderr, "hopi: note: ${result.withoutBodies} of ${result.transactions} exported without bodies: over the export budget or gone from the app")
        }
    }

    private fun listRequest(since: Long) =
        BridgeClient.request("list").field("since", since).field("limit", MAX_LIMIT).endObject().toString()

    /**
     * `mark`: the newest transaction id, for `wait --since` and `list --since` after an action.
     * Plain text is the number alone, so `N=$(hopi mark)` needs no jq.
     */
    private fun mark() {
        val newest = withBridge(listRequest(0)) { client -> baseline(client).newest }
        out.line(if (args.json) JsonWriter().beginObject().field("type", "mark").field("since", newest).endObject().toString() else newest.toString())
    }

    /**
     * New transactions as they happen (all retained ones too with --since 0), until interrupted,
     * until the app goes away, after --max lines or at the end of --duration (exit 0 for both).
     */
    private fun tail() {
        val filter = TransactionFilter.of(args)
        val full = "--full-bodies" in args.switches
        val max = args.values["--max"]?.let { positive(it, "--max") }
        val stopAt = args.values["--duration"]?.let { System.nanoTime() + tailDuration(it) * 1_000_000 }
        val explicit = args.values["--since"] != null
        fun tailRequest(since: Long) = BridgeClient.request("tail").field("since", since).endObject().toString()
        // With --since and no --full-bodies, tail goes out with the handshake, as before.
        val pipelined = when {
            !explicit -> listRequest(0)
            full -> null
            else -> tailRequest(args.since)
        }
        withBridge(pipelined) { client ->
            // Without --since, only what ends from now on: the backlog would fill an agent's context.
            val since = if (explicit) args.since else baseline(client).newest
            val request = tailRequest(since)
            if (full) {
                // An app whose hello does not offer it never gets the command, as in the viewers.
                if (client.hello.json.bool("fullBodies") != true) {
                    throw CliException(ExitCode.UNSUPPORTED, "this app's Hopi does not offer full bodies (an older version): tail without --full-bodies")
                }
                client.sendLines(BridgeClient.request("capture.set").field("fullBodies", true).endObject().toString() + "\n" + request + "\n")
                // capture.set's answer comes before the stream; an error reply is reported, not skipped.
                val ack = client.reply()
                if (ack.type != "capture" || ack.json.bool("fullBodies") != true) {
                    throw CliException(ExitCode.UNSUPPORTED, "the app did not keep full bodies for this connection")
                }
            } else if (!explicit) {
                client.send(request)
            }
            client.waitForever()
            if (!args.json) {
                out.line(Render.tailRow(Render.SUMMARY_HEADER))
                out.flush()
            }
            var shown = 0
            while (max == null || shown < max) {
                val reply = nextUntil(stopAt) { client.reply(closedMessage = "the app closed the bridge connection (app stopped?)") } ?: return@withBridge
                when {
                    reply.type == "transaction" && filter != null && !filter.matches(reply.json) -> continue
                    args.json -> out.line(compact(reply))
                    reply.type == "transaction" -> out.line(Render.tailRow(Render.summaryCells(reply.json)))
                    reply.type == "notice" -> out.line(Render.droppedNotice(reply.json.long("dropped") ?: 0))
                    else -> continue
                }
                if (reply.type == "transaction") shown++
                out.flush()
            }
        }
    }

    /** The next line, or null once [stopAt] (a [System.nanoTime]) passes; with no [stopAt], waits as long as it takes. */
    private inline fun nextUntil(stopAt: Long?, read: () -> Reply): Reply? {
        if (stopAt == null) return read()
        val left = (stopAt - System.nanoTime() + 999_999) / 1_000_000
        if (left <= 0) return null
        socketTimeout?.invoke(left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return try {
            read()
        } catch (_: BridgeTimeoutException) {
            null
        } catch (e: CliException) {
            if (System.nanoTime() >= stopAt) null else throw e
        }
    }

    /** Set by [withBridge] to the open client's [BridgeClient.readTimeout]. */
    private var socketTimeout: ((Int) -> Unit)? = null

    private fun positive(text: String, flag: String): Int =
        text.toIntOrNull()?.takeIf { it >= 1 } ?: throw usageError("$flag must be a whole number ≥ 1, not '$text'")

    /** `--duration`: 500ms, 30s, 2m; at most an hour. */
    private fun tailDuration(text: String): Long =
        PerfArgs.duration(text, "--duration").takeIf { it in 1..3_600_000 } ?: throw usageError("--duration must be 1ms..60m")

    private fun get() {
        val part = args.values["--body"]?.also {
            if (it != "request" && it != "response") throw usageError("--body must be request or response, not '$it'")
            if (args.json) throw usageError("--body prints raw bytes: leave out --json")
        }
        val headersOnly = "--headers-only" in args.switches
        if (headersOnly && part != null) throw usageError("--headers-only and --body exclude each other")
        if (headersOnly && args.values["--max-body"] != null) throw usageError("--headers-only and --max-body exclude each other")
        // Null: the whole body. --body writes it whole unless --max-body says otherwise.
        val maxBody: Long? = when {
            headersOnly -> 0
            args.values["--max-body"] != null -> byteCount(args.values.getValue("--max-body")).takeIf { it > 0 }
            part != null -> null
            else -> DEFAULT_MAX_BODY
        }
        val detail = fetch()
        if (part == null) {
            if (args.json) {
                val json = if (maxBody == null) detail.json else CliJson.cutBodies(detail.json, maxBody)
                out.line(CliJson.write(CliJson.withoutNulls(json)))
            } else {
                out.line(Render.detail(detail.json, maxBody))
            }
            return
        }
        val body = ((detail.json[part] as? JsonObject)?.get("body") as? JsonObject)?.let(Render::capturedBody)
            ?: throw CliException(ExitCode.NOT_FOUND, "transaction ${args.id} has no $part body")
        body.skippedReason?.let { throw CliException(ExitCode.NOT_FOUND, "the $part body was not captured: ${visible(it)}") }
        if (body.truncated) {
            printError(environment.stderr, "hopi: note: the $part body is truncated: ${body.bytes.size} of ${body.totalBytes ?: "unknown"} bytes captured (tail --full-bodies keeps whole ones)")
        }
        if (maxBody != null && body.bytes.size > maxBody) {
            printError(environment.stderr, "hopi: note: showing $maxBody of ${body.bytes.size} bytes (--max-body)")
            out.bytes(body.bytes.copyOf(maxBody.toInt()))
        } else {
            out.bytes(body.bytes)
        }
    }

    /** `--max-body`: bytes, or with a k or m suffix (64k); 0 means the whole body. */
    private fun byteCount(text: String): Long {
        val match = Regex("""(\d+)([kKmM]?)""").matchEntire(text) ?: throw usageError("--max-body takes bytes, 64k or 1m (0: the whole body), not '$text'")
        val unit = when (match.groupValues[2].lowercase()) {
            "k" -> 1024L
            "m" -> 1024L * 1024
            else -> 1L
        }
        return match.groupValues[1].toLongOrNull()?.times(unit)?.takeIf { it in 0..Int.MAX_VALUE } ?: throw usageError("--max-body is too large: '$text'")
    }

    /**
     * Blocks until a transaction that passes the filters ends (complete or failed), prints it and
     * exits 0; exit 6 when --timeout passes first. With --since (from `hopi mark`) any later one
     * counts, ended already or not: the safe form. Without it, the ones that end after it connects,
     * including those already in flight then; stderr says when it listens.
     */
    private fun waitFor() {
        val timeoutMs = args.values["--timeout"]?.let(::waitTimeout) ?: 30_000L
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        val filter = TransactionFilter.of(args)
        val explicit = args.values["--since"] != null
        withBridge(if (explicit) null else listRequest(0)) { client ->
            // In flight when it connects counts (the tap may have come first); ended before it does not.
            val start = if (explicit) null else baseline(client)
            val since = if (start == null) args.since else start.oldestPending?.let { it - 1 } ?: start.newest
            val endedBefore = start?.endedAfterPending.orEmpty()
            client.send(BridgeClient.request("tail").field("since", since).endObject().toString())
            printError(
                environment.stderr,
                if (args.json) JsonWriter().beginObject().field("type", "waiting").field("since", since).endObject().toString() else "hopi: waiting for a transaction after #$since",
            )
            while (true) {
                val reply = nextUntil(deadline) { client.reply(closedMessage = "the app closed the bridge connection (app stopped?)") } ?: throw timedOut(timeoutMs)
                if (reply.type != "transaction" || reply.json.str("state") == "pending") continue
                if (reply.json.long("id") in endedBefore) continue
                if (filter != null && !filter.matches(reply.json)) continue
                out.line(if (args.json) compact(reply) else Render.table(listOf(Render.SUMMARY_HEADER, Render.summaryCells(reply.json))).joinToString("\n"))
                return@withBridge
            }
        }
    }

    private fun timedOut(timeoutMs: Long) =
        CliException(ExitCode.TIMEOUT, "no matching transaction ended within ${timeoutMs / 1000.0}s".replace(".0s", "s"))

    /** 500ms, 30s, 2m; at most an hour. */
    private fun waitTimeout(text: String): Long {
        val ms = when {
            text.endsWith("ms") -> text.dropLast(2).toLongOrNull()
            text.endsWith("s") -> text.dropLast(1).toLongOrNull()?.times(1000)
            text.endsWith("m") -> text.dropLast(1).toLongOrNull()?.times(60_000)
            else -> null
        }
        if (ms == null || ms !in 1..3_600_000) throw usageError("--timeout takes 500ms, 30s or 2m (at most 60m), not '$text'")
        return ms
    }

    private fun curl() {
        // The bridge redacted the detail already; redacting again would hide what the app chose to show.
        val command = toCurl(Render.requestOf(fetch().json), Redactor.Disabled)
        val shown = visible(command, multiline = true)
        if (shown != command) out.line(CONTROL_CHARACTERS_WARNING)
        out.line(shown)
    }

    private fun getRequest(): String {
        val request = BridgeClient.request("get").field("id", args.id)
        if (args.command == Command.Curl) request.field("omitResponseBody", true)
        return request.endObject().toString()
    }

    private fun fetch(): Reply = withBridge(getRequest()) { client ->
        val reply = try {
            client.reply()
        } catch (e: CliException) {
            if (e.exitCode != ExitCode.NOT_FOUND) throw e
            throw CliException(
                ExitCode.NOT_FOUND,
                "transaction ${args.id} not found: cleared, evicted, or never recorded (hopi list shows what is retained)",
            )
        }
        if (reply.type != "transaction") throw notReachable("unexpected reply from the bridge: ${reply.type?.let(::visible)}")
        if (reply.json.long("id") != args.id) throw notReachable("unexpected transaction ID in get")
        reply
    }

    private fun clear() {
        withBridge(request = null) { client ->
            // Sent only after hello confirmed the app: clearing the wrong one cannot be undone.
            client.send(BridgeClient.request("clear").endObject().toString())
            val reply = client.reply()
            if (reply.type != "ok") throw notReachable("unexpected reply from the bridge: ${reply.type?.let(::visible)}")
            out.line(if (args.json) reply.raw else "cleared")
        }
    }

    private fun apps() {
        val targets = hostTargets()
        val found = targets.apps(args.platform, args.device)
        // Exit 2, as every command that finds no app: an agent tests the exit code, not the text.
        if (found.isEmpty()) targets.apksimRefusal(args.platform, args.device)?.let { throw notReachable(it) }
        if (found.isEmpty()) throw notReachable("$NO_APPS; an iPhone on USB is not listed: pass its --device and --app")
        if (args.json) {
            found.forEach { out.line(appLine(it)) }
        } else {
            Render.apps(found.map { listOf(it.app, it.platform.id, it.device ?: it.bridgeFile.toString(), it.deviceName) }).forEach(out::line)
        }
    }

    /**
     * The endpoint the command line names; without --app (and no --bridge-file), the only app
     * [Targets.apps] finds, narrowed by --platform and --device. A JVM app without --bridge-file is
     * found the same way, by --app when given. Several or none stop with the list.
     */
    private fun openTarget(): BridgeEndpoint {
        val targets = hostTargets()
        if (args.bridgeFile != null || args.app != null && args.platform != Platform.Jvm) return targets.open(args)
        val found = targets.apps(args.platform, args.device).filter { args.app == null || it.app == args.app }
        val app = when (found.size) {
            1 -> found[0]
            0 -> throw notReachable(targets.apksimRefusal(args.platform, args.device) ?: "${args.command.wireName}: $NO_APPS; an iPhone on USB needs --app")
            else -> throw AmbiguousTargetException(
                found,
                "several apps have a Hopi bridge, pass one: " +
                    found.joinToString("; ") { "--app ${it.app} " + if (it.bridgeFile != null) "--bridge-file ${it.bridgeFile}" else "--platform ${it.platform.id} --device ${it.device}" },
            )
        }
        return targets.open(app.platform, app.app, app.device, app.bridgeFile)
    }

    /** Host trust for a detected APKSim device is on unless --no-trust-host-simulator (docs/APKSIM.md). */
    private fun hostTargets(): Targets = Targets(environment.host, trustHostSimulator = NO_HOST_TRUST !in args.switches)

    private inline fun <T> withBridge(request: String?, block: (BridgeClient) -> T): T =
        openTarget().use { endpoint ->
            BridgeClient.connect(endpoint, environment.readTimeoutMs).use { client ->
                socketTimeout = client::readTimeout
                client.handshake(request)
                block(client)
            }
        }
}
