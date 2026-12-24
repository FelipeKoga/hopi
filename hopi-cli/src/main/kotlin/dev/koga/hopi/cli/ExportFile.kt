package dev.koga.hopi.cli

import dev.koga.hopi.connect.ShutdownHooks
import java.io.IOException
import java.io.Writer
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

/** Keep an earlier export intact until every detail has been fetched and the writer has closed. */
internal fun <T> writeExportFile(output: Path, hooks: ShutdownHooks, write: (Writer) -> T): T {
    val target = output.toAbsolutePath()
    if (!Files.notExists(target, NOFOLLOW_LINKS) &&
        (!Files.isRegularFile(target, NOFOLLOW_LINKS) || !Files.isWritable(target))
    ) {
        throw IOException("expected a writable regular file or a new path")
    }

    // CREATE_NEW opens the file with its final permissions in one operation, with no reopen by name.
    val temporary = target.resolveSibling(".hopi-${UUID.randomUUID()}.tmp")
    val options = setOf(CREATE_NEW, WRITE)
    val channel = if ("posix" in target.fileSystem.supportedFileAttributeViews()) {
        val ownerOnly = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        Files.newByteChannel(temporary, options, ownerOnly)
    } else {
        Files.newByteChannel(temporary, options)
    }
    // SIGINT runs JVM shutdown hooks even when it skips the exporting thread's finally block.
    val cleanup = Thread({
        runCatching { channel.close() }
        runCatching { Files.deleteIfExists(temporary) }
    }, "hopi-export-cleanup")
    try {
        val result = channel.use {
            hooks.add(cleanup)
            Channels.newWriter(it, Charsets.UTF_8).buffered().use(write)
        }
        Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        return result
    } catch (failure: Throwable) {
        try {
            Files.deleteIfExists(temporary)
        } catch (cleanupFailure: IOException) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    } finally {
        hooks.remove(cleanup)
    }
}
