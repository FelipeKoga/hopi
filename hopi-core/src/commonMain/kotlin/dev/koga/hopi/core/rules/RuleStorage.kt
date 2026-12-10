package dev.koga.hopi.core.rules

/**
 * Where [RulePersistence] keeps its two files: a directory private to the app. Every call may
 * throw; the caller turns that into a notice line.
 */
internal interface RuleStorage {
    fun exists(name: String): Boolean

    /** The file's bytes, or null when it is missing or longer than [maxBytes]. */
    fun read(name: String, maxBytes: Int): ByteArray?

    /** Replaces [name] with [bytes] atomically: a process killed meanwhile leaves the old file or the new one. */
    fun write(name: String, bytes: ByteArray)

    fun delete(name: String)
}

/** The platform's private storage; [platform] is the Android `Application`. Null where there is none. */
internal expect fun platformRuleStorage(platform: Any?): RuleStorage?
