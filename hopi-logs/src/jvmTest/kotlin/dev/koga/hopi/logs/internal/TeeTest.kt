package dev.koga.hopi.logs.internal

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals

class TeeTest {
    @Test
    fun everyByteGoesOnAndEachFinishedLineIsReported() {
        val out = ByteArrayOutputStream()
        val lines = mutableListOf<String>()
        val stream = tee(PrintStream(out, true, "UTF-8"), Charsets.UTF_8) { lines += it }
        stream.println("olá")
        stream.print("a")
        stream.print("b\nc")
        assertEquals(listOf("olá", "ab"), lines)
        assertEquals("olá${System.lineSeparator()}ab\nc", out.toString("UTF-8"))
    }
}
