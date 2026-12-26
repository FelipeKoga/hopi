package dev.koga.hopi.cli

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Collects stdout line by line as the CLI flushes it. */
internal class LineSink(private val onLine: (String) -> Unit) : OutputStream() {
    private val pending = ByteArrayOutputStream()

    override fun write(b: Int) {
        if (b == '\n'.code) {
            onLine(pending.toString(Charsets.UTF_8))
            pending.reset()
        } else {
            pending.write(b)
        }
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) write(b[i].toInt())
    }
}

class LineSinkTest {
    @Test
    fun decodesSplitUtf8OnlyAtNewlines() {
        val lines = mutableListOf<String>()
        val sink = LineSink { lines += it }
        val bytes = "é\nnext".encodeToByteArray()
        sink.write(bytes[0].toInt())
        sink.write(bytes, 1, 1)
        sink.flush()
        assertTrue(lines.isEmpty())
        sink.write(bytes, 2, bytes.size - 2)
        assertEquals(listOf("é"), lines)
        sink.write('\n'.code)
        assertEquals(listOf("é", "next"), lines)
    }
}
