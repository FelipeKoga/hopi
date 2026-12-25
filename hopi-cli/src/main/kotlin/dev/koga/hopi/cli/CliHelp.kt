package dev.koga.hopi.cli

/** Recommend only known commands or families. Never insert an arbitrary argument into the hint. */
internal fun usageHint(argv: List<String>): String {
    val name = argv.firstOrNull()
    val family = Command.entries.filter { it.wireName.substringBefore(' ') == name }
    if (family.isEmpty()) return " (see hopi --help)"
    val command = family.firstOrNull { it.wireName == "$name ${argv.getOrNull(1)}" }
    return " (see hopi ${command?.wireName ?: name} --help)"
}

/** Both the full reference and focused help use the parser's command names, ids and flag sets. */
internal fun usageText(topic: String?): String {
    val commands = Command.entries.filter { topic == null || it.wireName == topic || it.wireName.startsWith("$topic ") }
    val flags = commands.flatMapTo(linkedSetOf()) { it.flags }
    val title = when {
        topic == null -> "<command>"
        commands.size == 1 -> commands.single().syntax()
        commands.any { it.wireName == topic } -> "$topic [subcommand]"
        else -> "$topic <subcommand>"
    }
    return buildString {
        appendLine("Usage: hopi $title [options]")
        if (topic == null) {
            appendLine()
            appendLine("Inspect a running debug app and control its rules and performance monitors.")
            appendLine("Use hopi <command> --help for one command. The app needs its agent bridge enabled.")
        }
        appendLine()
        for (command in commands) {
            if (commands.size > 1) {
                if (topic == null) {
                    when (command) {
                        Command.Devices -> appendLine("Commands:")
                        Command.MockAdd -> appendLine("\nRules:")
                        Command.PerfStart -> appendLine("\nPerformance (hopi-perf):")
                        Command.A11yAudit -> appendLine("\nAccessibility (hopi-a11y):")
                        Command.Events -> appendLine("\nAnalytics (hopi-analytics):")
                        Command.Logs -> appendLine("\nLogs (hopi-logs):")
                        else -> Unit
                    }
                }
                append("  ${command.syntax().padEnd(24)} ")
            }
            appendLine(command.description().replace("\n", "\n    "))
        }
        if (commands.any { it.isAdd }) {
            appendLine()
            appendLine("M is '[METHODS ]URL-PATTERN', e.g. 'GET|POST */users/*'. Use * for any method.")
            appendLine("Pattern: [scheme://]host[:port]path[?query]. * matches any host text or one path segment,")
            appendLine("** any path depth. ?page=2&debug&!trace adds query predicates.")
            appendLine("Each add accepts --query k=v, --match-header 'K: glob', --times N, --priority N,")
            appendLine("--source ktor,okhttp,urlconnection,urlsession, --label TEXT and --disabled.")
            if ("--body" in flags || "--response-body" in flags) {
                appendLine("B is @file, @- (stdin) or literal text.")
            }
            if (Command.EditAdd in commands) {
                appendLine("--host or --port sends the path, query and body to another origin. An agent must")
                appendLine("get the user's agreement before using --allow-other-origin.")
            }
            if ("--delay" in flags || "--after" in flags || "--before-request" in flags) {
                appendLine("D is a duration such as 500ms or 2s (at most 120s).")
            }
        }
        if (commands.any { it.isRuleCommand }) {
            appendLine("Rules and bodies persist in plain text by default. Check with hopi rules persist.")
        }
        if (commands.any { it.isPerfCommand }) {
            appendLine("Requires hopi-perf. Each monitor is off until started.")
        }
        if ("--duration" in flags) appendLine("D is a duration such as 500ms, 30s or 2m (at most 60m).")
        appendLine()
        appendLine("Options:")
        fun option(name: String, description: String) {
            if (name in flags) appendLine("  $name $description")
        }
        val discovery = if ("--bridge-file" in flags) " Defaults to the only app found." else ""
        option("--app", "<id>    Android application ID, iOS bundle ID or JVM app ID.$discovery")
        option("--platform", if (topic == Command.Devices.wireName) "android|ios" else "android|ios|jvm")
        val usb = if ("--app" in flags) " USB iPhones require both --device and --app." else ""
        option("--device", "<id>   adb serial or simulator UDID.$usb")
        option("--bridge-file", "<path>   JVM bridge.json, implies --platform jvm")
        option("--no-trust-host-simulator", "  refuse APKSim host trust (enabled by default, docs/APKSIM.md)")
        val errors = topic == Command.Errors.wireName
        option("--json", if (errors) "  Optional. Output is always NDJSON." else "  JSON on stdout, one object per line. Errors are JSON on stderr.")
        option("--brief", "  ID, method, status, URL without query or fragment, and rule. Excludes --json.")
        option("--fields", "<F,...>   errors only. Default ${DEFAULT_ERROR_FIELDS.joinToString(",")}. Also accepts response.error and rule.")
        option("--limit", "<n>    newest n matches, 1..$MAX_LIMIT")
        if ("--url" in flags) {
            option("--url", "<text>   URL contains text, ignoring case")
            option("--method", "<M,...>   HTTP methods, e.g. GET,POST")
            val statuses = if (errors) {
                "narrow failures, e.g. 404,5xx,failed. Pending requests never match."
            } else {
                "codes, classes, failed or pending, e.g. 404,5xx,failed"
            }
            option("--status", "<S,...>   $statuses")
        }
        val since = when {
            topic == null -> "<n>    after this transaction ID or perf/event/log sequence number"
            commands.any { it.isEventCommand || it.isLogCommand || it.isPerfCommand } -> "<seq>   after this sequence number"
            else -> "<id>   after this transaction ID"
        }
        option("--since", since)
        option("--provider", "<p>   match provider exactly")
        option("--name", "<n>     match event name exactly")
        option("--level", "<l>    minimum severity: verbose, debug, info, warn, error, fatal")
        option("--tag", "<t>      match log tag exactly")
        if ("--level" in flags) option("--grep", "<text>   match log tag or message, ignoring case")
        appendLine("  -h, --help   show help")
        appendLine()
        if (errors) {
            appendLine("URLs omit userinfo, query and fragment. Only response.error reads the response body.")
            appendLine("The output key error holds a short code from JSON .error, or null if unavailable or unsafe.")
            appendLine("Applied rules and incomplete data can add fields.")
            appendLine("  hopi errors --fields method,url,status,response.error")
            appendLine()
        }
        append("Exit codes: 0 ok, 1 usage, 2 not reachable, 3 not found, 4 unsupported, 5 rejected by the app")
        if (Command.Wait in commands) append(", 6 timeout (wait)")
        append(".")
    }
}

private fun Command.syntax(): String = when (ids) {
    Ids.NONE -> wireName
    Ids.ONE -> if (isLogCommand || isEventCommand) "$wireName <seq>" else "$wireName <id>"
    Ids.MANY -> "$wireName <id>..."
}

private fun Command.description(): String = when (this) {
    Command.Devices -> "List reachable adb devices, booted iOS simulators and USB iPhones."
    Command.Apps -> "List responding Android, simulator and JVM apps. USB iPhone apps cannot be listed."
    Command.Diagnose -> "--json (required)   Bounded failure counts and references for one session. Check coverage."
    Command.Timeline -> """
        [--source log,network,analytics] [--grep TEXT]
        Show the newest $DEFAULT_LIMIT matching summaries by default, oldest first. Time does not imply cause.
        Search only the displayed summary (level, method/status, provider/event name), ignoring case.
    """.trimIndent()
    Command.List -> "Show the newest matching transactions, oldest first (default $DEFAULT_LIMIT)."
    Command.Errors -> "Show HTTP 4xx/5xx and failed requests as NDJSON (newest $DEFAULT_LIMIT by default)."
    Command.Mark -> "Print the newest transaction ID. Mark before an action, then wait using that ID."
    Command.Wait -> """
        [--timeout 30s]   Print the first matching transaction that ends after connecting.
        With --since N, include transactions after N that have already ended.
        Timeout accepts ms, s or m (at most 60m) and exits 6.
    """.trimIndent()
    Command.Tail -> """
        [--full-bodies] [--max N] [--duration D]   Stream transactions as they end.
        --since N replays retained transactions after N first (0 for all).
        --full-bodies keeps up to 8–64 MB for new requests while attached. Read with hopi get.
    """.trimIndent()
    Command.Get -> """
        [--headers-only | --max-body N]   Show headers and up to ${DEFAULT_MAX_BODY / 1024}k of each body.
        N accepts bytes, 64k, 1m or 0 for all. --body request|response prints raw bytes,
        whole unless limited by --max-body. Omit --json and --headers-only for raw bytes.
        A missing raw body exits 3.
    """.trimIndent()
    Command.Curl -> "Print the request as a cURL command."
    Command.Clear -> "Drop every recorded transaction. Keep rules."
    Command.Export -> """
        [--format har|ndjson] [--output FILE]   Export retained matches with headers and bodies.
        Write HAR 1.2 (default) or one JSON transaction per line to FILE or stdout.
        Use --output to keep bodies out of the agent's context. Files may contain sensitive data.
    """.trimIndent()
    Command.Viewer -> "Open the macOS viewer (Hopi.app). Use --app to connect to an app."
    Command.MockAdd -> """
        (--match M --status N | --from <id> [--match M] [--status N])
        [--header 'K: V']... [--body B] [--delay D]
        --from copies the captured response and defaults to its method and URL (any query).
        It may copy data masked in the CLI. Prefer synthetic data. --body replaces the copied body.
    """.trimIndent()
    Command.FailAdd -> "--match M --with timeout|reset|unknown-host|cancel [--after D]"
    Command.DelayAdd -> "--match M [--before-request D] [--before-response D]   Set at least one delay."
    Command.EditAdd -> """
        --match M [--method X] [--host H] [--port N] [--allow-other-origin] [--path P]
        [--set-query k=v]... [--remove-query k]... [--set-header 'K: V']... [--add-header 'K: V']...
        [--remove-header K]... [--body B] [--status N] [--set-response-header 'K: V']...
        [--add-response-header 'K: V']... [--remove-response-header K]... [--response-body B]
        Set at least one request or response change.
    """.trimIndent()
    Command.RulesLs -> "List rules and their IDs, state and hits."
    Command.RulesRm -> "Remove only the given rules."
    Command.RulesClear -> "Remove all rules, including those other users added."
    Command.RulesEnable -> "Enable the given rules."
    Command.RulesDisable -> "Disable the given rules."
    Command.RulesReset -> "Reset hit counts for the given rules."
    Command.RulesSet -> "[--times N|none] [--priority N]   Change the hit limit (none for unlimited) or priority."
    Command.RulesPersist -> """
        [--on|--off]   Show or change persistence across app restarts.
        --off leaves the saved file in place, unread. --on overwrites it with the current rules
        or deletes it if none remain.
        To remove all saved rules, run hopi rules clear while saving is on.
    """.trimIndent()
    Command.PerfStart -> """
        [--frames] [--hangs [--hang-ms 250]] [--cpu] [--memory] [--interval 1s]
        [--for 10m | --no-expiry]   Select at least one monitor. The default lease lasts 10 minutes.
    """.trimIndent()
    Command.PerfStop -> "[--frames] [--hangs] [--cpu] [--memory]   Omit flags to stop all monitors for all owners."
    Command.PerfStatus -> "Show settings, owners, leases and counts for each monitor."
    Command.PerfSnapshot -> "[--threads] [--pss] [--events N|all]   Summaries, newest events ($DEFAULT_SNAPSHOT_EVENTS) and top threads."
    Command.PerfTail -> """
        [--samples] [--fps] [--threads] [--start hangs,frames] [--max N] [--duration D]
        Stream new events. --since 0 replays all held events. --start runs monitors until exit.
    """.trimIndent()
    Command.Hangs -> "[--stack-frames N]   Newest hangs ($DEFAULT_HANGS), up to $DEFAULT_STACK_FRAMES main-thread frames each (0 for all)."
    Command.A11yAudit -> """
        Check labels, touch targets, inputs and focus order with hopi-a11y.
        Android 14+ checks the focused Activity (48 dp). iOS checks all windows (44 pt).
    """.trimIndent()
    Command.A11yTree -> "Show the accessibility tree with hopi-a11y on Android 14+ or iOS."
    Command.Events -> "Newest hopi-analytics events ($DEFAULT_LIMIT), oldest first, with params and extras."
    Command.EventsTail -> "[--max N] [--duration D]   Stream new analytics events. --since 0 replays all held events."
    Command.EventsGet -> "Show one event with its parameters and extras."
    Command.EventsClear -> "Drop all held events."
    Command.Logs -> "Newest hopi-logs entries ($DEFAULT_LIMIT), oldest first, with seq, time, level, tag and message."
    Command.LogsTail -> "[--max N] [--duration D]   Stream new log entries. --since 0 replays all held entries."
    Command.LogsGet -> "Show one log entry with every field and the whole message."
    Command.LogsClear -> "Drop all held log entries."
}
