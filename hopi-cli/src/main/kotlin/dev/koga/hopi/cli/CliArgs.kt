package dev.koga.hopi.cli

import dev.koga.hopi.connect.Platform
import dev.koga.hopi.connect.TargetIds
import dev.koga.hopi.connect.usageError
import java.nio.file.Path
import java.nio.file.Paths

private fun parsePlatform(value: String): Platform =
    Platform.entries.firstOrNull { it.id == value } ?: throw usageError("--platform must be android, ios or jvm, not '$value'")

/** How many positional ids a command takes. */
internal enum class Ids { NONE, ONE, MANY }

internal enum class Command(val wireName: String, val ids: Ids, val flags: Set<String>) {
    Devices("devices", Ids.NONE, setOf("--json", "--platform")),
    Apps("apps", Ids.NONE, setOf("--json", "--platform", "--device", "--no-trust-host-simulator")),
    Diagnose("diagnose", Ids.NONE, TARGET_FLAGS + "--json"),
    Timeline("timeline", Ids.NONE, TARGET_FLAGS + setOf("--json", "--limit", "--source", "--grep")),
    List("list", Ids.NONE, TARGET_FLAGS + FILTER_FLAGS + setOf("--json", "--brief", "--limit", "--since")),
    Errors("errors", Ids.NONE, TARGET_FLAGS + FILTER_FLAGS + setOf("--json", "--fields", "--limit", "--since")),
    Tail("tail", Ids.NONE, TARGET_FLAGS + FILTER_FLAGS + setOf("--json", "--since", "--full-bodies", "--max", "--duration")),
    Get("get", Ids.ONE, TARGET_FLAGS + setOf("--json", "--body", "--max-body", "--headers-only")),
    Wait("wait", Ids.NONE, TARGET_FLAGS + FILTER_FLAGS + setOf("--json", "--since", "--timeout")),
    Curl("curl", Ids.ONE, TARGET_FLAGS),
    Clear("clear", Ids.NONE, TARGET_FLAGS + "--json"),
    Export("export", Ids.NONE, TARGET_FLAGS + FILTER_FLAGS + setOf("--format", "--limit", "--since", "--output")),
    Viewer("viewer", Ids.NONE, setOf("--app", "--platform", "--device", "--no-trust-host-simulator")),
    Mark("mark", Ids.NONE, TARGET_FLAGS + "--json"),
    MockAdd("mock add", Ids.NONE, RULE_FLAGS + setOf("--status", "--header", "--body", "--from", "--delay")),
    FailAdd("fail add", Ids.NONE, RULE_FLAGS + setOf("--with", "--after")),
    DelayAdd("delay add", Ids.NONE, RULE_FLAGS + setOf("--before-request", "--before-response")),
    EditAdd(
        "edit add",
        Ids.NONE,
        RULE_FLAGS + REQUEST_EDIT_FLAGS + setOf("--allow-other-origin", "--status", "--set-response-header", "--add-response-header", "--remove-response-header", "--response-body"),
    ),
    RulesLs("rules ls", Ids.NONE, TARGET_FLAGS + "--json"),
    RulesRm("rules rm", Ids.MANY, TARGET_FLAGS + "--json"),
    RulesClear("rules clear", Ids.NONE, TARGET_FLAGS + "--json"),
    RulesEnable("rules enable", Ids.MANY, TARGET_FLAGS + "--json"),
    RulesDisable("rules disable", Ids.MANY, TARGET_FLAGS + "--json"),
    RulesReset("rules reset", Ids.MANY, TARGET_FLAGS + "--json"),
    RulesPersist("rules persist", Ids.NONE, TARGET_FLAGS + setOf("--json", "--on", "--off")),
    RulesSet("rules set", Ids.MANY, TARGET_FLAGS + setOf("--json", "--times", "--priority")),
    PerfStart("perf start", Ids.NONE, TARGET_FLAGS + MONITOR_FLAGS + setOf("--json", "--hang-ms", "--interval", "--for", "--no-expiry")),
    PerfStop("perf stop", Ids.NONE, TARGET_FLAGS + MONITOR_FLAGS + "--json"),
    PerfStatus("perf status", Ids.NONE, TARGET_FLAGS + "--json"),
    PerfSnapshot("perf snapshot", Ids.NONE, TARGET_FLAGS + setOf("--json", "--threads", "--pss", "--since", "--events")),
    PerfTail("perf tail", Ids.NONE, TARGET_FLAGS + setOf("--json", "--since", "--samples", "--fps", "--threads", "--start", "--max", "--duration")),
    Hangs("hangs", Ids.NONE, TARGET_FLAGS + setOf("--json", "--since", "--limit", "--stack-frames")),
    A11yAudit("a11y", Ids.NONE, TARGET_FLAGS + "--json"),
    A11yTree("a11y tree", Ids.NONE, TARGET_FLAGS + "--json"),
    Events("events", Ids.NONE, TARGET_FLAGS + EVENT_FILTER_FLAGS + setOf("--json", "--since", "--limit")),
    EventsTail("events tail", Ids.NONE, TARGET_FLAGS + EVENT_FILTER_FLAGS + setOf("--json", "--since", "--max", "--duration")),
    EventsGet("events get", Ids.ONE, TARGET_FLAGS + "--json"),
    EventsClear("events clear", Ids.NONE, TARGET_FLAGS + "--json"),
    Logs("logs", Ids.NONE, TARGET_FLAGS + LOG_FILTER_FLAGS + setOf("--json", "--since", "--limit")),
    LogsTail("logs tail", Ids.NONE, TARGET_FLAGS + LOG_FILTER_FLAGS + setOf("--json", "--since", "--max", "--duration")),
    LogsGet("logs get", Ids.ONE, TARGET_FLAGS + "--json"),
    LogsClear("logs clear", Ids.NONE, TARGET_FLAGS + "--json"),
    ;

    val takesId: Boolean get() = ids != Ids.NONE

    /** A command that changes or reads the app's rules: write lines go out only after `hello` was verified. */
    val isRuleCommand: Boolean get() = ordinal in MockAdd.ordinal..RulesSet.ordinal

    /** A perf command (docs/design/perf-monitors.md, "CLI"): sent only after `hello` was verified, like the rules. */
    val isPerfCommand: Boolean get() = ordinal in PerfStart.ordinal..Hangs.ordinal

    /** An analytics command (`hopi events`): its ids are event seqs and its --since is one too. */
    val isEventCommand: Boolean get() = ordinal in Events.ordinal..EventsClear.ordinal

    /** A log command (`hopi logs`): its ids are entry seqs and its --since is one too. */
    val isLogCommand: Boolean get() = ordinal in Logs.ordinal..LogsClear.ordinal

    val isAdd: Boolean get() = this == MockAdd || this == FailAdd || this == DelayAdd || this == EditAdd
}

/** The nouns whose commands are two words (`mock add`, `rules ls`). */
private val NOUNS = setOf("mock", "fail", "delay", "edit", "rules", "perf")

/** `hopi events tail|get|clear`; a bare `hopi events` lists. */
private val EVENT_SUBCOMMANDS = setOf("tail", "get", "clear")

/** `hopi logs tail|get|clear`; a bare `hopi logs` lists. */
private val LOG_SUBCOMMANDS = setOf("tail", "get", "clear")

/** Flags that may be given more than once; their values are kept in order. */
internal val REPEATABLE: Set<String> = setOf(
    "--header", "--query", "--match-header", "--set-query", "--remove-query", "--set-header", "--add-header",
    "--remove-header", "--set-response-header", "--add-response-header", "--remove-response-header",
)

/** Flags without a value. */
private val SWITCHES = setOf(
    "--brief",
    "--json", "--no-trust-host-simulator", "--disabled", "--allow-other-origin", "--full-bodies", "--headers-only", "--frames", "--hangs", "--cpu", "--memory", "--no-expiry", "--threads", "--pss", "--samples", "--fps", "--on", "--off",
)

/** `perf start` and `perf stop`: one switch per monitor, named as on the wire. */
private val MONITOR_FLAGS: Set<String> get() = setOf("--frames", "--hangs", "--cpu", "--memory")

private val RULE_FLAGS: Set<String>
    get() = TARGET_FLAGS + setOf("--json", "--match", "--query", "--match-header", "--times", "--priority", "--source", "--label", "--disabled")

private val REQUEST_EDIT_FLAGS: Set<String>
    get() = setOf(
        "--method", "--host", "--port", "--path", "--set-query", "--remove-query", "--set-header", "--add-header", "--remove-header", "--body",
    )

private val TARGET_FLAGS: Set<String> get() = setOf("--app", "--platform", "--device", "--bridge-file", "--no-trust-host-simulator")

/** `hopi events`: an exact provider and an exact event name (docs/design/analytics-debugger.md). */
private val EVENT_FILTER_FLAGS: Set<String> get() = setOf("--provider", "--name")

/** `hopi logs`: a lowest level, an exact tag, and text to find (docs/design/logs-viewer.md). */
private val LOG_FILTER_FLAGS: Set<String> get() = setOf("--level", "--tag", "--grep")

/** Network filters applied by [TransactionFilter]. */
private val FILTER_FLAGS: Set<String> get() = setOf("--url", "--method", "--status")

internal val DEFAULT_ERROR_FIELDS = listOf("id", "method", "url", "status", "state")
private val ERROR_FIELDS = DEFAULT_ERROR_FIELDS + listOf("error", "rule")

private fun parseErrorFields(value: String): List<String> {
    val fields = value.split(',').map {
        when (val name = it.trim()) {
            "response.error" -> "error"
            else -> name
        }
    }
    if (fields.any { it !in ERROR_FIELDS }) throw usageError("--fields takes a comma-separated list of ${ERROR_FIELDS.joinToString()}")
    if (fields.distinct().size != fields.size) throw usageError("--fields cannot repeat a field")
    return fields
}

/** A parsed command line. [platform] is null when it is to be inferred from the attached targets. */
internal class CliArgs(
    val command: Command,
    val app: String?,
    val platform: Platform?,
    val device: String?,
    val bridgeFile: Path?,
    val json: Boolean,
    val limit: Int,
    val since: Long,
    val id: Long,
    /** Every positional id, for the commands that take several (`rules rm 3 4`). */
    val ids: kotlin.collections.List<Long> = if (id > 0) listOf(id) else emptyList(),
    /** The other single-valued flags, by name (`--status` → `500`). */
    val values: Map<String, String> = emptyMap(),
    /** The repeatable flags' values, in order. */
    val lists: Map<String, kotlin.collections.List<String>> = emptyMap(),
    /** The switches given (`--disabled`). */
    val switches: Set<String> = emptySet(),
) {
    val errorFields: List<String> = values["--fields"]?.let(::parseErrorFields) ?: DEFAULT_ERROR_FIELDS
}

internal sealed interface Invocation {
    class Help(val topic: String? = null) : Invocation

    class Run(val args: CliArgs) : Invocation
}

internal const val DEFAULT_LIMIT: Int = 20
internal const val MAX_LIMIT: Int = 10_000

private val HELP = setOf("-h", "--help")

/** The `--app` pattern (see [TargetIds]). */
private val APP_ID = TargetIds.APP

private val DEVICE_ID = TargetIds.DEVICE

internal fun parseInvocation(argv: kotlin.collections.List<String>): Invocation {
    // Only in a flag's place: `--label -h` is a label, not a request for help.
    if (argv.isEmpty() || argv[0] in HELP || argv[0] == "help" && argv.size == 1) return Invocation.Help()
    // `a11y` is a command on its own and the noun of `a11y tree`.
    val eventsSub = argv[0] == "events" && argv.getOrNull(1) in EVENT_SUBCOMMANDS
    val logsSub = argv[0] == "logs" && argv.getOrNull(1) in LOG_SUBCOMMANDS
    val twoWords = argv[0] in NOUNS || eventsSub || logsSub || argv[0] == "a11y" && argv.getOrNull(1) == "tree"
    if (twoWords && argv.getOrNull(1) in HELP) return Invocation.Help(argv[0])
    val name = if (twoWords) argv[0] + " " + (argv.getOrNull(1) ?: throw usageError("${argv[0]} needs a subcommand")) else argv[0]
    val command = Command.entries.firstOrNull { it.wireName == name }
        ?: throw usageError("unknown command '$name'")
    val values = HashMap<String, String>()
    val lists = HashMap<String, MutableList<String>>()
    val switches = HashSet<String>()
    var json = command == Command.Errors
    val positional = ArrayList<String>()
    var i = if (twoWords) 2 else 1
    while (i < argv.size) {
        val arg = argv[i++]
        if (arg in HELP) return Invocation.Help(command.wireName)
        if (!arg.startsWith("--")) {
            if (command.ids == Ids.NONE || command.ids == Ids.ONE && positional.isNotEmpty()) {
                throw usageError("unexpected argument '$arg' for ${command.wireName}")
            }
            positional += arg
            continue
        }
        val flag = arg.substringBefore('=')
        if (flag !in command.flags) throw usageError("${command.wireName} does not take $flag")
        if (flag in SWITCHES) {
            if (arg.contains('=')) throw usageError("$flag takes no value")
            if (flag == "--json") json = true else switches += flag
            continue
        }
        val value = if (arg.contains('=')) {
            arg.substringAfter('=')
        } else {
            if (i >= argv.size) throw usageError("$flag needs a value")
            argv[i++]
        }
        if (flag in REPEATABLE) {
            lists.getOrPut(flag) { ArrayList() } += value
        } else if (values.put(flag, value) != null) {
            throw usageError("$flag given twice")
        }
    }

    if (command == Command.Diagnose && !json) throw MissingDiagnosticJson()
    if (json && "--brief" in switches) throw usageError("list takes --brief or --json, not both")
    val bridgeFile = values["--bridge-file"]?.let {
        if (it.isEmpty()) throw usageError("--bridge-file needs a path")
        Paths.get(it)
    }
    val platform = values["--platform"]?.let(::parsePlatform) ?: if (bridgeFile != null) Platform.Jvm else null
    if (command == Command.Devices && platform == Platform.Jvm) throw usageError("devices lists android and ios targets only")
    if (bridgeFile != null && platform != Platform.Jvm) throw usageError("--bridge-file is only for --platform jvm")
    val device = values["--device"]?.also {
        if (platform == Platform.Jvm) throw usageError("--device does not apply to --platform jvm")
        if (!DEVICE_ID.matches(it)) throw usageError("--device '$it' is not an adb serial or simulator UDID")
    }
    val app = values["--app"]?.also {
        if (!APP_ID.matches(it)) throw usageError("--app '$it' is not an application id, bundle id or process name")
    }
    val limit = values["--limit"]?.let {
        it.toIntOrNull()?.takeIf { n -> n in 1..MAX_LIMIT } ?: throw usageError("--limit must be 1..$MAX_LIMIT")
    } ?: DEFAULT_LIMIT
    val since = values["--since"]?.let {
        it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: throw usageError(
            when {
                command.isPerfCommand -> "--since must be a perf event seq ≥ 0"
                command.isEventCommand -> "--since must be an event seq ≥ 0"
                command.isLogCommand -> "--since must be a log seq ≥ 0"
                else -> "--since must be a transaction id ≥ 0"
            },
        )
    } ?: 0L
    val ids = positional.map { raw ->
        raw.toLongOrNull()?.takeIf { it >= 1 } ?: throw usageError(
            when {
                command.isRuleCommand -> "rule id must be a number ≥ 1, not '$raw'"
                command.isEventCommand -> "event seq must be a number ≥ 1, not '$raw'"
                command.isLogCommand -> "log seq must be a number ≥ 1, not '$raw'"
                else -> "transaction id must be a number ≥ 1, not '$raw'"
            },
        )
    }
    if (command.takesId && ids.isEmpty()) {
        throw usageError(
            if (command.isEventCommand) "${command.wireName} needs an event seq (hopi events lists them)"
            else if (command.isLogCommand) "${command.wireName} needs a log seq (hopi logs lists them)"
            else "${command.wireName} needs a ${if (command.ids == Ids.MANY) "rule id" else "transaction id"}",
        )
    }
    if (command.isAdd && values["--match"] == null && !(command == Command.MockAdd && values["--from"] != null)) {
        throw usageError("${command.wireName} needs --match '<METHODS> <URL-PATTERN>'" + if (command == Command.MockAdd) " (or --from <id> alone)" else "")
    }
    return Invocation.Run(
        CliArgs(command, app, platform, device, bridgeFile, json, limit, since, ids.firstOrNull() ?: 0L, ids, values, lists, switches),
    )
}
