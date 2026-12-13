package dev.koga.hopi.cli

import dev.koga.hopi.connect.ExitCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class DiagnoseTest {
    private fun parse(line: String) = Json.parseToJsonElement(line).jsonObject

    @Test
    fun windowAndReferenceLimitsAreIndependentOfCounts() {
        val network = DiagnosticSource(false, parse("""{"count":10001,"dropped":2}"""))
        fun add(id: Int, time: Long) {
            network.add(parse("""{"type":"transaction","id":$id,"startedAt":$time,"state":"complete","code":503}"""))
        }
        add(1, 100)
        add(2, 101)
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
        assertEquals("true", failures["referencesTruncated"].toString())
        assertEquals((9999 downTo 9995).map { it.toString() },
            failures.getValue("references").jsonArray.map { it.jsonObject.getValue("id").toString() })
    }

    @Test
    fun noHiddenFiltersOrArgumentEcho() {
        for (args in listOf(listOf("--grep", "private"), listOf("--json", "--private"),
            listOf("--platform", "private", "--json"), listOf("private"), emptyList())) {
            val run = runCapturing("diagnose", *args.toTypedArray())
            assertEquals(ExitCode.USAGE, run.exitCode)
            assertEquals("", run.stdout)
            assertEquals("""{"type":"error","version":1,"exit":1,"code":"usage"}""", run.stderr.trim())
        }
    }
}
