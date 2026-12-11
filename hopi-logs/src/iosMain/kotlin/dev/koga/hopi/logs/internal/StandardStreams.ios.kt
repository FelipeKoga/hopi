@file:OptIn(ExperimentalForeignApi::class)

package dev.koga.hopi.logs.internal

import dev.koga.hopi.core.logs.LogEntry
import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.core.perf.perfWallClockMs
import dev.koga.hopi.logs.HopiLogLevel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.STDOUT_FILENO
import platform.posix._IOLBF
import platform.posix.close
import platform.posix.dup
import platform.posix.dup2
import platform.posix.errno
import platform.posix.pipe
import platform.posix.read
import platform.posix.setvbuf
import platform.posix.stdout
import platform.posix.write

/**
 * On iOS the app's lines are what it writes to standard output (`println`, Swift's `print`).
 * Standard output becomes a pipe that a Hopi thread reads, passes on to the original unchanged and
 * stores. Standard error is left alone, so a crash's last words never wait on Hopi, and os_log has
 * no push API: send those lines with `HopiLogs.log`.
 */
internal actual fun startPlatformSources(pipeline: LogPipeline) {
    val captured = redirect(STDOUT_FILENO)
    if (captured == null) {
        pipeline.notice("standard output could not be read")
        return
    }
    // A C stream on a pipe buffers whole blocks: Swift's print would arrive minutes late.
    setvbuf(stdout, null, _IOLBF, 0.convert())
    pipeline.startSource("hopi-logs-stdout") {
        captured.read { line ->
            if (line.isNotBlank() && !line.startsWith(HOPI_LINE_PREFIX)) {
                pipeline.ingest(LogEntry.bounded(perfWallClockMs(), HopiLogLevel.INFO, LogSource.STDOUT.wire, line, LogSource.STDOUT))
            }
        }
    }
}

/** A descriptor [redirect] took over: its pipe's read end, and where the bytes went before. */
internal class Redirected(private val target: Int, private val input: Int, private val original: Int) {
    /** Passes the bytes on and hands each line to [onLine], until every writer closed the pipe. */
    fun read(onLine: (String) -> Unit) {
        val lines = LineAssembler { onLine(it.decodeToString()) }
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            buffer.usePinned { pinned ->
                while (true) {
                    val count = read(input, pinned.addressOf(0), buffer.size.convert()).toInt()
                    if (count < 0 && errno == EINTR) continue
                    if (count <= 0) break
                    var written = 0
                    while (written < count) {
                        val sent = write(original, pinned.addressOf(written), (count - written).convert()).toInt()
                        if (sent < 0 && errno == EINTR) continue
                        // The original is gone: the lines are still Hopi's.
                        if (sent <= 0) break
                        written += sent
                    }
                    lines.add(buffer, 0, count)
                }
            }
        } finally {
            // Never leave the app writing into a pipe that nothing reads.
            restore()
            close(input)
            close(original)
        }
    }

    /** Points the descriptor back where it went, which ends [read]. */
    fun restore() {
        dup2(original, target)
    }

    private companion object {
        const val BUFFER_BYTES = 4096
    }
}

/** Points the descriptor [target] at a new pipe; null when the system refused. */
internal fun redirect(target: Int): Redirected? = memScoped {
    val ends = allocArray<IntVar>(2)
    if (pipe(ends) != 0) return null
    val original = dup(target)
    if (original < 0 || dup2(ends[1], target) < 0) {
        close(ends[0])
        close(ends[1])
        if (original >= 0) close(original)
        return null
    }
    close(ends[1])
    Redirected(target, ends[0], original)
}
