package dev.koga.hopi.core.analytics

import kotlin.test.Test
import kotlin.test.assertTrue

class AnalyticsLogLineTest {
    @Test
    fun aLineStaysWithinItsBudgetAndSaysWhenItWasCut() {
        val params = LinkedHashMap<String, Any?>()
        repeat(40) { params["key$it"] = "v".repeat(200) }
        val event = AnalyticsEvent(7, 1, "amplitude", "purchase", params, emptyMap(), false, 1)
        val line = AnalyticsJson.logLine(event, 3999)
        assertTrue(line.length <= 3999, "length ${line.length}")
        assertTrue(line.startsWith("{\"hopi\":1,\"analytics\":\"event\",\"seq\":7"), line.take(80))
        assertTrue(line.contains("\"cut\":true"), "cut marker present")
    }

    @Test
    fun aSmallEventIsNotCut() {
        val event = AnalyticsEvent(1, 1, "ga4", "view", mapOf("screen" to "home"), mapOf("session_id" to "s1"), false, 1)
        val line = AnalyticsJson.logLine(event, 3999)
        assertTrue(line.contains("\"screen\":\"home\""))
        assertTrue(line.contains("\"session_id\":\"s1\""))
        assertTrue(!line.contains("\"cut\""))
    }

    @Test
    fun theBudgetCountsUtf8BytesAndEscapes() {
        val params = LinkedHashMap<String, Any?>()
        repeat(40) { params["klucz$it"] = "zażółć 🥟".repeat(8) }
        val control = "\u0001".repeat(500)
        val event = AnalyticsEvent(1, 1, control, control, params, params, true, 1)
        for (budget in listOf(1000, 3999)) {
            val line = AnalyticsJson.logLine(event, budget)
            assertTrue(line.encodeToByteArray().size <= budget, "$budget: ${line.encodeToByteArray().size}")
            assertTrue(line.endsWith(",\"cut\":true}"), line.takeLast(60))
        }
    }

    @Test
    fun aLineThatFitsInCharsButNotInBytesIsCut() {
        val params = LinkedHashMap<String, Any?>()
        repeat(25) { params["key$it"] = "ż".repeat(100) }
        val line = AnalyticsJson.logLine(AnalyticsEvent(1, 1, "ga4", "view", params, emptyMap(), false, 1), 3999)
        assertTrue(line.length < 3999 - 64, "length ${line.length}")
        assertTrue(line.encodeToByteArray().size <= 3999, "bytes ${line.encodeToByteArray().size}")
        assertTrue(line.contains("\"key0\":") && !line.contains("\"key24\":"), "the last entries are left out")
        assertTrue(line.endsWith(",\"cut\":true}"), line.takeLast(60))
    }
}
