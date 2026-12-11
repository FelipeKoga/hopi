package dev.koga.hopi.cli

import dev.koga.hopi.connect.CliException
import dev.koga.hopi.connect.ExitCode
import dev.koga.hopi.core.bridge.JvmAgentBridge
import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.core.logs.LogStore
import dev.koga.hopi.core.logs.LogsHook
import dev.koga.hopi.core.store.HopiStore
import dev.koga.hopi.logs.HopiLogLevel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The `hopi logs` commands (docs/design/logs-viewer.md, "CLI"): parsing, and end to end against the real JVM bridge. */
class LogsCliTest {
    private val root: Path = Files.createTempDirectory("hopi-cli-logs")
    private val bridge = JvmAgentBridge.start(HopiStore.default, root.resolve("bridge"), app = "dev.koga.cli.logs")
    private val bridgeFile = bridge.bridgeFile.toString()

    @BeforeTest
    fun setUp() = LogsHook.resetForTests()

    @AfterTest
    fun tearDown() {
        LogsHook.resetForTests()
        bridge.close()
        root.toFile().deleteRecursively()
    }

    private fun parse(vararg argv: String): CliArgs = assertIs<Invocation.Run>(parseInvocation(argv.toList())).args

    private fun usage(vararg argv: String): String {
        val failure = assertFailsWith<CliException> { parseInvocation(argv.toList()) }
        assertEquals(ExitCode.USAGE, failure.exitCode)
        return failure.message.orEmpty()
    }

    private fun cli(vararg argv: String): CliRun {
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val environment = CliEnvironment(stdout, stderr, FakeProcessRunner(), emptyMap(), "/home/test", isMac = false, isExecutable = { false }, RecordingShutdownHooks(), 10_000, ByteArrayInputStream(ByteArray(0)))
        val code = runCli(argv.toList() + listOf("--bridge-file", bridgeFile), environment)
        return CliRun(code, stdout.toString(Charsets.UTF_8), stderr.toString(Charsets.UTF_8))
    }

    private fun registerLogs(maxEntries: Int = 1000): LogPipeline =
        LogPipeline(LogStore(maxEntries = maxEntries), summaryLog = false).also { assertTrue(LogsHook.register(it)) }

    private fun LogPipeline.log(message: String, level: HopiLogLevel = HopiLogLevel.INFO, tag: String = "App") =
        ingest(LogEntry.bounded(1_700_000_000_000, level, tag, message, LogSource.APP))

    private fun CliRun.seqs() = lines.map { it.substringBefore("  ").toLong() }

    @Test
    fun parsesTheLogCommandsAndTheirFlags() {
        val filtered = parse("logs", "--level", "warn", "--tag", "Net", "--grep", "timeout", "--limit", "5", "--json")
        assertEquals(Command.Logs, filtered.command)
        assertEquals("warn", filtered.values["--level"])
        assertEquals(Command.LogsTail, parse("logs", "tail", "--max", "3").command)
        assertEquals(7L, parse("logs", "get", "7").id)
        assertEquals(Command.LogsClear, parse("logs", "clear").command)
        assertTrue("needs a log seq" in usage("logs", "get"))
        assertTrue("--since must be a log seq" in usage("logs", "--since", "x"))
        usage("logs", "get", "7", "--level", "warn")
        usage("logs", "--provider", "x")
    }

    @Test
    fun aBadLevelIsAUsageError() {
        registerLogs()
        val run = cli("logs", "--level", "loud")
        assertEquals(ExitCode.USAGE, run.exitCode)
        assertTrue("--level must be" in run.stderr, run.stderr)
    }

    @Test
    fun withoutTheRuntimeEveryCommandIsUnsupportedAndPrintsNothingToStdout() {
        val run = cli("logs")
        assertEquals(ExitCode.UNSUPPORTED, run.exitCode)
        assertTrue("logs are absent" in run.stderr, run.stderr)
        assertEquals("", run.stdout)
    }

    @Test
    fun listFiltersByLevelTagAndTextAndKeepsTheNewestLimit() {
        val logs = registerLogs()
        assertEquals(listOf("no log lines"), cli("logs").lines)
        logs.log("started", HopiLogLevel.DEBUG)
        logs.log("Timeout calling api", HopiLogLevel.ERROR, "Net")
        logs.log("slow", HopiLogLevel.WARN)

        assertEquals(listOf(1L, 2L, 3L), cli("logs").seqs())
        assertEquals(listOf(2L, 3L), cli("logs", "--level", "WARN").seqs())
        assertEquals(listOf(2L), cli("logs", "--tag", "Net").seqs())
        assertEquals(listOf(2L), cli("logs", "--grep", "timeout").seqs())
        assertEquals(listOf(3L), cli("logs", "--limit", "1").seqs())
        assertEquals(listOf(3L), cli("logs", "--since", "2").seqs())
        assertEquals(listOf("no matching log lines"), cli("logs", "--grep", "nothing").lines)
        assertTrue(cli("logs", "--tag", "Net").lines.single().endsWith("  E  Net  Timeout calling api"))
    }

    @Test
    fun controlCharactersAreEscapedAndFurtherLinesIndented() {
        registerLogs().log("a\u001B[2Jb\n  at Foo")
        val lines = cli("logs").lines
        assertTrue(lines[0].endsWith("a\\u001b[2Jb"), lines[0])
        assertEquals("      at Foo", lines[1])
    }

    @Test
    fun jsonPrintsRawEntriesWithRedactedValuesAndTheLossNoticeOnStderr() {
        val logs = registerLogs(maxEntries = 2)
        repeat(3) { logs.log("token=abc$it") }
        val run = cli("logs", "--json")
        assertEquals(0, run.exitCode, run.stderr)
        assertEquals(2, run.lines.size, run.stdout)
        run.lines.forEach {
            val json = Json.parseToJsonElement(it).jsonObject
            assertEquals("log", json["type"]?.jsonPrimitive?.content)
            assertEquals("token=<redacted>", json["message"]?.jsonPrimitive?.content)
        }
        assertEquals("hopi: 1 older line left the ring (it keeps at most 2)", run.stderr.trim())
    }

    @Test
    fun getAndClear() {
        val logs = registerLogs()
        logs.log("one\ntwo", HopiLogLevel.FATAL)
        val detail = cli("logs", "get", "1")
        assertTrue("  level    fatal" in detail.lines && "    two" in detail.lines, detail.stdout)
        assertEquals(ExitCode.NOT_FOUND, cli("logs", "get", "9").exitCode)
        assertEquals(listOf("cleared 1 log lines"), cli("logs", "clear").lines)
    }

    @Test
    fun tailReplaysThenFollowsAndStopsAtMax() {
        val logs = registerLogs()
        logs.log("held")
        val logger = thread(name = "logs-test-logger") {
            Thread.sleep(300)
            logs.log("noise")
            logs.log("live")
        }
        val run = cli("logs", "tail", "--since", "0", "--grep", "e", "--max", "3", "--duration", "20s")
        logger.join()
        assertEquals(ExitCode.OK, run.exitCode, run.stderr)
        assertEquals(listOf(1L, 2L, 3L), run.seqs())
    }

    @Test
    fun tailWithoutSinceShowsOnlyNewLinesAndEndsAtItsDuration() {
        registerLogs().log("held")
        val run = cli("logs", "tail", "--duration", "500ms")
        assertEquals(ExitCode.OK, run.exitCode, run.stderr)
        assertEquals("", run.stdout)
    }
}
