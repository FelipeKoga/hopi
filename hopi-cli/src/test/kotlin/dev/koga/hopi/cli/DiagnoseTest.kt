package dev.koga.hopi.cli

import dev.koga.hopi.connect.ExitCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class DiagnoseTest {
    private fun parse(line: String) = Json.parseToJsonElement(line).jsonObject

    @Test
    fun distinguishesMockedAndUnmarked503sAndReportsPendingRequestsInTheWindow() {
        val network = DiagnosticSource(false, parse("""{"count":5,"dropped":0}"""))
        network.add(parse("""{"type":"transaction","id":1,"startedAt":100,"state":"pending"}"""))
        network.add(parse("""{"type":"transaction","id":2,"startedAt":101,"state":"pending","rule":9,"applied":"delay"}"""))
        network.add(parse("""{"type":"transaction","id":3,"startedAt":102,"state":"complete","code":503}"""))
        network.add(parse("""{"type":"transaction","id":4,"startedAt":103,"state":"complete","code":503,"rule":1,"applied":"delay,mock"}"""))
        network.add(parse("""{"type":"transaction","id":5,"startedAt":300100,"state":"complete","code":200}"""))

        val source = parse(diagnosticReport(network, null)).getValue("network").jsonObject
        assertEquals("available", source.getValue("coverage").jsonPrimitive.content)
        val failures = source.getValue("http5xx").jsonObject
        assertEquals("2", failures.getValue("count").toString())
        assertEquals("1", failures.getValue("ruleCount").toString())
        assertEquals(
            listOf(parse("""{"id":4,"time":103,"rule":1,"applied":"delay,mock"}"""), parse("""{"id":3,"time":102}""")),
            failures.getValue("references").jsonArray.toList(),
        )
        val pending = source.getValue("pending").jsonObject
        assertEquals("1", pending.getValue("count").toString())
        assertEquals(parse("""{"id":2,"time":101,"rule":9,"applied":"delay"}"""), pending.getValue("references").jsonArray.single())
        assertEquals("0", source.getValue("transport").jsonObject.getValue("count").toString())
    }

    @Test
    fun keepsKnownRuleIdsWithoutEchoingUntrustedMarksOrInferringActions() {
        val network = DiagnosticSource(false, parse("""{"count":4,"dropped":0}"""))
        network.add(parse("""{"type":"transaction","id":1,"startedAt":1,"state":"failed","rule":3,"applied":"fail"}"""))
        network.add(parse("""{"type":"transaction","id":2,"startedAt":2,"state":"failed","code":401,"rule":4,"applied":"mock,private"}"""))
        network.add(parse("""{"type":"transaction","id":3,"startedAt":3,"state":"failed","rule":5}"""))
        network.add(parse("""{"type":"transaction","id":4,"startedAt":4,"state":"failed","rule":"private","applied":"mock"}"""))

        val line = diagnosticReport(network, null)
        assertFalse("private" in line)
        val source = parse(line).getValue("network").jsonObject
        val failed = source.getValue("transport").jsonObject
        assertEquals("3", failed.getValue("ruleCount").toString())
        assertEquals(
            listOf(
                parse("""{"id":4,"time":4}"""),
                parse("""{"id":3,"time":3,"rule":5}"""),
                parse("""{"id":2,"time":2,"rule":4}"""),
                parse("""{"id":1,"time":1,"rule":3,"applied":"fail"}"""),
            ),
            failed.getValue("references").jsonArray.toList(),
        )
        assertEquals("1", source.getValue("http4xx").jsonObject.getValue("ruleCount").toString())
    }

    @Test
    fun windowAndReferenceLimitsAreIndependentOfCounts() {
        val network = DiagnosticSource(false, parse("""{"count":10001,"dropped":2}"""))
        fun add(id: Int, time: Long) {
            network.add(parse("""{"type":"transaction","id":$id,"startedAt":$time,"state":"complete","code":503}"""))
        }
        add(1, 100)
        network.add(parse("""{"type":"transaction","id":2,"startedAt":101,"state":"complete","code":503,"rule":7,"applied":"mock"}"""))
        for (id in 3..9_999) add(id, 300100)
        network.add(parse("""{"type":"transaction","id":10000,"state":"failed","error":"private"}"""))
        val line = diagnosticReport(network, null)
        assertTrue(line.length < 1024)
        val report = parse(line)
        assertEquals("101", report["fromMs"].toString())
        val source = report.getValue("network").jsonObject
        assertEquals("true", source["truncated"].toString())
        assertEquals("1", source["skipped"].toString())
        assertEquals("2", source["dropped"].toString())
        val failures = source.getValue("http5xx").jsonObject
        assertEquals("9998", failures["count"].toString())
        assertEquals("1", failures["ruleCount"].toString())
        assertEquals("true", failures["referencesTruncated"].toString())
        assertEquals((9999 downTo 9995).map { it.toString() },
            failures.getValue("references").jsonArray.map { it.jsonObject.getValue("id").toString() })
    }

    @Test
    fun missingJsonSuggestsOnlyTheRequiredFlag() {
        for (args in listOf(emptyList(), listOf("--app", "example.private"))) {
            val run = runCapturing("diagnose", *args.toTypedArray())
            assertEquals(ExitCode.USAGE, run.exitCode)
            assertEquals("", run.stdout)
            assertEquals("""{"type":"error","version":1,"exit":1,"code":"usage","hint":"Use hopi diagnose --json"}""", run.stderr.trim())
        }
    }

    @Test
    fun noHiddenFiltersOrArgumentEcho() {
        for (args in listOf(listOf("--grep", "private"), listOf("--json", "--private"),
            listOf("--platform", "private", "--json"), listOf("private"))) {
            val run = runCapturing("diagnose", *args.toTypedArray())
            assertEquals(ExitCode.USAGE, run.exitCode)
            assertEquals("", run.stdout)
            assertEquals("""{"type":"error","version":1,"exit":1,"code":"usage","hint":"Run hopi diagnose --help"}""", run.stderr.trim())
        }
    }
}
