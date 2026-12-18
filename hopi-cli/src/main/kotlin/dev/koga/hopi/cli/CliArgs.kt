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
    List("list", Ids.NONE, TARGET_FLAGS + FILTER_FLAGS + setOf("--json", "--limit", "--since")),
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

/** `list` and `tail`: see [TransactionFilter]. */
private val FILTER_FLAGS: Set<String> get() = setOf("--url", "--method", "--status")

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
)

internal sealed interface Invocation {
    object Help : Invocation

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
    if (argv.isEmpty() || argv[0] in HELP || argv[0] == "help" && argv.size == 1) return Invocation.Help
    // `a11y` is a command on its own and the noun of `a11y tree`.
    val eventsSub = argv[0] == "events" && argv.getOrNull(1) in EVENT_SUBCOMMANDS
    val logsSub = argv[0] == "logs" && argv.getOrNull(1) in LOG_SUBCOMMANDS
    val twoWords = argv[0] in NOUNS || eventsSub || logsSub || argv[0] == "a11y" && argv.getOrNull(1) == "tree"
    if (twoWords && argv.getOrNull(1) in HELP) return Invocation.Help
    val name = if (twoWords) argv[0] + " " + (argv.getOrNull(1) ?: throw usageError("${argv[0]} needs a subcommand")) else argv[0]
    val command = Command.entries.firstOrNull { it.wireName == name }
        ?: throw usageError("unknown command '$name'")
    val values = HashMap<String, String>()
    val lists = HashMap<String, MutableList<String>>()
    val switches = HashSet<String>()
    var json = false
    val positional = ArrayList<String>()
    var i = if (twoWords) 2 else 1
    while (i < argv.size) {
        val arg = argv[i++]
        if (arg in HELP) return Invocation.Help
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

    if (command == Command.Diagnose && !json) throw usageError("diagnose requires --json")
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

internal val USAGE_TEXT: String = """
    |Usage: hopi <command> [options]
    |
    |Reads what Hopi records in a running app (HTTP traffic, rules, performance) and drives its
    |rules and monitors. A debug build serves it unless the app set agentBridge = false.
    |
    |Commands:
    |  devices                 list reachable targets: adb devices, booted iOS simulators, iPhones on USB
    |  apps                    list the apps whose Hopi bridge answers (Android, simulators, JVM),
    |                          with the --platform, --device and --app that reach each
    |  diagnose --json         bounded failure counts and references for one session
    |  timeline [--source log,network,analytics] [--grep TEXT] [--limit N] [--json]
    |                          newest matching session rows, oldest first (time does not imply cause)
    |                          --grep searches the displayed summary only (level, method/status,
    |                          provider/event name), ignoring case
    |  list                    the newest transactions (--limit, default $DEFAULT_LIMIT), oldest first
    |  mark                    the newest transaction id, for --since: N=$(hopi mark), act, hopi wait --since ${'$'}N
    |  wait [--timeout 30s]    until a transaction passing --url, --method, --status ends, then print it
    |                          (exit 6 at the timeout); --since N: any after N, ended already or not;
    |                          else the ones that end after it connects (stderr says when)
    |  tail [--full-bodies]    transactions as they end, until interrupted, --max N lines or --duration D;
    |                          --since N replays the retained ones after N first (0: all); with
    |                          --full-bodies, requests that start while it runs keep whole bodies
    |                          (8 to 64 MB, by the app's memory), for hopi get while tail runs
    |  get <id>                one transaction: overview, headers, each body cut to --max-body
    |                          (default 8k; 0: whole), or --headers-only
    |  get <id> --body request|response   that body's bytes alone, whole, for jq or a file
    |                          (exit 3 when there is none)
    |  curl <id>               the request as a cURL command
    |  clear                   drop every recorded transaction
    |  export [--format har|ndjson] [--output FILE]   every retained transaction (or the newest
    |                          --limit) with headers and bodies, to FILE or stdout: HAR 1.2 (default)
    |                          or one get --json line each
    |  viewer                  open the macOS viewer (Hopi.app); with --app it connects to that app
    |
    |Rules (a debug build keeps them across restarts, bodies included; see rules persist):
    |  mock add  --match M --status N [--header 'K: V']... [--body B] [--from <id>] [--delay D]
    |  mock add  --from <id> [--status N] ...   that request's response, matching its method and
    |            URL exactly (any query) when --match is left out
    |  fail add  --match M --with timeout|reset|unknown-host|cancel [--after D]
    |  delay add --match M [--before-request D] [--before-response D]
    |  edit add  --match M [--method X] [--host H --port N --allow-other-origin] [--path P] [--set-query k=v]...
    |            [--remove-query k]... [--set-header 'K: V']... [--add-header 'K: V']...
    |            [--remove-header K]... [--body B] [--status N] [--set-response-header 'K: V']...
    |            [--add-response-header 'K: V']... [--remove-response-header K]... [--response-body B]
    |  rules ls | rm <id>... | clear | enable <id>... | disable <id>... | reset <id>...
    |  rules set <id>... [--times N|none] [--priority N]   change a rule's limit (none: no limit) or priority
    |  rules persist [--on|--off]   whether the app saves its rules and their bodies (which can hold
    |            tokens or personal data) across restarts; on by default. --off stops saving and
    |            leaves the saved file unread
    |
    |  M is '[METHODS ]URL-PATTERN': GET or GET|POST or *, then [scheme://]host[:port]path[?query];
    |  in a host * matches any run, in a path * one segment and ** any; ?page=2&debug&!trace adds
    |  query predicates. Every add also takes --query, --match-header 'K: glob', --times N,
    |  --priority N, --source ktor,okhttp,urlconnection,urlsession, --label TEXT and --disabled.
    |  --host and --port send the matched requests elsewhere (credentials stay behind): they need
    |  --allow-other-origin, which an AI agent adds only once its user has agreed.
    |  B is @file, @- (stdin) or the text itself. D is a duration: 500ms, 2s (at most 120s).
    |
    |Performance (the app needs hopi-perf; every monitor is off until started):
    |  perf start    [--frames] [--hangs [--hang-ms 250]] [--cpu] [--memory] [--interval 1s]
    |                [--for 10m | --no-expiry]   the app stops them when the lease ends (10m)
    |  perf stop     [--frames] [--hangs] [--cpu] [--memory]   none named: all, whoever started them
    |  perf status   one line per monitor: setting, owners and lease, counts
    |  perf snapshot [--threads] [--pss] [--since SEQ] [--events N|all]   summaries, the newest
    |                events (20), the top threads
    |  perf tail     [--since SEQ] [--samples] [--fps] [--threads] [--start hangs,frames] [--max N]
    |                [--duration D]   events (and samples) from now on (--since 0: the held ones
    |                first); --start holds monitors until it ends
    |  hangs         [--since SEQ] [--limit N] [--stack-frames N]   the newest hangs (5), each with its
    |                main-thread stacks cut to 20 frames (0: all)
    |
    |Accessibility (the app needs hopi-a11y in its debug build; Android 14, API 34, or newer, or iOS):
    |  a11y          check the screen in front: missing labels, touch targets (48 dp Android, 44 pt iOS),
    |                unlabeled inputs, focus order; Android checks the focused Activity, iOS every window
    |  a11y tree     that screen's accessibility tree, as a screen reader gets it
    |
    |Analytics (the app needs hopi-analytics in its debug build; events come from HopiAnalytics.track):
    |  events        the newest events (--limit, default $DEFAULT_LIMIT), oldest first: provider, name, params
    |                and extras with their values; a credential value shows as "<redacted>"
    |  events tail   events as they are tracked, until interrupted; --since N replays the held ones after N
    |                first (0: all); --max N lines or --duration D
    |  events get <seq>   one event with every param and extra on its own line
    |  events clear  drop every held event
    |  --provider <p>, --name <n> on events and events tail: only events with that provider or name
    |
    |Logs (the app needs hopi-logs in its debug build):
    |  logs          the newest log lines (--limit, default $DEFAULT_LIMIT), oldest first: seq, time,
    |                level, tag, message; credential values show as "<redacted>"
    |  logs tail     lines as they are logged, until interrupted; --since N replays the held ones after N
    |                first (0: all); --max N lines or --duration D
    |  logs get <seq>     one line with every field and the whole message
    |  logs clear    drop every held line
    |  --level <l> (verbose, debug, info, warn, error, fatal: that one and above), --tag <t> (exact),
    |  --grep <text> (in the tag or message, any case) on logs and logs tail
    |
    |Options:
    |  --app <id>              applicationId (Android) or bundle id (iOS); when left out, the only
    |                          app hopi apps finds (with --platform and --device narrowing the search)
    |  --platform <p>          android, ios or jvm; inferred when only one of adb/simctl has a target
    |  --device <id>           adb serial, simulator UDID or USB iPhone UDID, when several are attached;
    |                          an iPhone is picked unnamed only when no adb device or simulator is ready
    |  --bridge-file <path>    bridge.json of a JVM process (implies --platform jvm)
    |  --no-trust-host-simulator  refuse an app on a detected APKSim device instead of trusting the
    |                          host for it (on by default; docs/APKSIM.md)
    |  --json                  NDJSON output, one object per line (the stable contract for agents);
    |                          null fields left out; a failure is also one object on stderr:
    |                          {"type":"error","exit":2,"code":"not_reachable","message":...}
    |  --limit <n>             list, timeline, export, hangs: at most n, 1..$MAX_LIMIT
    |  --url <text>            list, tail, export, wait: only URLs containing text (any case)
    |  --method <M,...>        list, tail, export, wait: only these methods (GET,POST)
    |  --status <S,...>        list, tail, export, wait: only these codes, classes, failed or pending (404,5xx,failed);
    |                          list keeps the newest --limit that match
    |  --since <id>            list, tail, wait, export: only transactions with a greater id;
    |                          perf snapshot, perf tail, hangs: only events with a greater seq;
    |                          events, events tail: only analytics events with a greater seq;
    |                          logs, logs tail: only log lines with a greater seq
    |  -h, --help              this help
    |
    |Exit codes: 0 ok, 1 usage, 2 not reachable (no device, app not running or suspended, bridge
    |off), 3 not found, 4 unsupported (rules off or absent, no perf monitors in the app, a monitor
    |the platform lacks, no accessibility audit, no analytics, no logs, or Android older than 14), 5 rejected by the app, 6 timeout (wait).
""".trimMargin()
