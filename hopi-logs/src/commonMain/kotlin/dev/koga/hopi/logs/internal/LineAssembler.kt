package dev.koga.hopi.logs.internal

/**
 * Cuts a byte stream into lines. A line longer than [maxBytes] is handed over in pieces, so a
 * stream with no new line cannot grow the buffer. Not thread safe: its caller serializes.
 */
internal class LineAssembler(
    private val maxBytes: Int = MAX_LINE_BYTES,
    private val onLine: (ByteArray) -> Unit,
) {
    private var buffer = ByteArray(256)
    private var size = 0

    fun add(bytes: ByteArray, offset: Int, length: Int) {
        for (index in offset until offset + length) add(bytes[index])
    }

    fun add(byte: Byte) {
        if (byte == NEW_LINE) {
            flush()
            return
        }
        if (size == buffer.size) buffer = buffer.copyOf(minOf(maxBytes, size * 2))
        buffer[size++] = byte
        if (size >= maxBytes) flush()
    }

    private fun flush() {
        var end = size
        if (end > 0 && buffer[end - 1] == CARRIAGE_RETURN) end--
        size = 0
        if (end > 0) onLine(buffer.copyOf(end))
    }

    private companion object {
        const val MAX_LINE_BYTES = 16 * 1024
        const val NEW_LINE: Byte = 10
        const val CARRIAGE_RETURN: Byte = 13
    }
}

/** Hopi's own lines start so: a source that reads them back would show Hopi to itself. */
internal const val HOPI_LINE_PREFIX = "{\"hopi\":"
