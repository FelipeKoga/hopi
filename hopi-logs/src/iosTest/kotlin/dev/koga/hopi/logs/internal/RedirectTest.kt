@file:OptIn(ExperimentalForeignApi::class)

package dev.koga.hopi.logs.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.posix.close
import platform.posix.pipe
import platform.posix.read
import platform.posix.write

class RedirectTest {
    private fun send(descriptor: Int, text: String) {
        val bytes = text.encodeToByteArray()
        bytes.usePinned { write(descriptor, it.addressOf(0), bytes.size.convert()) }
    }

    /** A pipe stands in for standard output, so the test runner's own is left alone. */
    @Test
    fun bytesGoOnToTheOriginalAndLinesAreReported() = memScoped {
        val ends = allocArray<IntVar>(2)
        assertEquals(0, pipe(ends))
        val captured = assertNotNull(redirect(ends[1]))
        send(ends[1], "one\ntwo\n")
        // Points the descriptor back, which closes the new pipe's last writer and ends `read`.
        captured.restore()
        val lines = mutableListOf<String>()
        captured.read { line, _ -> lines += line }
        // A broken forwarder should yield EOF instead of blocking the test forever.
        close(ends[1])
        assertEquals(listOf("one", "two"), lines)
        val buffer = ByteArray(64)
        val count = buffer.usePinned { read(ends[0], it.addressOf(0), buffer.size.convert()) }.toInt()
        assertEquals("one\ntwo\n", buffer.decodeToString(0, count))
        close(ends[0])
        Unit
    }
}
