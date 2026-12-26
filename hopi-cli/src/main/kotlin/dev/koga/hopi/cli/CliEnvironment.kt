package dev.koga.hopi.cli

import dev.koga.hopi.connect.BridgeEndpoint
import dev.koga.hopi.connect.HostEnvironment
import dev.koga.hopi.connect.ProcessRunner
import dev.koga.hopi.connect.RuntimeShutdownHooks
import dev.koga.hopi.connect.ShutdownHooks
import dev.koga.hopi.connect.SystemProcessRunner
import dev.koga.hopi.connect.Targets
import java.io.BufferedWriter
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path

/** Everything the CLI touches outside its own memory: its streams, plus the [host] targets are reached through. */
internal class CliEnvironment(
    val stdout: OutputStream,
    val stderr: OutputStream,
    processes: ProcessRunner = SystemProcessRunner,
    env: Map<String, String> = System.getenv(),
    userHome: String = System.getProperty("user.home") ?: "",
    isMac: Boolean = System.getProperty("os.name").orEmpty().startsWith("Mac"),
    isExecutable: (Path) -> Boolean = { Files.isRegularFile(it) && Files.isExecutable(it) },
    shutdownHooks: ShutdownHooks = RuntimeShutdownHooks,
    /** Socket read timeout for one-shot commands; `tail` waits without one. */
    val readTimeoutMs: Int = 15_000,
    /** What `--body @-` reads. */
    val stdin: InputStream = InputStream.nullInputStream(),
    /** usbmuxd's socket, for iPhones on USB. */
    usbmuxdSocket: Path = HostEnvironment.USBMUXD_SOCKET,
    /** Where JVM processes write `<pid>/bridge.json`, for `hopi apps`. */
    jvmBridgeRoot: Path? = null,
    /** Where APKSim's host sockets are, and this user's uid: tests point them at their own. */
    apksimSockets: Path? = null,
    uid: Long? = null,
) {
    val host: HostEnvironment = HostEnvironment(
        processes, env, userHome, isMac, isExecutable, shutdownHooks,
        usbmuxdSocket = usbmuxdSocket,
        jvmBridgeRoot = jvmBridgeRoot ?: HostEnvironment(userHome = userHome).jvmBridgeRoot,
        apksimSockets = apksimSockets ?: HostEnvironment(userHome = userHome).apksimSockets,
        uid = uid ?: HostEnvironment(userHome = userHome).uid,
    )

    companion object {
        /**
         * The process's real stdout and stderr as raw streams: `System.out` is a `PrintStream`, which
         * swallows a broken pipe instead of reporting it.
         */
        fun system(): CliEnvironment = CliEnvironment(
            stdout = FileOutputStream(FileDescriptor.out),
            stderr = FileOutputStream(FileDescriptor.err),
            stdin = FileInputStream(FileDescriptor.`in`),
        )
    }
}

/** The targets reachable from the CLI's [environment]. */
internal fun Targets(environment: CliEnvironment): Targets = Targets(environment.host)

/** The bridge endpoint the command line names. */
internal fun Targets.open(args: CliArgs): BridgeEndpoint = open(args.platform, args.app, args.device, args.bridgeFile)

/** Thrown when stdout is gone (`hopi tail | head -1`): the CLI then exits quietly. */
internal class StdoutClosedException(cause: IOException) : Exception(cause)

/** Buffered UTF-8 line output. A write error means the reader went away. */
internal class LineOutput(private val stream: OutputStream) {
    // Raw body output never needs the UTF-8 encoder or its text buffer.
    private val text = lazy { BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8), 64 * 1024) }
    private val writer by text

    fun line(text: String) {
        try {
            writer.write(text)
            writer.write('\n'.code)
        } catch (e: IOException) {
            throw StdoutClosedException(e)
        }
    }

    /** Raw bytes (a body), after the text written so far. */
    fun bytes(data: ByteArray, length: Int = data.size) {
        flush()
        try {
            stream.write(data, 0, length)
            stream.flush()
        } catch (e: IOException) {
            throw StdoutClosedException(e)
        }
    }

    /** A [java.io.Writer] onto the same buffer, for output written in pieces (an export). */
    fun writer(): java.io.Writer = object : java.io.Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) {
            try {
                this@LineOutput.writer.write(cbuf, off, len)
            } catch (e: IOException) {
                throw StdoutClosedException(e)
            }
        }

        override fun flush() = this@LineOutput.flush()

        override fun close() = this@LineOutput.flush()
    }

    fun flush() {
        try {
            if (text.isInitialized()) writer.flush() else stream.flush()
        } catch (e: IOException) {
            throw StdoutClosedException(e)
        }
    }
}
