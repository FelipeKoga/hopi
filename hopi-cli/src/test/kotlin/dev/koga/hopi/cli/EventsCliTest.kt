package dev.koga.hopi.cli

import dev.koga.hopi.connect.CliException
import dev.koga.hopi.connect.ExitCode
import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.bridge.JvmAgentBridge
import dev.koga.hopi.core.store.HopiStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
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

/** The `hopi events` commands (docs/design/analytics-debugger.md, "CLI"): parsing, and end to end against the real JVM bridge. */
class EventsCliTest {
    private val store = HopiStore.default
    private val root: Path = Files.createTempDirectory("hopi-cli-events")
    private val bridge = JvmAgentBridge.start(store, root.resolve("bridge"), app = APP)
    private val bridgeFile = bridge.bridgeFile.toString()

    @BeforeTest
    fun setUp() = AnalyticsHook.resetForTests()

    @AfterTest
    fun tearDown() {
        AnalyticsHook.resetForTests()
        bridge.close()
        root.toFile().deleteRecursively()
    }

    private fun parse(vararg argv: String): CliArgs = assertIs<Invocation.Run>(parseInvocation(argv.toList())).args

    private fun usage(vararg argv: String): String {
        val failure = assertFailsWith<CliException> { parseInvocation(argv.toList()) }
        assertEquals(ExitCode.USAGE, failure.exitCode)
        return failure.message.orEmpty()
    }

    private fun cli(vararg argv: String, stdout: OutputStream = ByteArrayOutputStream()): CliRun {
        val stderr = ByteArrayOutputStream()
        val environment = CliEnvironment(stdout, stderr, FakeProcessRunner(), emptyMap(), "/home/test", isMac = false, isExecutable = { false }, RecordingShutdownHooks(), 10_000, ByteArrayInputStream(ByteArray(0)))
        val code = runCli(argv.toList() + listOf("--bridge-file", bridgeFile), environment)
        return CliRun(code, (stdout as? ByteArrayOutputStream)?.toString(Charsets.UTF_8).orEmpty(), stderr.toString(Charsets.UTF_8))
    }

    /** Registers a pipeline whose store the test fills directly: no worker thread, so nothing races. */
    private fun registerAnalytics(maxEvents: Int = 1000): AnalyticsStore {
        val analytics = AnalyticsStore(maxEvents = maxEvents)
        assertTrue(AnalyticsHook.register(AnalyticsPipeline(analytics, summaryLog = false)))
        return analytics
    }

    private fun add(
        analytics: AnalyticsStore,
        provider: String,
        name: String,
        params: Map<String, Any?> = emptyMap(),
        extras: Map<String, Any?> = emptyMap(),
        partial: Boolean = false,
    ) {
        analytics.add(AnalyticsEvent(0, 1_700_000_000_000, provider, name, params, extras, partial, 1))
    }

    @Test
    fun parsesTheEventsCommandsAndTheirFlags() {
        assertEquals(Command.Events, parse("events").command)
        val filtered = parse("events", "--provider", "amplitude", "--name", "purchase", "--limit", "5", "--since", "3", "--json")
        assertEquals("amplitude", filtered.values["--provider"])
        assertEquals("purchase", filtered.values["--name"])
        assertEquals(5, filtered.limit)
        assertEquals(3L, filtered.since)
        assertTrue(filtered.json)

        assertEquals(Command.EventsTail, parse("events", "tail", "--max", "3").command)
        val get = parse("events", "get", "7")
        assertEquals(Command.EventsGet, get.command)
        assertEquals(7L, get.id)
        assertEquals(Command.EventsClear, parse("events", "clear").command)
    }

    @Test
    fun rejectsBadEventArguments() {
        assertTrue("needs an event seq" in usage("events", "get"))
        assertTrue("event seq must be a number ≥ 1, not '0'" in usage("events", "get", "0"))
        assertTrue("--since must be an event seq ≥ 0" in usage("events", "--since", "x"))
        assertTrue("--limit must be 1.." in usage("events", "--limit", "0"))
        // A flag from another command is not accepted here.
        usage("events", "--full-bodies")
        usage("events", "get", "7", "--provider", "amplitude")
    }

    @Test
    fun withoutAnalyticsEveryCommandIsUnsupportedAndPrintsNothingToStdout() {
        for (run in listOf(cli("events"), cli("events", "tail", "--since", "0", "--duration", "1s"))) {
            assertEquals(ExitCode.UNSUPPORTED, run.exitCode)
            assertTrue("analytics is absent" in run.stderr, run.stderr)
            assertEquals("", run.stdout)
        }
    }

    @Test
    fun listShowsEveryValueOldestFirst() {
        val analytics = registerAnalytics()
        assertEquals(listOf("no events"), cli("events").lines)
        add(analytics, "amplitude", "purchase", params = mapOf("plan" to "pro"))
        add(analytics, "mixpanel", "view", extras = mapOf("campaign" to "spring"))

        val lines = cli("events").lines
        assertEquals(2, lines.size, lines.toString())
        assertTrue(lines[0].startsWith("1  ") && lines[0].endsWith("amplitude  purchase  params: plan=\"pro\"  extras: -"), lines[0])
        assertTrue(lines[1].startsWith("2  ") && lines[1].endsWith("mixpanel  view  params: -  extras: campaign=\"spring\""), lines[1])
    }

    @Test
    fun listFiltersByProviderAndNameAndKeepsTheNewestLimit() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "purchase")
        add(analytics, "mixpanel", "purchase")
        add(analytics, "amplitude", "view")

        assertEquals(1, cli("events", "--limit", "1").lines.size)
        assertTrue(cli("events", "--limit", "1").lines.single().startsWith("3  "), "the newest of the held events")
        assertEquals(listOf(1L, 3L), cli("events", "--provider", "amplitude").lines.map { it.substringBefore("  ").toLong() })
        assertEquals(listOf("no matching events"), cli("events", "--provider", "nobody").lines)
    }

    @Test
    fun sinceShowsOnlyTheEventsAfterIt() {
        val analytics = registerAnalytics()
        repeat(3) { add(analytics, "amplitude", "view") }
        val lines = cli("events", "--since", "1").lines
        assertEquals(listOf(2L, 3L), lines.map { it.substringBefore("  ").toLong() })
    }

    @Test
    fun jsonPrintsOneRawEventPerLineAndTheLossNoticeOnStderr() {
        // A ring of 2 that has pushed one event out: 2 and 3 are held, 1 is gone.
        val analytics = registerAnalytics(maxEvents = 2)
        repeat(3) { add(analytics, "amplitude", "view", params = mapOf("n" to it)) }

        val json = cli("events", "--json")
        assertEquals(0, json.exitCode, json.stderr)
        assertEquals(2, json.lines.size, json.stdout)
        json.lines.forEach { assertEquals("event", Json.parseToJsonElement(it).jsonObject["type"]?.jsonPrimitive?.content) }
        assertEquals("hopi: 1 older event left the ring (it keeps the newest 2)", json.stderr.trim())
    }

    @Test
    fun aHumanListEndsWithTheLossNotice() {
        val analytics = registerAnalytics(maxEvents = 2)
        repeat(3) { add(analytics, "amplitude", "view") }
        assertEquals("hopi: 1 older event left the ring (it keeps the newest 2)", cli("events").lines.last())
    }

    @Test
    fun getPrintsOneEventWithEveryValueAndAMissingSeqIsNotFound() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "purchase", params = mapOf("plan" to "pro"), extras = mapOf("campaign" to "spring"), partial = true)

        val run = cli("events", "get", "1")
        assertEquals(0, run.exitCode, run.stderr)
        assertTrue(run.lines.first().startsWith("event 1  ") && run.lines.first().endsWith("(partial)"), run.lines.toString())
        assertTrue("  provider  amplitude" in run.lines)
        assertTrue("  name      purchase" in run.lines)
        assertTrue("    plan = \"pro\"" in run.lines)
        assertTrue("    campaign = \"spring\"" in run.lines)

        val raw = cli("events", "get", "1", "--json")
        assertEquals("event", Json.parseToJsonElement(raw.lines.single()).jsonObject["type"]?.jsonPrimitive?.content)

        val missing = cli("events", "get", "9")
        assertEquals(ExitCode.NOT_FOUND, missing.exitCode)
        assertTrue("no event 9" in missing.stderr, missing.stderr)
    }

    @Test
    fun clearEmptiesTheRingAndSaysHowMany() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "a")
        add(analytics, "amplitude", "b")
        assertEquals(listOf("cleared 2 events"), cli("events", "clear").lines)
        assertEquals(listOf("no events"), cli("events").lines)
    }

    @Test
    fun tailResumesAfterTheCursorAndCountsOnlyMatchingEventsTowardsMax() {
        val analytics = registerAnalytics(maxEvents = 5)
        repeat(2) { add(analytics, "app", "view") }
        add(analytics, "other", "view")
        add(analytics, "app", "purchase")
        repeat(2) { add(analytics, "app", "view") }

        val run = cli("events", "tail", "--since", "2", "--provider", "app", "--name", "view", "--max", "1", "--duration", "5s")
        assertEquals(ExitCode.OK, run.exitCode, run.stderr)
        assertEquals("", run.stderr)
        assertEquals(2, run.lines.size, run.stdout)
        assertEquals("hopi: 1 older event left the ring (it keeps the newest 5)", run.lines.first())
        assertTrue(run.lines.last().startsWith("5  "), run.stdout)
    }

    @Test
    fun tailWithoutACursorSkipsHeldEventsAndEndsAtTheDeadline() {
        val analytics = registerAnalytics(maxEvents = 2)
        repeat(3) { add(analytics, "app", "view") }

        val run = cli("events", "tail", "--duration", "250ms", "--json")
        assertEquals(ExitCode.OK, run.exitCode, run.stderr)
        assertEquals("", run.stdout)
        assertEquals("hopi: 1 older event left the ring (it keeps the newest 2)", run.stderr.trim())
    }

    @Test
    fun tailReplaysTheHeldEventsThenPrintsNewOnesAndStopsAtMax() {
        val analytics = registerAnalytics()
        add(analytics, "amplitude", "purchase") // 1, held before the tail starts
        val tracker = thread(name = "events-test-tracker") {
            Thread.sleep(300)
            add(analytics, "amplitude", "view") // 2, tracked while the tail runs
        }

        val run = cli("events", "tail", "--since", "0", "--max", "2", "--duration", "20s")
        tracker.join()
        assertEquals(ExitCode.OK, run.exitCode, run.stderr)
        assertEquals(listOf(1L, 2L), run.lines.map { it.substringBefore("  ").toLong() })
    }

    private companion object {
        const val APP = "dev.koga.cli.events"
    }
}
