package dev.koga.hopi.core.rules

import dev.koga.hopi.core.bridge.JvmAgentBridge
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

private const val RULES_DIR_PROPERTY = "hopi.rulesDir"

/**
 * `hopi.rulesDir` (empty: nothing is saved), else `~/.hopi/rules/<app>`, owner-only. The app is
 * `hopi.appId`, else a hash of the main class and the working directory, so two programs of one
 * user do not restore each other's rules.
 */
internal actual fun platformRuleStorage(platform: Any?): RuleStorage? {
    val named = System.getProperty(RULES_DIR_PROPERTY)
    if (named != null) return if (named.isEmpty()) null else FileRuleStorage(Paths.get(named))
    val home = System.getProperty("user.home")?.takeIf { it.isNotEmpty() } ?: return null
    return FileRuleStorage(Paths.get(home, ".hopi", "rules", appKey()))
}

private fun appKey(): String {
    System.getProperty(JvmAgentBridge.APP_ID_PROPERTY)?.takeIf { it.isNotEmpty() }?.let { id ->
        return id.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(64).ifEmpty { "app" }
    }
    val program = System.getProperty("sun.java.command").orEmpty().substringBefore(' ') + "\n" + System.getProperty("user.dir").orEmpty()
    return MessageDigest.getInstance("SHA-256").digest(program.encodeToByteArray()).take(8).joinToString("") { "%02x".format(it) }
}

private class FileRuleStorage(private val directory: Path) : RuleStorage {
    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    override fun exists(name: String): Boolean = Files.exists(directory.resolve(name))

    override fun read(name: String, maxBytes: Int): ByteArray? {
        val file = directory.resolve(name)
        return if (Files.size(file) > maxBytes) null else Files.readAllBytes(file)
    }

    override fun write(name: String, bytes: ByteArray) {
        val temp = if (posix) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            Files.createTempFile(directory, name, ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createDirectories(directory)
            Files.createTempFile(directory, name, ".tmp")
        }
        try {
            Files.write(temp, bytes)
            Files.move(temp, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun delete(name: String) {
        Files.deleteIfExists(directory.resolve(name))
    }
}
