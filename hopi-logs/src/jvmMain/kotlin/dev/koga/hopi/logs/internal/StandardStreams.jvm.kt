package dev.koga.hopi.logs.internal

import dev.koga.hopi.core.logs.LogPipeline
import dev.koga.hopi.core.logs.LogSource
import dev.koga.hopi.logs.HopiLogLevel
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.Charset

/**
 * On the JVM the app's lines are what it writes to standard output and standard error: both are
 * replaced by streams that pass every byte on unchanged and queue each finished line. A logger
 * that kept the original stream before Hopi started is not seen.
 */
internal actual fun startPlatformSources(pipeline: LogPipeline) {
    System.setOut(tee(System.out, charsetOf("stdout.encoding")) { line, cut ->
        pipeline.offerLine(line, cut, LogSource.STDOUT, HopiLogLevel.INFO)
    })
    System.setErr(tee(System.err, charsetOf("stderr.encoding")) { line, cut ->
        pipeline.offerLine(line, cut, LogSource.STDERR, HopiLogLevel.WARN)
    })
}

private fun charsetOf(property: String): Charset =
    System.getProperty(property)?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charset.defaultCharset()

private fun LogPipeline.offerLine(line: String, truncated: Boolean, source: LogSource, level: HopiLogLevel) {
    if (line.isBlank() || line.startsWith(HOPI_LINE_PREFIX)) return
    offer(streamEntry(System.currentTimeMillis(), level, source, line, truncated))
}

/** [original] with each line written to it also given to [onLine]. */
internal fun tee(original: PrintStream, charset: Charset, onLine: (String, Boolean) -> Unit): PrintStream {
    val lines = LineAssembler { bytes, cut -> onLine(String(bytes, charset), cut) }
    val stream = object : OutputStream() {
        override fun write(byte: Int) {
            original.write(byte)
            synchronized(lines) { lines.add(byte.toByte()) }
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            original.write(bytes, offset, length)
            synchronized(lines) { lines.add(bytes, offset, length) }
        }

        override fun flush() = original.flush()

        override fun close() = original.close()
    }
    return PrintStream(stream, true, charset.name())
}
