package dev.koga.hopi.core.logs

import dev.koga.hopi.logs.HopiLogLevel
import kotlin.test.Test
import kotlin.test.assertEquals

class LogJsonTest {
    @Test
    fun anEntryLineIsOneLineWithEveryField() {
        val entry = LogEntry(7, 1000, HopiLogLevel.WARN, "Net", "a \"b\"\nc", LogSource.LOGCAT, 12, truncated = false)
        assertEquals(
            """{"type":"log","seq":7,"time":1000,"level":"warn","tag":"Net","message":"a \"b\"\nc","source":"logcat","tid":12}""",
            LogJson.entryLine(entry),
        )
    }

    @Test
    fun theTidAndTruncatedAreSentOnlyWhenKnown() {
        val entry = LogEntry(1, 2, HopiLogLevel.INFO, "t", "m", LogSource.APP, null, truncated = true)
        assertEquals(
            """{"type":"log","seq":1,"time":2,"level":"info","tag":"t","message":"m","source":"app","truncated":true}""",
            LogJson.entryLine(entry),
        )
    }

    @Test
    fun shortMessagesNeedNoCut() {
        val short = LogJson.logLine(LogEntry.bounded(0, HopiLogLevel.INFO, "t", "hi", LogSource.APP), 1000)
        assertEquals("""{"hopi":1,"log":"entry","seq":0,"level":"info","tag":"t","message":"hi"}""", short)
    }

    @Test
    fun theLogLineKeepsTheLongestPrefixThatFitsAfterEscaping() {
        fun expected(prefix: String) =
            """{"hopi":1,"log":"entry","seq":0,"level":"info","tag":"t","message":"$prefix","cut":true}"""

        for ((text, escaped) in listOf(
            "x" to "x", "é" to "é", "\n" to "\\n", "日" to "日", "🚀" to "🚀",
            "\u0000" to "\\u0000", "\uD800" to "\\ud800",
        )) {
            val entry = LogEntry.bounded(0, HopiLogLevel.INFO, "t", text.repeat(5000), LogSource.APP)
            for (budget in listOf(1000, 3999)) {
                val available = budget - expected("").encodeToByteArray().size
                val count = available / escaped.encodeToByteArray().size
                assertEquals(expected(escaped.repeat(count)), LogJson.logLine(entry, budget))
            }
        }
    }

    @Test
    fun onlyReserveTheCutFlagIfTheWholeMessageDoesNotFit() {
        val tag = "é\"\n日"
        val entry = LogEntry(123, 0, HopiLogLevel.VERBOSE, tag, "日🚀\n\"\\\u2028", LogSource.APP, null, false)
        val header = """{"hopi":1,"log":"entry","seq":123,"level":"verbose","tag":"é\"\n日","message":"""
        val full = """$header"日🚀\n\"\\\u2028"}"""
        val budget = full.encodeToByteArray().size
        assertEquals(full, LogJson.logLine(entry, budget))
        assertEquals("""$header"日🚀","cut":true}""", LogJson.logLine(entry, budget - 1))
        assertEquals("""$header"日","cut":true}""", LogJson.logLine(entry, budget - 2))
        assertEquals("""$header"","cut":true}""", LogJson.logLine(entry, budget - 8))
    }

    @Test
    fun theTagLimitNeverSplitsAPair() {
        val prefix = "t".repeat(63)
        val entry = LogEntry.bounded(0, HopiLogLevel.INFO, prefix + "🚀", "", LogSource.APP)
        assertEquals(
            """{"hopi":1,"log":"entry","seq":0,"level":"info","tag":"$prefix","message":""}""",
            LogJson.logLine(entry, 1000),
        )
    }
}
