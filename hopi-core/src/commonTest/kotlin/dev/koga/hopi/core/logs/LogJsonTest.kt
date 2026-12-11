package dev.koga.hopi.core.logs

import dev.koga.hopi.logs.HopiLogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
    fun theLogLineStaysWithinItsBudgetInBytes() {
        for (text in listOf("x".repeat(5000), "é".repeat(5000), "\n".repeat(5000), "日".repeat(5000))) {
            val line = LogJson.logLine(LogEntry.bounded(0, HopiLogLevel.INFO, "t", text, LogSource.APP), 1000)
            assertTrue(line.encodeToByteArray().size <= 1000, "${line.encodeToByteArray().size}")
            assertTrue(line.startsWith("{\"hopi\":1,\"log\":\"entry\""), line.take(40))
            assertTrue(line.endsWith(",\"cut\":true}"), line.takeLast(20))
        }
        val short = LogJson.logLine(LogEntry.bounded(0, HopiLogLevel.INFO, "t", "hi", LogSource.APP), 1000)
        assertEquals("""{"hopi":1,"log":"entry","seq":0,"level":"info","tag":"t","message":"hi"}""", short)
    }
}
