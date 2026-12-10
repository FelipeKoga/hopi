package dev.koga.hopi.core.rules

import android.app.Application
import java.io.File
import java.io.IOException

/** `<noBackupFilesDir>/hopi`: private to the app and left out of backups and device transfers. */
internal actual fun platformRuleStorage(platform: Any?): RuleStorage? {
    val app = platform as? Application ?: return null
    return FileRuleStorage(File(app.noBackupFilesDir, "hopi"))
}

private class FileRuleStorage(private val directory: File) : RuleStorage {
    override fun exists(name: String): Boolean = File(directory, name).exists()

    override fun read(name: String, maxBytes: Int): ByteArray? {
        val file = File(directory, name)
        return if (file.length() > maxBytes) null else file.readBytes()
    }

    override fun write(name: String, bytes: ByteArray) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create the rules directory")
        val temp = File(directory, "$name.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(File(directory, name))) {
            temp.delete()
            throw IOException("cannot replace $name")
        }
    }

    override fun delete(name: String) {
        val file = File(directory, name)
        if (file.exists() && !file.delete()) throw IOException("cannot delete $name")
    }
}
