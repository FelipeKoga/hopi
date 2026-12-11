package dev.koga.hopi.logs.internal

import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.logs.HopiLogLevel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals

class ReadLogcatTest {
    /** A `logger_entry` as `logcat -B` writes it: the v4 header (28 bytes) and the payload. */
    private fun record(priority: Int, tag: String, message: String, seconds: Int = 100, tid: Int = 42): ByteArray {
        val payload = byteArrayOf(priority.toByte()) + tag.encodeToByteArray() + 0 + message.encodeToByteArray() + 0
        return ByteBuffer.allocate(HEADER + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(payload.size.toShort()).putShort(HEADER.toShort())
            .putInt(7).putInt(tid).putInt(seconds).putInt(250_000_000)
            .putInt(0).putInt(10_000)
            .put(payload)
            .array()
    }

    private fun read(vararg records: ByteArray, sinceMs: Long = 0): List<LogEntry> {
        val bytes = ByteArrayOutputStream().apply { records.forEach(::write) }.toByteArray()
        val out = mutableListOf<LogEntry>()
        readLogcat(ByteArrayInputStream(bytes), sinceMs) { out += it }
        return out
    }

    @Test
    fun recordsBecomeEntries() {
        val entry = read(record(6, "Net", "failed\n  at Foo\n")).single()
        assertEquals("Net", entry.tag)
        assertEquals("failed\n  at Foo", entry.message)
        assertEquals(HopiLogLevel.ERROR, entry.level)
        assertEquals(100_250, entry.timeMs)
        assertEquals(42L, entry.tid)
        assertEquals(LogSource.LOGCAT, entry.source)
    }

    @Test
    fun everyPriorityHasALevel() {
        val levels = read(*(2..7).map { record(it, "t", "m") }.toTypedArray()).map { it.level }
        assertEquals(HopiLogLevel.entries.toList(), levels)
    }

    @Test
    fun olderEntriesAndHopisOwnTagsAreLeftOut() {
        val entries = read(
            record(4, "App", "old", seconds = 1),
            record(4, "HopiLogs", "own"),
            record(4, "Hopi", "own"),
            record(4, "App", ""),
            sinceMs = 50_000,
        )
        assertEquals(listOf(""), entries.map { it.message })
    }

    @Test
    fun aCutOrForeignStreamEndsQuietly() {
        val whole = record(4, "App", "kept")
        assertEquals(1, read(whole, whole.copyOf(whole.size - 3)).size)
        assertEquals(1, read(whole, "--------- beginning of main\n".encodeToByteArray(), whole).size)
    }

    private companion object {
        const val HEADER = 28
    }
}
