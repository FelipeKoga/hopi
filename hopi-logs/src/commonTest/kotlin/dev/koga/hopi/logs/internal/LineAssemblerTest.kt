package dev.koga.hopi.logs.internal

import kotlin.test.Test
import kotlin.test.assertEquals

class LineAssemblerTest {
    private val lines = mutableListOf<String>()

    private fun assembler(maxBytes: Int = 1024) = LineAssembler(maxBytes) { lines += it.decodeToString() }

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
    fun aLineWithNoEndIsCutAtTheCap() {
        val assembler = assembler(maxBytes = 300)
        assembler.add("x".repeat(700))
        assertEquals(listOf(300, 300), lines.map { it.length })
    }
}
