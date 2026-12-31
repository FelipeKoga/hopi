package dev.koga.hopi.cli

import dev.koga.hopi.connect.BridgeClient
import dev.koga.hopi.connect.ExitCode
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The CLI against a bridge that answers with scripted lines, for replies the real bridge sends
 * only under load (`SLOW_CLIENT`, drops) or that a hostile peer could send.
 */
class ScriptedBridgeTest {
    private val root: Path = Files.createTempDirectory("hopi-cli-scripted")
    private val servers = mutableListOf<ServerSocket>()

    @AfterTest
    fun tearDown() {
        servers.forEach { it.close() }
        root.toFile().deleteRecursively()
    }

    /**
     * Accepts one connection, reads the token and [requests] lines (hello plus the command's own),
     * writes [replies] and optionally answers follow-up requests on the same connection.
     */
    private fun bridge(
        vararg replies: String,
        requests: Int = 2,
        verifyFirst: Boolean = false,
        followUp: ((String) -> String)? = null,
    ): String {
        val server = ServerSocket(0, 8, BridgeClient.LOOPBACK).also { servers += it }
        thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                    // A read-only client may wait for verified hello before sending its command.
                    if (verifyFirst) {
                        input.readLine()
                        socket.getOutputStream().write((replies.first() + "\n").encodeToByteArray())
                    }
                    repeat(if (verifyFirst) requests else 1 + requests) { input.readLine() }
                    socket.getOutputStream().write(replies.drop(if (verifyFirst) 1 else 0).joinToString("") { "$it\n" }.encodeToByteArray())
                    socket.getOutputStream().flush()
                    if (followUp != null) {
                        while (true) {
                            val request = input.readLine() ?: break
                            socket.getOutputStream().write((followUp(request) + "\n").encodeToByteArray())
                        }
                    }
                }
            } catch (_: IOException) {
                // Closed by tearDown.
            }
        }
        val file = root.resolve("bridge-${server.localPort}.json")
        Files.writeString(file, """{"port":${server.localPort},"token":"${"a".repeat(64)}"}""")
        return file.toString()
    }

    private fun hello(dropped: Long = 0, app: String = APP) =
        """{"type":"hello","protocol":1,"app":"$app","platform":"jvm","count":0,"dropped":$dropped}"""

    @Test
    fun mockFromOnlyNeedsTheMethodAndUrlBeforeTheAppCopiesTheBody() {
        val requests = CopyOnWriteArrayList<String>()
        val rulesHello = hello().dropLast(1) + ""","rules":true}"""
        val file = bridge(rulesHello, requests = 1) { request ->
            requests += request
            if (requests.size == 1) {
                """{"type":"transaction","id":7,"method":"GET","url":"https://x/items","response":{"body":null}}"""
            } else {
                """{"type":"rule","id":1,"enabled":true,"match":{"shorthand":"GET x/items"}}"""
            }
        }
        val run = runCapturing("mock", "add", "--from", "7", "--json", "--bridge-file", file)
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals("""{"cmd":"get","id":7,"omitResponseBody":true}""", requests.first())
        val add = Json.parseToJsonElement(requests.last()).jsonObject
        assertEquals("rules.add", add["cmd"]?.jsonPrimitive?.content)
        assertEquals("""{"fromTransaction":7}""", add["rule"]!!.jsonObject["mock"].toString())
    }

    @Test
    fun requestOnlyCommandsAskToOmitTheResponseBodyAndStillAcceptFullDetail() {
        val requests = CopyOnWriteArrayList<String>()
        fun olderBridge() = bridge(hello(), requests = 1) { request ->
            requests += request
            """{"type":"transaction","id":1,"method":"POST","url":"https://x/cart",""" +
                """"request":{"headers":[],"body":{"encoding":"utf8","text":"tea","truncated":true,"totalBytes":8}},""" +
                """"response":{"headers":[],"body":{"encoding":"utf8","text":"receipt"}}}"""
        }
        val curl = runCapturing("curl", "1", "--bridge-file", olderBridge())
        assertEquals(ExitCode.OK, curl.exitCode, curl.toString())
        assertEquals(
            listOf(
                "# warning: request body truncated to 3 of 8 bytes; this command sends the truncated body",
                "curl -X POST 'https://x/cart' --data-raw 'tea'",
            ),
            curl.lines,
        )
        val request = runCapturing("get", "1", "--body", "request", "--bridge-file", olderBridge())
        assertEquals(ExitCode.OK, request.exitCode, request.toString())
        assertEquals("tea", request.stdout)
        assertTrue("truncated" in request.stderr)
        val cut = runCapturing("get", "1", "--body", "request", "--max-body", "2", "--bridge-file", olderBridge())
        assertEquals("te", cut.stdout)
        assertTrue("showing 2 of 3 bytes" in cut.stderr)
        val response = runCapturing("get", "1", "--body", "response", "--bridge-file", olderBridge())
        assertEquals("receipt", response.stdout)
        val get = runCapturing("get", "1", "--json", "--bridge-file", olderBridge())
        assertEquals(ExitCode.OK, get.exitCode, get.toString())
        assertTrue("receipt" in get.stdout)
        val requestOnly = """{"cmd":"get","id":1,"omitResponseBody":true}"""
        val full = """{"cmd":"get","id":1}"""
        assertEquals(listOf(requestOnly, requestOnly, requestOnly, full, full), requests.toList())
    }

    @Test
    fun newestIsAHintForOlderBridgesAndImplicitTailStartsAfterTheLastId() {
        val requests = CopyOnWriteArrayList<String>()
        val page = (1..MAX_LIMIT).joinToString("\n") { """{"type":"transaction","id":$it}""" }
        val end = """{"type":"end"}"""
        val older = bridge(hello(), requests = 1) { request ->
            requests += request
            if (requests.size == 1) "$page\n$end" else """{"type":"transaction","id":10002}""" + "\n$end"
        }
        assertEquals("10002\n", runCapturing("mark", "--bridge-file", older).stdout)

        val current = bridge(hello(), requests = 1) { request ->
            requests += request
            if (requests.size == 3) """{"type":"transaction","id":7,"state":"pending"}""" + "\n$end"
            else """{"type":"transaction","id":8}"""
        }
        val tail = runCapturing("tail", "--json", "--max", "1", "--duration", "5s", "--bridge-file", current)
        assertEquals(listOf("""{"type":"transaction","id":8}"""), tail.lines)
        val newest = """{"cmd":"list","since":0,"limit":10000,"newest":1}"""
        assertEquals(
            listOf(newest, """{"cmd":"list","since":10000,"limit":10000}""", newest, """{"cmd":"tail","since":7}"""),
            requests.toList(),
        )
    }

    @Test
    fun exportOnlyRequestsASuffixForAnExplicitLimitWithoutFilters() {
        fun request(vararg options: String): String {
            val requests = CopyOnWriteArrayList<String>()
            val file = bridge(hello(), requests = 1) { line ->
                requests += line
                """{"type":"end"}"""
            }
            val run = runCapturing("export", "--bridge-file", file, "--since", "7", *options)
            assertEquals(ExitCode.OK, run.exitCode, run.toString())
            return requests.single()
        }
        val all = """{"cmd":"list","since":7,"limit":10000}"""
        assertEquals(all, request())
        assertEquals(all, request("--limit", "2", "--status", "4xx"))
        assertEquals("""{"cmd":"list","since":7,"limit":10000,"newest":2}""", request("--limit", "2"))
    }

    @Test
    fun implicitWaitStillReadsOlderPendingTransactions() {
        val requests = CopyOnWriteArrayList<String>()
        val pending = """{"type":"transaction","id":3,"state":"pending"}"""
        val completed = """{"type":"transaction","id":4,"state":"complete"}"""
        val file = bridge(hello(), requests = 1) { request ->
            requests += request
            if (requests.size == 1) listOf(pending, completed, """{"type":"end"}""").joinToString("\n")
            else "$completed\n" + pending.replace("pending", "complete")
        }
        val wait = runCapturing("wait", "--json", "--timeout", "5s", "--bridge-file", file)
        assertEquals(listOf(pending.replace("pending", "complete")), wait.lines)
        assertEquals(
            listOf("""{"cmd":"list","since":0,"limit":10000}""", """{"cmd":"tail","since":2}"""),
            requests.toList(),
        )
    }

    @Test
    fun errorsDefaultsToRedactedFailureSummariesWithoutFetchingBodies() {
        val file = bridge(
            hello(),
            """{"type":"transaction","id":1,"state":"complete","code":200,"method":"GET","url":"https://x/ok"}""",
            """{"type":"transaction","id":2,"state":"complete","code":503,"method":"POST","url":"https://u:private@x/pay?name=private#key","rule":7,"applied":"mock"}""",
            """{"type":"transaction","id":3,"state":"failed","code":200,"method":"GET","url":"https://x/cart#private","error":"private"}""",
            """{"type":"transaction","id":4,"state":"pending","code":500,"method":"GET","url":"https://x/pending"}""",
            """{"type":"end"}""",
        )
        val run = runCapturing("errors", "--bridge-file", file)
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals("", run.stderr)
        assertEquals(
            listOf(
                """{"id":2,"method":"POST","url":"https://<redacted>@x/pay","status":503,"state":"complete","rule":7,"applied":"mock"}""",
                """{"id":3,"method":"GET","url":"https://x/cart","status":200,"state":"failed"}""",
            ),
            run.lines,
        )
    }

    @Test
    fun errorsGetsOnlyTheNewestMatchesOnOneConnectionAndHandlesEviction() {
        fun summary(id: Int, method: String = "POST", route: String = "pay", code: Int = 409) =
            """{"type":"transaction","id":$id,"state":"complete","code":$code,"method":"$method","url":"https://x/$route"}"""
        val gets = CopyOnWriteArrayList<String>()
        val file = bridge(
            hello(), summary(1), summary(2), summary(3),
            summary(4, method = "GET"), summary(5, route = "other"), summary(6, code = 404),
            """{"type":"end"}""",
        ) { request ->
            gets += request
            if (gets.size == 1) """{"type":"error","code":"NOT_FOUND","message":"private"}"""
            else """{"type":"transaction","id":3,"response":{"body":{"encoding":"utf8","truncated":false,"text":"{\"error\":\"bin_conflict\"}"}}}"""
        }
        val run = runCapturing(
            "errors", "--bridge-file", file, "--fields", "id,response.error",
            "--url", "/PAY", "--method", "post", "--status", "409", "--limit", "2",
        )
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals("", run.stderr)
        assertEquals(listOf("""{"cmd":"get","id":2}""", """{"cmd":"get","id":3}"""), gets.toList())
        assertEquals(
            listOf("""{"id":2,"error":null,"errorUnavailable":"gone"}""", """{"id":3,"error":"bin_conflict"}"""),
            run.lines,
        )
    }

    @Test
    fun errorsRejectsMismatchedDetailsAndKeepsFailuresPrivate() {
        val file = bridge(
            hello(),
            """{"type":"transaction","id":1,"state":"complete","code":409,"method":"POST","url":"https://x/private"}""",
            """{"type":"end"}""",
        ) { """{"type":"transaction","id":2,"response":{"body":{"encoding":"utf8","truncated":false,"text":"{\"error\":\"private\"}"}}}""" }
        val wrong = runCapturing("errors", "--bridge-file", file, "--fields", "response.error")
        assertEquals(ExitCode.NOT_REACHABLE, wrong.exitCode)
        val rejected = runCapturing("errors", "--bridge-file", bridge(hello(), """{"type":"error","code":"BAD_REQUEST","message":"private"}"""))
        assertEquals(ExitCode.REJECTED, rejected.exitCode)
        val invalid = runCapturing("errors", "--status", "private")
        assertEquals(ExitCode.USAGE, invalid.exitCode)
        for (run in listOf(wrong, rejected, invalid)) {
            assertEquals("", run.stdout)
            assertFalse("private" in run.stderr)
            assertEquals("error", Json.parseToJsonElement(run.stderr).jsonObject["type"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun diagnoseDoesNotCarryOverSessionsOrEchoBridgeErrors() {
        fun read(vararg lines: String) = runCapturing(
            "diagnose", "--json", "--bridge-file", bridge(*lines, verifyFirst = true),
        )
        val end = """{"type":"end"}"""
        val first = read(
            hello(app = "private"),
            """{"type":"transaction","id":8,"state":"complete","code":500,"startedAt":900,"url":"private"}""",
            end,
        )
        assertTrue(""""id":8""" in first.stdout, first.toString())
        assertFalse("private" in first.stdout + first.stderr)
        val second = read(hello(), end)
        assertTrue(""""toMs":null""" in second.stdout)
        assertFalse(""""id":8""" in second.stdout)
        val error = read(hello(), """{"type":"error","code":"BAD_REQUEST","message":"private"}""")
        assertEquals("", error.stdout)
        assertEquals("""{"type":"error","version":1,"exit":5,"code":"rejected"}""", error.stderr.trim())
    }

    @Test
    fun failedValidationPreservesThePreviousExport() {
        val end = """{"type":"end"}"""
        val summary = """{"type":"transaction","id":1,"method":"GET","url":"https://x/test","state":"complete","code":200,"resBytes":2}"""
        val wrong = """{"type":"transaction","id":2,"method":"GET","url":"https://x/other","state":"complete","code":200,"startedAt":1,"request":{"headers":[]},"response":{"headers":[]}}"""
        for (format in listOf("ndjson", "har")) {
            val output = root.resolve("session.$format")
            Files.writeString(output, "previous")
            for (file in listOf(
                bridge(hello(), """{"type":"transaction","id":1}""", end),
                bridge(hello(), summary, end, summary),
                bridge(hello(), summary, end, wrong),
            )) {
                val run = runCapturing("export", "--format", format, "--output", output.toString(), "--bridge-file", file)
                assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
                assertEquals("", run.stdout)
                assertEquals("previous", Files.readString(output))
            }
        }
        for (command in listOf("get", "curl")) {
            val run = runCapturing(command, "1", "--bridge-file", bridge(hello(), wrong))
            assertEquals(ExitCode.NOT_REACHABLE, run.exitCode)
            assertEquals("", run.stdout)
        }
    }

    @Test
    fun slowClientNamesTheIdToTailFromAgain() {
        val file = bridge(
            hello(),
            """{"type":"transaction","id":42,"method":"GET","url":"https://a.example/x","code":null,"ms":null,"reqBytes":0,"resBytes":0,"state":"pending"}""",
            """{"type":"error","code":"SLOW_CLIENT","message":"client fell behind","since":41}""",
        )
        val run = runCapturing("tail", "--since", "0", "--bridge-file", file, "--json")
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
        assertEquals(1, run.lines.size, run.toString())
        // --json: the error is an object, with the seq to resume at as a field.
        val error = Json.parseToJsonElement(run.stderr.trim()).jsonObject
        assertEquals("not_reachable", error["code"]!!.jsonPrimitive.content)
        assertEquals("41", error["since"]!!.jsonPrimitive.content)
        assertTrue("run hopi tail --since 41 to resume without losing a transaction" in error["message"]!!.jsonPrimitive.content, run.stderr)
        val human = runCapturing("tail", "--since", "0", "--bridge-file", bridge(hello(), """{"type":"error","code":"SLOW_CLIENT","message":"x","since":41}"""))
        assertEquals(
            "hopi: the bridge disconnected this client for reading too slowly (SLOW_CLIENT): " +
                "run hopi tail --since 41 to resume without losing a transaction\n",
            human.stderr,
        )
    }

    @Test
    fun eventsTailWithACursorRequestsOnlyStatusBeforeReplayingFromThatCursor() {
        val status = """{"type":"analytics","held":2,"evicted":40,"dropped":1,"limit":2}"""
        for (since in listOf(0, 41)) {
            val requests = CopyOnWriteArrayList<String>()
            val event = """{"type":"event","seq":${if (since == 0) 41 else 42},"time":1,"provider":"app","name":"view"}"""
            val file = bridge(
                """{"type":"hello","protocol":1,"app":"$APP","platform":"jvm","analytics":true}""",
                requests = 1,
            ) { request ->
                requests += request
                if (requests.size == 1) status + "\n" + """{"type":"end"}""" else event
            }
            val run = runCapturing(
                "events", "tail", "--since", "$since", "--max", "1", "--duration", "5s",
                "--provider", "app", "--name", "view", "--json", "--bridge-file", file,
            )
            assertEquals(ExitCode.OK, run.exitCode, run.toString())
            assertEquals(
                listOf(
                    """{"cmd":"events.list","since":${Long.MAX_VALUE},"limit":1}""",
                    """{"cmd":"events.tail","since":$since,"provider":"app","name":"view"}""",
                ),
                requests.toList(),
            )
            assertEquals("$event\n", run.stdout)
            assertEquals(
                "hopi: 40 older events left the ring (it keeps the newest 2)\n" +
                    "hopi: 1 event dropped before it was stored (the queue was full)\n",
                run.stderr,
            )
        }
    }

    @Test
    fun tailFullBodiesOnAnAppWithoutThemIsUnsupportedAndSendsNothing() {
        // hello without "fullBodies": the CLI sends only hello, then stops with exit 4.
        val run = runCapturing("tail", "--since", "0", "--bridge-file", bridge(hello(), requests = 1), "--json", "--full-bodies")
        assertEquals(ExitCode.UNSUPPORTED, run.exitCode, run.toString())
        assertEquals("", run.stdout)
        assertTrue("does not offer full bodies" in run.stderr, run.stderr)
    }

    @Test
    fun briefListsNewestMatchesWithoutFreeTextQueryOrFragment() {
        val file = bridge(
            hello(dropped = 3),
            """{"type":"transaction","id":1,"state":"complete","code":502,"method":"GET","url":"https://x/old"}""",
            """{"type":"transaction","id":2,"state":"complete","code":503,"method":"POST","url":"https://x/pay?name=private#key","rule":1,"applied":"delay,mock","label":"private"}""",
            """{"type":"transaction","id":3,"state":"failed","method":"GET","url":"https://x/cart#private","error":"private","rule":2,"applied":"mock,private"}""",
            """{"type":"transaction","id":4,"state":"failed","code":200,"method":"GET","url":"https://x/res","finalUrl":"https://private","error":"private"}""",
            """{"type":"transaction","id":5,"state":"pending","method":"GET\n","url":"https://name:private@x/\u001b","urlTruncated":true}""",
            """{"type":"transaction","id":6,"state":"complete","code":200,"method":"GET","url":"https://x/new"}""",
            """{"type":"end"}""",
        )
        val run = runCapturing("list", "--brief", "--bridge-file", file, "--limit", "4", "--status", "5xx,failed,pending")
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals("", run.stderr)
        assertEquals(
            listOf(
                "2 POST 503 https://x/pay [delay,mock #1]",
                "3 GET ERR https://x/cart [rule #2]",
                "4 GET ERR/200 https://x/res",
                "5 GET\\u000a pending https://<redacted>@x/\\u001b…",
                Render.droppedNotice(3),
            ),
            run.lines,
        )
    }

    @Test
    fun listReportsDropsMadeBeforeItConnected() {
        val json = runCapturing("list", "--bridge-file", bridge(hello(dropped = 3), """{"type":"end"}"""), "--json")
        assertEquals(ExitCode.OK, json.exitCode, json.toString())
        // On stderr: stdout holds transactions only.
        assertEquals("", json.stdout)
        assertEquals("""{"type":"notice","dropped":3}""", json.stderr.trim())

        val human = runCapturing("list", "--bridge-file", bridge(hello(dropped = 3), """{"type":"end"}"""))
        assertEquals(ExitCode.OK, human.exitCode, human.toString())
        assertEquals("no transactions", human.lines.first())
        assertTrue(human.lines.last().startsWith("! the app's store has dropped 3 transactions"), human.stdout)

        val brief = runCapturing("list", "--brief", "--status", "5xx", "--bridge-file", bridge(hello(), """{"type":"end"}"""))
        assertEquals(listOf("no matching transactions"), brief.lines)

        val none = runCapturing("list", "--bridge-file", bridge(hello(), """{"type":"end"}"""), "--json")
        assertEquals("", none.stdout)
    }

    @Test
    fun controlCharactersFromThePeerNeverReachTheTerminalInErrors() {
        val hostile = "\\u001b]52;c;ZWNobyBvd25lZA==\\u0007\\u001b[2K"
        val run = runCapturing("list", "--bridge-file", bridge(hello(app = hostile)), "--app", APP)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
        assertFalse(run.stderr.any { it < ' ' && it != '\n' }, run.stderr)
        assertTrue("the bridge serves \\u001b]52;c;ZWNobyBvd25lZA==\\u0007\\u001b[2K, not $APP" in run.stderr, run.stderr)
    }

    private companion object {
        const val APP = "dev.koga.sample"
    }
}
