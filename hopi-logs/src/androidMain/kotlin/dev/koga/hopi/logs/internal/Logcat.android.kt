package dev.koga.hopi.logs.internal

import android.os.Process
import android.os.SystemClock
import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.logs.HopiLogLevel
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/**
 * On Android the app's lines are its own logcat entries (`Log`, `println`, uncaught exceptions):
 * a `logcat` child process, limited to this process's pid, writes them in binary form and one Hopi
 * thread reads them. Both block while there is nothing to read. Apps need no permission to read
 * their own entries.
 */
internal actual fun startPlatformSources(pipeline: LogPipeline) {
    pipeline.startSource("hopi-logs-logcat") {
        // The buffer may hold lines of an earlier process that had this pid.
        val startedMs = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
        val logcat = ProcessBuilder(
            "logcat", "-B", "-b", "main", "-b", "system", "-b", "crash", "--pid=${Process.myPid()}",
        ).redirectErrorStream(false).start()
        try {
            readLogcat(logcat.inputStream.buffered(), startedMs - CLOCK_SLACK_MS, pipeline::ingest)
        } finally {
            logcat.destroy()
        }
        pipeline.notice("logcat stopped, so no further logcat lines are shown")
    }
}

private const val CLOCK_SLACK_MS = 1000L

/** The tags Hopi writes itself: its lines show in their own sections already. */
internal val HOPI_TAGS: Set<String> = setOf("Hopi", "HopiPerf", "HopiA11y", "HopiAnalytics", "HopiLogs")

/**
 * Reads `logcat -B` records until the stream ends: a `logger_entry` header (payload length, header
 * size, pid, tid, seconds, nanoseconds, then what the header size says), and a payload of one
 * priority byte, the tag and the message, each ended by NUL. Entries older than [sinceMs] and
 * Hopi's own tags are left out.
 */
internal fun readLogcat(input: InputStream, sinceMs: Long, onEntry: (LogEntry) -> Unit) {
    val stream = DataInputStream(input)
    val head = ByteArray(HEADER_PREFIX)
    var header = ByteArray(32)
    var payload = ByteArray(4096)
    while (true) {
        try {
            stream.readFully(head)
            val payloadSize = u16(head, 0)
            val headerSize = u16(head, 2)
            val rest = headerSize - HEADER_PREFIX
            // Not a logger_entry: the stream cannot be followed from here.
            if (rest < FIELDS_BYTES || headerSize > MAX_HEADER) return
            if (header.size < rest) header = ByteArray(rest)
            stream.readFully(header, 0, rest)
            if (payload.size < payloadSize) payload = ByteArray(payloadSize)
            stream.readFully(payload, 0, payloadSize)
            val tid = u32(header, 4)
            val timeMs = u32(header, 8) * 1000 + u32(header, 12) / 1_000_000
            if (timeMs < sinceMs || payloadSize < 2) continue
            var tagEnd = 1
            while (tagEnd < payloadSize && payload[tagEnd] != ZERO) tagEnd++
            val tag = String(payload, 1, tagEnd - 1, Charsets.UTF_8)
            if (tag in HOPI_TAGS) continue
            var end = payloadSize
            while (end > tagEnd + 1 && (payload[end - 1] == ZERO || payload[end - 1] == NEW_LINE)) end--
            val start = minOf(tagEnd + 1, end)
            val message = String(payload, start, end - start, Charsets.UTF_8)
            onEntry(LogEntry.bounded(timeMs, level(payload[0].toInt()), tag, message, LogSource.LOGCAT, tid))
        } catch (_: EOFException) {
            return
        }
    }
}

/** `android_LogPriority`: 2 verbose to 7 fatal. */
private fun level(priority: Int): HopiLogLevel = when (priority) {
    2 -> HopiLogLevel.VERBOSE
    3 -> HopiLogLevel.DEBUG
    5 -> HopiLogLevel.WARN
    6 -> HopiLogLevel.ERROR
    7 -> HopiLogLevel.FATAL
    else -> HopiLogLevel.INFO
}

private fun u16(bytes: ByteArray, at: Int): Int = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

private fun u32(bytes: ByteArray, at: Int): Long = (u16(bytes, at).toLong()) or (u16(bytes, at + 2).toLong() shl 16)

private const val HEADER_PREFIX = 4

/** pid, tid, seconds and nanoseconds. */
private const val FIELDS_BYTES = 16
private const val MAX_HEADER = 128
private const val ZERO: Byte = 0
private const val NEW_LINE: Byte = 10
