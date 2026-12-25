package dev.koga.hopi.logs.internal

import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogLimits
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.logs.HopiLogLevel

/**
 * Keep the first [maxBytes] of a line. A continuation could expose a credential whose key was
 * in the first piece, so skip it through the next newline. Its caller serializes writes.
 */
internal class LineAssembler(
    private val maxBytes: Int = MAX_LINE_BYTES,
    private val onLine: (ByteArray, Boolean) -> Unit,
) {
    private var buffer = ByteArray(256)
    private var size = 0
    private var skipping = false

    fun add(bytes: ByteArray, offset: Int, length: Int) {
        for (index in offset until offset + length) add(bytes[index])
    }

    fun add(byte: Byte) {
        if (byte == NEW_LINE) {
            if (!skipping) flush(truncated = false)
            skipping = false
            return
        }
        if (skipping) return
        if (size == maxBytes) {
            skipping = true
            flush(truncated = true)
            return
        }
        if (size == buffer.size) buffer = buffer.copyOf(minOf(maxBytes, size * 2))
        buffer[size++] = byte
    }

    private fun flush(truncated: Boolean) {
        var end = size
        if (end > 0 && buffer[end - 1] == CARRIAGE_RETURN) end--
        size = 0
        if (end > 0) onLine(buffer.copyOf(end), truncated)
    }

    private companion object {
        const val MAX_LINE_BYTES = 16 * 1024
        const val NEW_LINE: Byte = 10
        const val CARRIAGE_RETURN: Byte = 13
    }
}

/** The byte cap can cut a line before the character cap, for example in UTF-8. */
internal fun streamEntry(timeMs: Long, level: HopiLogLevel, source: LogSource, line: String, truncated: Boolean): LogEntry =
    LogEntry(
        seq = 0, timeMs = timeMs, level = level, tag = source.wire, source = source, tid = null,
        message = line.take(LogLimits.MAX_MESSAGE_CHARS),
        truncated = truncated || line.length > LogLimits.MAX_MESSAGE_CHARS,
    )

/** Hopi's own lines start so: a source that reads them back would show Hopi to itself. */
internal const val HOPI_LINE_PREFIX = "{\"hopi\":"
