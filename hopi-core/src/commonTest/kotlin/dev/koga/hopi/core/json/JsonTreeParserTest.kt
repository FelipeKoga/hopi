package dev.koga.hopi.core.json

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JsonTreeParserTest {
    private fun value(json: String): Any? = parseJsonTree("""{"a":$json}""")?.get("a")

    @Test
    fun runsAndEscapesOfAStringKeepTheirOrder() {
        assertEquals("", value("\"\""))
        assertEquals("plain run", value("\"plain run\""))
        assertEquals("\"start, mid\\dle, A end\n", value(""""\"start, mid\\dle, \u0041 end\n""""))
        assertEquals("tail after \t escape", value(""""tail after \t escape""""))
    }

    @Test
    fun aBrokenStringIsRefused() {
        for (json in listOf("\"open", "\"bad \\q\"", "\"cut \\u00\"", "\"raw \u0001\"", "\"ends with \\")) {
            assertNull(parseJsonTree("""{"a":$json}"""), json)
        }
    }
}
