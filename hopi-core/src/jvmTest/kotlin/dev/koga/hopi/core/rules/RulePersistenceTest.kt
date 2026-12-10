package dev.koga.hopi.core.rules

import dev.koga.hopi.core.start.HopiStart
import dev.koga.hopi.core.start.StartConfig
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RulePersistenceTest {
    /** Files in memory, with every call that touched their content counted. */
    private class MemoryStorage : RuleStorage {
        val files = ConcurrentHashMap<String, ByteArray>()
        val calls = CopyOnWriteArrayList<String>()
        var readFails = false
        var writeFails = false

        override fun exists(name: String): Boolean = files.containsKey(name)

        override fun read(name: String, maxBytes: Int): ByteArray? {
            calls += "read $name"
            if (readFails) throw IOException("disk")
            return files.getValue(name).takeIf { it.size <= maxBytes }
        }

        override fun write(name: String, bytes: ByteArray) {
            calls += "write $name"
            if (writeFails && name == RulePersistence.RULES_FILE) throw IOException("disk full")
            files[name] = bytes
        }

        override fun delete(name: String) {
            calls += "delete $name"
            files.remove(name)
        }

        fun rules(): String = files[RulePersistence.RULES_FILE]?.decodeToString().orEmpty()
    }

    private val storage = MemoryStorage()
    private val notices = CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setUp() = RuleEngine.resetForTests()

    @AfterTest
    fun tearDown() = RuleEngine.resetForTests()

    private fun attach() = RulePersistence.attach(storage) { notices += it }

    /** A new process over the same files: no rules in memory, nothing attached. */
    private fun restart() {
        awaitWrites()
        RuleEngine.resetForTests()
        notices.clear()
        storage.calls.clear()
        attach()
    }

    private fun add(spec: RuleSpec): RuleInfo = assertIs<RuleResult.Ok>(RuleEngine.add(spec)).rule

    private fun match(pattern: String) = MatchShorthand.parse(pattern, null)

    private fun fail(pattern: String, times: Int? = null) = RuleSpec(match(pattern), times = times, fail = FailKind.RESET)

    private fun awaitWrites() {
        val thread = { Thread.getAllStackTraces().keys.any { it.name == "hopi-rules" && it.isAlive } }
        val deadline = System.nanoTime() + 5_000_000_000
        while (thread()) {
            assertTrue(System.nanoTime() < deadline, "the writer did not finish")
            Thread.sleep(5)
        }
    }

    @Test
    fun aStartWithNothingSavedTouchesNoFileAndNeitherDoRequests() {
        attach()
        repeat(100) { assertNull(RuleEngine.state.firstMatch(RuleSource.OKHTTP, UrlRuleRequest("GET", "https://a.dev/x", emptyList()))) }
        awaitWrites()
        assertTrue(storage.calls.isEmpty(), storage.calls.toString())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun aRuleChangeIsWrittenAndRequestsAreNot() {
        attach()
        add(fail("GET */x"))
        awaitWrites()
        assertTrue("\"count\":1" in storage.rules(), storage.rules())
        storage.calls.clear()
        repeat(100) { assertNotNull(RuleEngine.state.firstMatch(RuleSource.OKHTTP, UrlRuleRequest("GET", "https://a.dev/x", emptyList()))) }
        awaitWrites()
        assertTrue(storage.calls.isEmpty(), storage.calls.toString())
    }

    @Test
    fun theRulesComeBackAsTheyWereMarkedRestored() {
        attach()
        val spec = RuleSpec(
            MatchShorthand.parse("GET|POST https://api.dev:8443/a/*?page=2&debug&!trace", setOf(RuleSource.OKHTTP)),
            label = "the \"auth\" one",
            priority = 7,
            times = 3,
            delay = DelaySpec(10, 20),
            edit = EditSpec(
                request = RequestEdit(
                    method = "PUT", host = "other.dev", port = 9000, path = "/b",
                    setQuery = listOf("token" to "q-secret"), removeQuery = listOf("x"),
                    setHeaders = listOf("Authorization" to "Bearer typed-by-hand"), removeHeaders = listOf("Cookie"),
                ),
                response = ResponseEdit(status = 418, addHeaders = listOf("X-A" to "1 \"2\\")),
            ),
        )
        add(spec)
        add(RuleSpec(match("*/off"), enabled = false, mock = MockSpec(204, listOf("X-B" to "b"))))
        val before = RuleEngine.list()
        awaitWrites()
        // As typed: a redacted value would not work after the restart.
        assertTrue("Bearer typed-by-hand" in storage.rules())

        restart()
        awaitWrites()
        // The restore only reads: the file already says what the engine holds.
        assertEquals(listOf("read ${RulePersistence.RULES_FILE}"), storage.calls.toList())

        val after = RuleEngine.list()
        assertEquals(before.map { RuleJson.specLine(it.spec) }, after.map { RuleJson.specLine(it.spec) })
        assertTrue(after.all { it.restored && it.hits == 0L })
        assertEquals("""{"hopi":1,"notice":"HopiRules: 2 rules restored from the last run"}""", notices.single())
    }

    private fun bodyRules() = listOf(
        RuleSpec(match("*/mock"), mock = MockSpec(200, body = RuleBody(byteArrayOf(0, 1, -1, '\n'.code.toByte(), '"'.code.toByte())))),
        RuleSpec(
            match("POST */edit"),
            edit = EditSpec(RequestEdit(body = RuleBody.text("request-body")), ResponseEdit(body = RuleBody.text("response-body"))),
        ),
    )

    @Test
    fun bodiesAreSavedAndRestored() {
        attach()
        bodyRules().forEach(::add)
        restart()
        assertEquals(bodyRules().map { RuleJson.specLine(it) }, RuleEngine.list().map { RuleJson.specLine(it.spec) })
        assertTrue(RuleEngine.list().all { it.restored })
        assertEquals("""{"hopi":1,"notice":"HopiRules: 2 rules restored from the last run"}""", notices.single())
    }

    @Test
    fun aRestoredBodyRuleIsReplacedByAnEqualOneOnly() {
        attach()
        add(RuleSpec(match("*/m"), mock = MockSpec(200, body = RuleBody.text("one"))))
        restart()
        add(RuleSpec(match("*/m"), mock = MockSpec(200, body = RuleBody.text("two"))))
        assertEquals(2, RuleEngine.list().size, "another body is another rule")
        add(RuleSpec(match("*/m"), mock = MockSpec(200, body = RuleBody.text("one"))))
        assertEquals(2, RuleEngine.list().size)
        assertTrue(RuleEngine.list().none { it.restored })
    }

    @Test
    fun aBodyOverTheSavedLimitIsLeftOutAndSaidOnce() {
        attach()
        RulePersistence.maxSavedBodyBytes = 4
        add(RuleSpec(match("*/big"), mock = MockSpec(200, body = RuleBody.text("12345"))))
        add(RuleSpec(match("*/small"), mock = MockSpec(200, body = RuleBody.text("1234"))))
        awaitWrites()
        assertFalse("/big" in storage.rules(), storage.rules())
        assertTrue(notices.isEmpty())

        restart()
        assertEquals("/small", RuleEngine.list().single().spec.match.path)
        assertEquals(
            """{"hopi":1,"notice":"HopiRules: 1 rule restored from the last run; 1 over the body size limit was not saved"}""",
            notices.single(),
        )
        restart()
        assertEquals("""{"hopi":1,"notice":"HopiRules: 1 rule restored from the last run"}""", notices.single())
    }

    @Test
    fun offKeepsBodiesOutOfTheFile() {
        attach()
        assertTrue(RulePersistence.setEnabled(false))
        bodyRules().forEach(::add)
        awaitWrites()
        assertNull(storage.files[RulePersistence.RULES_FILE])
        assertEquals(listOf("write ${RulePersistence.OFF_FILE}"), storage.calls.toList())
    }

    @Test
    fun aCorruptFileWithBodiesIsDeletedWithOneNotice() {
        attach()
        bodyRules().forEach(::add)
        awaitWrites()
        val good = storage.rules()
        val corrupt = listOf(good.dropLast(20), good.replaceFirst("\"base64\":\"", "\"base64\":\"!!"))
        for (content in corrupt) {
            storage.files[RulePersistence.RULES_FILE] = content.encodeToByteArray()
            restart()
            assertNull(storage.files[RulePersistence.RULES_FILE], content)
            assertTrue(RuleEngine.list().isEmpty())
            assertEquals("""{"hopi":1,"notice":"HopiRules: the saved rules file was unreadable, so it was deleted"}""", notices.single())
        }
    }

    @Test
    fun theLargestBodiesTheEngineTakesFitTheFile() {
        attach()
        val count = (RuleLimits.MAX_TOTAL_BODY_BYTES / RuleLimits.MAX_BODY_BYTES).toInt()
        repeat(count) { add(RuleSpec(match("*/$it"), mock = MockSpec(200, body = RuleBody(ByteArray(RuleLimits.MAX_BODY_BYTES) { 'a'.code.toByte() })))) }
        restart()
        assertEquals(count, RuleEngine.list().size, notices.toString())
    }

    @Test
    fun withPersistRulesOffNothingIsReadWrittenOrDeleted() {
        val directory = Files.createTempDirectory("hopi-rules").resolve("rules")
        val before = System.getProperty("hopi.rulesDir")
        System.setProperty("hopi.rulesDir", directory.toString())
        try {
            fun start(persist: Boolean) {
                HopiStart.resetForTests()
                RuleEngine.resetForTests()
                HopiStart.start(StartConfig(agentBridge = false, persistRules = persist), emptyList())
            }
            start(persist = false)
            bodyRules().forEach(::add)
            awaitWrites()
            assertFalse(RulePersistence.available)
            assertFalse(Files.exists(directory), "a run with the opt-out leaves nothing")

            // A file another run saved is neither read nor touched.
            start(persist = true)
            add(fail("*/saved"))
            awaitWrites()
            val file = directory.resolve(RulePersistence.RULES_FILE)
            val saved = Files.readString(file)
            start(persist = false)
            assertTrue(RuleEngine.list().isEmpty())
            add(fail("*/other"))
            RuleEngine.clear()
            awaitWrites()
            assertEquals(saved, Files.readString(file))
        } finally {
            HopiStart.resetForTests()
            if (before == null) System.clearProperty("hopi.rulesDir") else System.setProperty("hopi.rulesDir", before)
            directory.parent.toFile().deleteRecursively()
        }
    }

    @Test
    fun anEditedRuleIsNoLongerRestoredAndAnEqualOneReplacesIt() {
        attach()
        add(fail("*/a"))
        add(fail("*/b"))
        restart()
        val (a, b) = RuleEngine.list()
        val edited = assertIs<RuleResult.Ok>(RuleEngine.update(a.id, RulePatch(enabled = false))).rule
        assertFalse(edited.restored)

        // What an app that adds its rules at every start does.
        val again = add(fail("*/b"))
        assertFalse(again.restored)
        assertEquals(listOf(a.id, again.id), RuleEngine.list().map { it.id })
        assertTrue(b.id != again.id)
    }

    @Test
    fun removedClearedAndExhaustedRulesDoNotComeBack() {
        attach()
        val removed = add(fail("*/removed"))
        add(fail("*/once", times = 1))
        add(fail("*/kept"))
        RuleEngine.remove(removed.id)
        assertNotNull(RuleEngine.state.firstMatch(RuleSource.OKHTTP, UrlRuleRequest("GET", "https://a.dev/once", emptyList())))
        // The next claim finds it used up and republishes without it.
        assertNull(RuleEngine.state.firstMatch(RuleSource.OKHTTP, UrlRuleRequest("GET", "https://a.dev/once", emptyList())))
        restart()
        assertEquals("/kept", RuleEngine.list().single().spec.match.path)

        RuleEngine.clear()
        awaitWrites()
        assertNull(storage.files[RulePersistence.RULES_FILE])
    }

    @Test
    fun offKeepsTheFileUnreadAndOnWritesOverIt() {
        attach()
        add(fail("*/old"))
        awaitWrites()
        val file = storage.rules()

        assertTrue(RulePersistence.setEnabled(false))
        add(fail("*/new"))
        RuleEngine.remove(RuleEngine.list().first().id)
        awaitWrites()
        assertEquals(file, storage.rules())

        restart()
        assertTrue(RuleEngine.list().isEmpty())
        assertTrue(notices.isEmpty())
        assertFalse(RulePersistence.enabled)
        add(fail("*/while-off"))
        awaitWrites()
        assertTrue(storage.calls.isEmpty(), storage.calls.toString())
        assertEquals(file, storage.rules())

        assertTrue(RulePersistence.setEnabled(true))
        awaitWrites()
        assertTrue("while-off" in storage.rules())
        assertFalse("old" in storage.rules())
    }

    @Test
    fun turningSavingOnThatFailsToWriteLeavesItOff() {
        attach()
        assertTrue(RulePersistence.setEnabled(false))
        add(fail("GET */x"))
        storage.writeFails = true
        assertFalse(RulePersistence.setEnabled(true))
        assertFalse(RulePersistence.enabled)
        assertTrue(storage.exists(RulePersistence.OFF_FILE), "the next start must still be off")
        assertEquals(1, notices.size)

        storage.writeFails = false
        assertTrue(RulePersistence.setEnabled(true))
        assertTrue(RulePersistence.enabled)
        assertFalse(storage.exists(RulePersistence.OFF_FILE))
        assertTrue("\"count\":1" in storage.rules(), storage.rules())
    }

    @Test
    fun aBadFileIsDeletedWithOneNoticeAndNothingThrows() {
        val bad = listOf(
            "not json",
            "",
            "{\"hopiRules\":2,\"count\":0}\n",
            "{\"hopiRules\":1,\"count\":2}\n{\"match\":{},\"fail\":\"reset\"}\n",
            "{\"hopiRules\":1,\"count\":1}\n{\"match\":{},\"fail\":\n",
            "{\"hopiRules\":1,\"count\":1}\n{\"match\":{},\"fail\":\"nope\"}\n",
        )
        for (content in bad) {
            storage.files[RulePersistence.RULES_FILE] = content.encodeToByteArray()
            restart()
            assertNull(storage.files[RulePersistence.RULES_FILE], content)
            assertTrue(RuleEngine.list().isEmpty(), content)
            assertEquals("""{"hopi":1,"notice":"HopiRules: the saved rules file was unreadable, so it was deleted"}""", notices.single(), content)
        }
    }

    @Test
    fun aFileThatCannotBeReadStaysAndARuleTheEngineRefusesIsSkipped() {
        storage.files[RulePersistence.RULES_FILE] = "x".encodeToByteArray()
        storage.readFails = true
        attach()
        assertNotNull(storage.files[RulePersistence.RULES_FILE])
        assertTrue("could not be read" in notices.single())

        storage.readFails = false
        storage.files[RulePersistence.RULES_FILE] =
            "{\"hopiRules\":1,\"count\":2}\n{\"match\":{},\"fail\":\"reset\"}\n{\"match\":{}}\n".encodeToByteArray()
        restart()
        assertEquals(1, RuleEngine.list().size)
        assertTrue("1 rule restored from the last run; 1 could not be restored" in notices.single(), notices.toString())
    }

    @Test
    fun theStartRestoresFromAnOwnerOnlyDirectory() {
        val directory = Files.createTempDirectory("hopi-rules").resolve("rules")
        val before = System.getProperty("hopi.rulesDir")
        System.setProperty("hopi.rulesDir", directory.toString())
        try {
            fun start() {
                HopiStart.resetForTests()
                HopiStart.start(StartConfig(agentBridge = false), emptyList())
            }
            start()
            add(fail("*/disk"))
            awaitWrites()
            val file = directory.resolve(RulePersistence.RULES_FILE)
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(directory)))

            RuleEngine.resetForTests()
            start()
            assertTrue(RuleEngine.list().single().restored)
        } finally {
            HopiStart.resetForTests()
            if (before == null) System.clearProperty("hopi.rulesDir") else System.setProperty("hopi.rulesDir", before)
            directory.parent.toFile().deleteRecursively()
        }
    }
}
