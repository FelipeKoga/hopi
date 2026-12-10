@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.koga.hopi.core.rules

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

/** `Application Support/hopi` in the app's container, left out of backups. */
internal actual fun platformRuleStorage(platform: Any?): RuleStorage? {
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String
        ?: return null
    return FileRuleStorage("$support/hopi")
}

private class FileRuleStorage(private val directory: String) : RuleStorage {
    private val files = NSFileManager.defaultManager

    override fun exists(name: String): Boolean = files.fileExistsAtPath("$directory/$name")

    override fun read(name: String, maxBytes: Int): ByteArray? {
        val data = NSData.dataWithContentsOfFile("$directory/$name") ?: error("cannot read $name")
        val size = data.length.toLong()
        if (size > maxBytes) return null
        val bytes = ByteArray(size.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return bytes
    }

    override fun write(name: String, bytes: ByteArray) {
        check(files.createDirectoryAtPath(directory, withIntermediateDirectories = true, attributes = null, error = null)) {
            "cannot create the rules directory"
        }
        NSURL.fileURLWithPath(directory).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        val data = if (bytes.isEmpty()) {
            NSData()
        } else {
            bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
        }
        check(data.writeToFile("$directory/$name", atomically = true)) { "cannot write $name" }
    }

    override fun delete(name: String) {
        val path = "$directory/$name"
        if (files.fileExistsAtPath(path)) check(files.removeItemAtPath(path, error = null)) { "cannot delete $name" }
    }
}
