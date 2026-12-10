package dev.koga.hopi.core.rules

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.concurrent.startBackgroundThread
import dev.koga.hopi.core.json.JsonWriter
import dev.koga.hopi.core.json.parseJsonTree
import dev.koga.hopi.core.log.emitPlatformLogLine
import dev.koga.hopi.core.log.noticeLine
import dev.koga.hopi.core.model.HttpTransaction
import dev.koga.hopi.core.perf.PlatformLock
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.fetchAndIncrement

/**
 * Keeps the rules across restarts of a debug build (docs/design/rules.md, "Persistence"): one file
 * of rules, their bodies included, in the app's private storage, rewritten after a change of the rule set
 * on a thread of its own, never per request, and read once at start. A marker file turns it off.
 * [HopiStart][dev.koga.hopi.core.start.HopiStart] attaches it; a process that never did (only the
 * Ktor plugin installed) keeps nothing. Nothing here throws to the caller.
 */
@HopiInternalApi
public object RulePersistence {
    internal const val RULES_FILE: String = "rules.json"
    internal const val OFF_FILE: String = "rules-off"
    private const val VERSION = 1L

    /** Above [RuleLimits.MAX_TOTAL_BODY_BYTES] in base64 plus 64 rules' text; a longer file is not one Hopi wrote. */
    private const val MAX_FILE_BYTES = 16 * 1024 * 1024
    private const val THREAD = "hopi-rules"

    private val storage = AtomicReference<RuleStorage?>(null)
    private val pending = AtomicInt(0)
    private val lock = PlatformLock()

    @Volatile
    private var on = true

    @Volatile
    private var restoring = false

    private var emit: ((String) -> Unit)? = null

    /**
     * Bytes of bodies one file holds. The engine refuses rules over the same total, so only a test,
     * which lowers it, leaves a rule out.
     */
    internal var maxSavedBodyBytes: Long = RuleLimits.MAX_TOTAL_BODY_BYTES

    /** Whether this process has somewhere to save rules. */
    public val available: Boolean get() = storage.load() != null

    /** Whether rule changes are saved now. */
    public val enabled: Boolean get() = available && on

    /**
     * Takes [storage] and restores the saved rules into [RuleEngine], once per process and before
     * any request. With nothing saved it only looks for the two files. [emit] gets the notice
     * lines (null: the platform log).
     */
    internal fun attach(storage: RuleStorage?, emit: ((String) -> Unit)?) {
        if (storage == null || !this.storage.compareAndSet(null, storage)) return
        this.emit = emit
        try {
            on = !storage.exists(OFF_FILE)
            if (on && storage.exists(RULES_FILE)) restore(storage)
        } catch (e: Throwable) {
            notice("HopiRules: the saved rules could not be read: ${describe(e)}")
        }
    }

    /** The rule set changed: saves it soon, on another thread. Called on the mutating thread, which may be a request's. */
    internal fun changed() {
        if (storage.load() == null || !on || restoring) return
        if (pending.fetchAndIncrement() != 0) return
        try {
            startBackgroundThread(THREAD) { drain() }
        } catch (e: Throwable) {
            pending.store(0)
            notice("HopiRules: the rules were not saved: ${describe(e)}")
        }
    }

    /**
     * Turns saving on or off, remembered across restarts. Off writes only the marker: a rules
     * file already there stays as it is, and is not read at the next start. On writes the current
     * rules over it. False when this process cannot save, or the write failed.
     */
    public fun setEnabled(enabled: Boolean): Boolean {
        val storage = storage.load() ?: return false
        val done = locked {
            try {
                if (enabled) {
                    // On while saving, so a change made meanwhile is written after this; off again
                    // unless both steps work. The marker goes last: it is never missing while the
                    // file is stale.
                    val before = on
                    on = true
                    try {
                        save(storage)
                        storage.delete(OFF_FILE)
                    } catch (e: Throwable) {
                        on = before
                        throw e
                    }
                } else {
                    storage.write(OFF_FILE, ByteArray(0))
                    on = false
                }
                true
            } catch (e: Throwable) {
                notice("HopiRules: saving rules could not be turned ${if (enabled) "on" else "off"}: ${describe(e)}")
                false
            }
        }
        // The rules' lines carry whether they are saved: viewers following them list again.
        if (done) RuleEngine.republishAfterExhaustion()
        return done
    }

    /** Tests: forgets the storage; its files stay. */
    internal fun detach() {
        storage.store(null)
        pending.store(0)
        on = true
        restoring = false
        emit = null
        maxSavedBodyBytes = RuleLimits.MAX_TOTAL_BODY_BYTES
    }

    /** Writes until no change arrived during the last write; one such loop runs at a time. */
    private fun drain() {
        while (true) {
            val seen = pending.load()
            locked {
                val storage = storage.load()
                if (storage != null && on) {
                    try {
                        save(storage)
                    } catch (e: Throwable) {
                        notice("HopiRules: the rules were not saved: ${describe(e)}")
                    }
                }
            }
            if (pending.addAndFetch(-seen) == 0) return
        }
    }

    /**
     * The file: a header line, then one rule per line in the bridge's rule form, values and bodies
     * as they were given. Exhausted rules are left out. A rule whose bodies would take the file past
     * [maxSavedBodyBytes] is only counted. No rules: no file.
     */
    private fun save(storage: RuleStorage) {
        val rules = RuleEngine.list().filterNot { it.exhausted }
        if (rules.isEmpty()) {
            if (storage.exists(RULES_FILE)) storage.delete(RULES_FILE)
            return
        }
        var bodyBytes = 0L
        val saved = rules.filter { rule ->
            val fits = bodyBytes + rule.spec.bodyBytes <= maxSavedBodyBytes
            if (fits) bodyBytes += rule.spec.bodyBytes
            fits
        }
        val text = StringBuilder()
        text.append(
            JsonWriter().beginObject().field("hopiRules", VERSION).field("count", saved.size)
                .field("unsaved", rules.size - saved.size).endObject().toString(),
        ).append('\n')
        for (rule in saved) text.append(RuleJson.specLine(rule.spec)).append('\n')
        storage.write(RULES_FILE, text.toString().encodeToByteArray())
    }

    private class Saved(val rules: List<RuleSpec>, val unsaved: Long)

    private fun restore(storage: RuleStorage) {
        val bytes = storage.read(RULES_FILE, MAX_FILE_BYTES)
        val saved = bytes?.let(::parse)
        if (saved == null) {
            storage.delete(RULES_FILE)
            notice("HopiRules: the saved rules file was unreadable, so it was deleted")
            return
        }
        var restored = 0
        var failed = 0
        restoring = true
        try {
            for (spec in saved.rules) {
                if (RuleEngine.add(spec, restored = true) is RuleResult.Ok) restored++ else failed++
            }
        } finally {
            restoring = false
        }
        notice(restoredNotice(restored, saved.unsaved, failed))
        // The file now says what the engine holds, so the same loss is not reported at every start.
        if (saved.unsaved > 0 || failed > 0) changed()
    }

    /** Null for anything [save] would not have written. */
    private fun parse(bytes: ByteArray): Saved? {
        val lines = bytes.decodeToString().split('\n').filter { it.isNotEmpty() }
        val header = lines.firstOrNull()?.let { parseJsonTree(it) } ?: return null
        if (header["hopiRules"] != VERSION || header["count"] != (lines.size - 1).toLong()) return null
        val rules = lines.drop(1).map { line ->
            val tree = parseJsonTree(line, maxLength = line.length, maxDepth = 6) ?: return null
            (RuleJson.parseRule(tree, NoContext) as? RuleParse.Ok)?.value ?: return null
        }
        return Saved(rules, header["unsaved"] as? Long ?: 0)
    }

    private object NoContext : RuleJsonContext {
        override fun blob(id: Long): ByteArray? = null

        override fun transaction(id: Long): HttpTransaction? = null
    }

    /** Counts only: a rule's match can carry a secret. */
    private fun restoredNotice(restored: Int, unsaved: Long, failed: Int): String = buildString {
        append("HopiRules: ").append(restored).append(if (restored == 1) " rule" else " rules").append(" restored from the last run")
        if (unsaved > 0) append("; ").append(unsaved).append(" over the body size limit ").append(if (unsaved == 1L) "was" else "were").append(" not saved")
        if (failed > 0) append("; ").append(failed).append(" could not be restored")
    }

    private fun notice(text: String) {
        val line = noticeLine(text)
        emit?.invoke(line) ?: emitPlatformLogLine(line)
    }

    private fun describe(error: Throwable): String {
        val name = error::class.simpleName ?: "Throwable"
        val message = error.message
        return if (message.isNullOrEmpty()) name else "$name: $message"
    }

    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
