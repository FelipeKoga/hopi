package dev.koga.hopi.cli

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun rawPrefixesPreserveByteOrderAcrossBufferedText() {
        var flushes = 0
        val stream = object : ByteArrayOutputStream() {
            override fun flush() { flushes++ }
        }
        val out = LineOutput(stream)
        val data = byteArrayOf(0, -1, 3)
        out.bytes(data, 2)
        assertEquals(2, flushes)
        assertContentEquals(byteArrayOf(0, -1), stream.toByteArray())
        out.line("é")
        out.writer().write("abc")
        out.bytes(data)
        assertEquals(4, flushes)
        assertContentEquals(byteArrayOf(0, -1) + "é\nabc".encodeToByteArray() + data, stream.toByteArray())
    }

    @Test
    fun closedRawOutputIsReportedEvenBeforeTheFirstLine() {
        val out = LineOutput(object : OutputStream() {
            override fun write(b: Int) = throw IOException("closed")
        })
        assertFailsWith<StdoutClosedException> { out.bytes(byteArrayOf(1)) }
    }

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
