package dev.koga.hopi.logs.internal

import kotlin.test.Test
import kotlin.test.assertEquals

class LineAssemblerTest {
    private val lines = mutableListOf<String>()
    private val cuts = mutableListOf<Boolean>()

    private fun assembler(maxBytes: Int = 1024) = LineAssembler(maxBytes) { bytes, truncated ->
        lines += bytes.decodeToString()
        cuts += truncated
    }

    private fun LineAssembler.add(text: String) = text.encodeToByteArray().let { add(it, 0, it.size) }

    @Test
    fun linesAreHandedOverWhenTheyEnd() {
        val assembler = assembler()
        assembler.add("one\r\ntw")
        assertEquals(listOf("one"), lines)
        assembler.add("o é\n\n\nthree")
        assertEquals(listOf("one", "two é"), lines)
    }

    @Test
    fun aCredentialPastTheByteCapIsNeverReportedAsASeparateLine() {
        val assembler = assembler(maxBytes = 300)
        val prefix = "Cookie: " + "x".repeat(292)
        assembler.add(prefix + "y".repeat(400))
        assertEquals(listOf(prefix), lines)
        assembler.add("trailing-credential\n" + "a".repeat(300) + "\nnext\n")
        assertEquals(listOf(prefix, "a".repeat(300), "next"), lines)
        assertEquals(listOf(true, false, false), cuts)
    }
}
