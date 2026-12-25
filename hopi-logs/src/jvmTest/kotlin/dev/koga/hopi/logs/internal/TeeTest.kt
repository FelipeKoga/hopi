package dev.koga.hopi.logs.internal

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import dev.koga.hopi.core.logs.LogLimits
import kotlin.test.Test
import kotlin.test.assertEquals

class TeeTest {
    @Test
    fun truncationOnlyAffectsTheCapturedCopy() {
        val out = ByteArrayOutputStream()
        val lines = mutableListOf<Pair<String, Boolean>>()
        val stream = tee(PrintStream(out, true, "UTF-8"), Charsets.UTF_8) { line, cut -> lines += line to cut }
        val prefix = "Cookie: " + "x".repeat(LogLimits.MAX_MESSAGE_CHARS - 8)
        val original = prefix + "credential-tail\nnext\n"
        stream.print(original)
        assertEquals(original, out.toString("UTF-8"))
        assertEquals(listOf(prefix to true, "next" to false), lines)
    }

    @Test
    fun everyByteGoesOnAndEachFinishedLineIsReported() {
        val out = ByteArrayOutputStream()
        val lines = mutableListOf<String>()
        val stream = tee(PrintStream(out, true, "UTF-8"), Charsets.UTF_8) { line, _ -> lines += line }
        stream.println("olá")
        stream.print("a")
        stream.print("b\nc")
        assertEquals(listOf("olá", "ab"), lines)
        assertEquals("olá${System.lineSeparator()}ab\nc", out.toString("UTF-8"))
    }
}
