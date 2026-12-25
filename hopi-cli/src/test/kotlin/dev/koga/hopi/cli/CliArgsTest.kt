package dev.koga.hopi.cli

import dev.koga.hopi.connect.CliException
import dev.koga.hopi.connect.ExitCode
import dev.koga.hopi.connect.Platform
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CliArgsTest {
    private fun parse(vararg argv: String): CliArgs = assertIs<Invocation.Run>(parseInvocation(argv.toList())).args

    private fun usage(vararg argv: String): String {
        val failure = assertFailsWith<CliException> { parseInvocation(argv.toList()) }
        assertEquals(ExitCode.USAGE, failure.exitCode)
        return failure.message.orEmpty()
    }

    @Test
    fun helpForms() {
        fun topic(vararg argv: String) = assertIs<Invocation.Help>(parseInvocation(argv.toList())).topic
        assertNull(topic())
        assertNull(topic("--help"))
        assertNull(topic("help"))
        assertEquals("list", topic("list", "-h"))
        assertEquals("rules", topic("rules", "--help"))
        assertEquals("rules persist", topic("rules", "persist", "--off", "-h"))
        // A flag's value is never a request for help.
        val labelled = assertIs<Invocation.Run>(parseInvocation(listOf("mock", "add", "--match", "GET /a", "--status", "500", "--label", "-h")))
        assertEquals("-h", labelled.args.values["--label"])
        assertEquals("--help", parse("list", "--url", "--help").values["--url"])
        assertEquals("-h", parse("list", "--url=-h").values["--url"])
    }

    @Test
    fun helpCoversExactlyTheFlagsAcceptedByEachCommandOrFamily() {
        val topics = Command.entries.flatMap { listOf(it.wireName, it.wireName.substringBefore(' ')) }.distinct()
        for (topic in topics) {
            val help = assertIs<Invocation.Help>(parseInvocation(topic.split(' ') + "--help"))
            assertEquals(topic, help.topic)
            val text = usageText(help.topic)
            val commands = Command.entries.filter { it.wireName == topic || it.wireName.startsWith("$topic ") }
            for (command in commands) assertTrue(command.wireName in text, topic)
            val flags = Regex("""--[a-z][a-z-]*""").findAll(text).map { it.value }.toSet()
            assertEquals(commands.flatMap { it.flags }.toSet() + "--help", flags, topic)
        }
    }

    @Test
    fun helpKeepsSecurityWarningsAndDoesNotEchoArguments() {
        val mock = runCapturing("mock", "add", "--label", "sensitive-sentinel", "--help")
        assertEquals(ExitCode.OK, mock.exitCode, mock.toString())
        assertEquals("", mock.stderr)
        assertTrue("sensitive-sentinel" !in mock.stdout)
        assertTrue("--from" in mock.stdout && "masked" in mock.stdout && "@file" in mock.stdout)
        val edit = runCapturing("edit", "add", "-h").stdout
        assertTrue("--allow-other-origin" in edit && "user's agreement" in edit)
        val persist = runCapturing("rules", "persist", "--help").stdout
        assertTrue("--off leaves the saved file" in persist && "--on overwrites" in persist)
        val rules = runCapturing("rules", "--help").stdout
        assertTrue("rules persist" in rules && "perf status" !in rules)
        val full = runCapturing("--help").stdout
        for (command in Command.entries) assertTrue(command.wireName in full, command.wireName)
    }

    @Test
    fun listWithEveryOption() {
        val args = parse("list", "--app", "com.example.app", "--platform=android", "--device", "emulator-5554", "--json", "--limit", "20", "--since=7")
        assertEquals(Command.List, args.command)
        assertEquals("com.example.app", args.app)
        assertEquals(Platform.Android, args.platform)
        assertEquals("emulator-5554", args.device)
        assertTrue(args.json)
        assertEquals(20, args.limit)
        assertEquals(7, args.since)
    }

    @Test
    fun errorsDefaultsToJsonSummariesAndKeepsFieldOrder() {
        val defaults = parse("errors")
        assertEquals(Command.Errors, defaults.command)
        assertTrue(defaults.json)
        assertEquals(20, defaults.limit)
        assertEquals(listOf("id", "method", "url", "status", "state"), defaults.errorFields)

        val args = parse(
            "errors", "--app", "com.example.app", "--platform=android", "--device", "emulator-5554",
            "--json", "--since=7", "--limit", "3", "--url", "/items", "--method", "POST", "--status=409,failed",
            "--fields", "method, url,status,response.error,rule",
        )
        assertTrue(args.json)
        assertEquals(7, args.since)
        assertEquals(3, args.limit)
        assertEquals(listOf("method", "url", "status", "error", "rule"), args.errorFields)
        assertTrue(TransactionFilter.of(args) != null)
        assertEquals(listOf("state", "id"), parse("errors", "--fields=state,id").errorFields)
        val failure = assertFailsWith<CliException> { TransactionFilter.of(parse("errors", "--status=6xx")) }
        assertEquals(ExitCode.USAGE, failure.exitCode)
    }

    @Test
    fun errorsRejectsEmptyRepeatedOrUnknownFieldsWithoutEchoingThem() {
        for (value in listOf("", " ", ",id", "id,", "id,,url", "url, url", "error,response.error", "response.body", "sensitive-sentinel")) {
            val message = usage("errors", "--fields", value)
            assertTrue("--fields" in message && "sensitive-sentinel" !in message)
        }
        assertTrue("given twice" in usage("errors", "--fields=id", "--fields=url"))
        assertTrue("does not take --fields" in usage("list", "--fields=id"))
        assertTrue("does not take --body" in usage("errors", "--body", "response"))
        assertTrue("unexpected argument" in usage("errors", "3"))
    }

    @Test
    fun errorsHelpShowsTheDefaultFieldsAndHowToRequestTheErrorCode() {
        val help = runCapturing("errors", "--help")
        assertEquals(ExitCode.OK, help.exitCode)
        assertTrue("NDJSON" in help.stdout && "id,method,url,status,state" in help.stdout)
        assertTrue("hopi errors --fields method,url,status,error" in help.stdout)
        assertTrue("alias response.error" in help.stdout)
        assertTrue("null" in help.stdout && "userinfo" in help.stdout)
    }

    @Test
    fun briefIsAListOnlyTextMode() {
        assertEquals(setOf("--brief"), parse("list", "--brief").switches)
        assertTrue("--brief or --json" in usage("list", "--brief", "--json"))
        assertTrue("--brief takes no value" in usage("list", "--brief=yes"))
        assertTrue("tail does not take --brief" in usage("tail", "--brief"))
    }

    @Test
    fun filterValuesAreCheckedBeforeConnecting() {
        fun filterUsage(vararg flags: String): String {
            val failure = assertFailsWith<CliException> { TransactionFilter.of(parse("list", "--app", "com.example.app", *flags)) }
            assertEquals(ExitCode.USAGE, failure.exitCode)
            return failure.message.orEmpty()
        }
        assertTrue("--status takes codes" in filterUsage("--status", "6xx"))
        assertTrue("--status takes codes" in filterUsage("--status", "error"))
        assertTrue("--method takes methods" in filterUsage("--method", "GET POST"))
        assertTrue("--url needs text" in filterUsage("--url="))
        assertEquals(null, TransactionFilter.of(parse("list", "--app", "com.example.app")))
        assertTrue("get does not take --status" in usage("get", "1", "--app", "com.example.app", "--status", "404"))
    }

    @Test
    fun defaults() {
        val args = parse("tail", "--app", "com.example:remote")
        assertNull(args.platform)
        assertEquals(DEFAULT_LIMIT, args.limit)
        assertEquals(0, args.since)
        assertEquals(false, args.json)
    }

    @Test
    fun bridgeFileImpliesJvmAndMakesAppOptional() {
        val args = parse("get", "42", "--bridge-file", "/tmp/x/bridge.json")
        assertEquals(Platform.Jvm, args.platform)
        assertEquals(Paths.get("/tmp/x/bridge.json"), args.bridgeFile)
        assertEquals(42, args.id)
        assertNull(args.app)
    }

    @Test
    fun usageErrors() {
        assertTrue("unknown command" in usage("lst"))
        assertNull(parse("list").app)
        assertTrue("--limit" in usage("list", "--app", "a.b", "--limit", "0"))
        assertTrue("--limit" in usage("list", "--app", "a.b", "--limit", "10001"))
        assertTrue("--since" in usage("list", "--app", "a.b", "--since", "-1"))
        assertTrue("does not take --limit" in usage("tail", "--app", "a.b", "--limit", "5"))
        assertTrue("does not take --json" in usage("curl", "1", "--app", "a.b", "--json"))
        assertTrue("needs a transaction id" in usage("get", "--app", "a.b"))
        assertTrue("transaction id" in usage("get", "0", "--app", "a.b"))
        assertTrue("transaction id" in usage("get", "abc", "--app", "a.b"))
        assertTrue("unexpected argument" in usage("get", "1", "2", "--app", "a.b"))
        assertTrue("unexpected argument" in usage("list", "5", "--app", "a.b"))
        assertTrue("needs a value" in usage("list", "--app"))
        assertTrue("given twice" in usage("list", "--app", "a.b", "--app", "c.d"))
        assertTrue("--platform" in usage("list", "--app", "a.b", "--platform", "web"))
        assertEquals(Platform.Jvm, parse("list", "--platform", "jvm").platform)
        assertTrue("only for --platform jvm" in usage("list", "--app", "a.b", "--platform", "ios", "--bridge-file", "/x"))
        assertTrue("--device does not apply" in usage("list", "--bridge-file", "/x", "--device", "emulator-5554"))
        assertTrue("--json takes no value" in usage("list", "--app", "a.b", "--json=1"))
    }

    @Test
    fun valuesThatCouldReachAnArgvAsOptionsOrPathsAreRefused() {
        usage("list", "--app", "-s")
        usage("list", "--app", "../../etc")
        usage("list", "--app", "a b")
        usage("list", "--app", "a;rm")
        usage("list", "--app", "")
        usage("list", "--app", "a.b", "--device", "-d")
        usage("list", "--app", "a.b", "--device", "x y")
        usage("list", "--app", "a.b", "--device", "/dev/x")
    }
}
