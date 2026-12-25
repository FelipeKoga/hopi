package dev.koga.hopi.analytics.internal

import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsLimits
import dev.koga.hopi.core.analytics.AnalyticsRedaction
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Turns one call of the app's dispatcher into an event of provider `app`, on the caller's thread.
 *
 * The app's map is walked, never looked up, so it stays as it was ([dispatchEntries]). A value is read
 * only for a selected field that names no credential; a credential's shows as
 * [AnalyticsLimits.REDACTED], and the start's `unsafeDisableRedaction()` does not reach here. Of any
 * other entry only the key is seen, compared when it is a string. The walk ends once every field is
 * found, or at [MAX_SCANNED] entries or [MAX_READ_TIME]. A value is kept only when it is a scalar
 * (string, boolean, integer or floating-point number, null, and Foundation's equivalents); nothing is
 * asked of any other object. The strings are then cut to the bounds of [AnalyticsCopy].
 *
 * A field left out because of its type or a failing read marks the event partial, and so does a walk
 * that ended before every field was found; a field the call did not have does not.
 */
internal class DispatchProjection(
    credentialKeys: Collection<String>,
    private val clock: TimeSource = TimeSource.Monotonic,
) {
    // Preserve the original redaction policy for complete keys, including separator-only names
    // such as "_". An empty normalized key must not match a segment of an unrelated field.
    private val wholeKeys = AnalyticsRedaction(credentialKeys, enabled = true)
    private val credentials = AnalyticsRedaction(
        credentialKeys.map { it.replace(".", "") }.filter { it.any(Char::isLetterOrDigit) },
        enabled = true,
    )

    /** The last list seen: each instrumented dispatcher passes one constant, and an app rarely has two. */
    @Volatile
    private var lastSelection: Selection? = null

    /** The event, or null, with nothing read, when [fields] is not a valid list. */
    fun event(name: String?, params: Map<*, *>?, fields: String, timeMs: Long): AnalyticsEvent? {
        val selection = selection(fields) ?: return null
        val kept = LinkedHashMap<String, Any?>()
        val complete = params == null || selection.fields.isEmpty() || project(params, selection, kept)
        val copy = AnalyticsCopy.event(PROVIDER, name ?: NO_NAME, kept, emptyMap(), timeMs)
        if (complete) return copy
        return AnalyticsEvent(copy.seq, copy.timeMs, copy.provider, copy.name, copy.params, copy.extras, partial = true, copy.approxBytes)
    }

    /** Fills [kept] from [params], in the order the fields were selected; false when one may have been left out. */
    private fun project(params: Map<*, *>, selection: Selection, kept: MutableMap<String, Any?>): Boolean {
        val start = clock.markNow()
        val missing = HashSet(selection.fields)
        val found = HashMap<String, Any?>()
        var complete = true
        try {
            val entries = dispatchEntries(params)
            var scanned = 0
            while (missing.isNotEmpty() && entries.hasNext()) {
                // One step of the app's own map cannot be interrupted, the rest can be skipped.
                if (scanned == MAX_SCANNED || start.elapsedNow() >= MAX_READ_TIME) {
                    complete = false
                    break
                }
                scanned++
                val entry = entries.next()
                val key = entry.key
                // The length first: hashing a string costs its length.
                if (key !is String || key.length > MAX_FIELD_CHARS || !missing.remove(key)) continue
                if (key in selection.credentials) {
                    found[key] = AnalyticsLimits.REDACTED
                } else if (!readScalar(entry, key, found)) {
                    complete = false
                }
            }
        } catch (_: Exception) {
            // Such as another thread changing the map: what was found before stays.
            complete = false
        }
        for (field in selection.fields) if (field in found) kept[field] = found[field]
        return complete
    }

    /** Puts the value of [entry] in [found]; false when it is no scalar or cannot be read. */
    private fun readScalar(entry: Map.Entry<*, *>, key: String, found: MutableMap<String, Any?>): Boolean = try {
        val scalar = scalarOrSelf(entry.value)
        isScalar(scalar).also { if (it) found[key] = scalar }
    } catch (_: Exception) {
        false
    }

    private fun selection(csv: String): Selection? {
        lastSelection?.let { if (it.csv == csv) return it }
        val fields = dispatchFields(csv) ?: return null
        return Selection(csv, fields, fields.filterTo(HashSet(), ::isCredential)).also { lastSelection = it }
    }

    /**
     * Dots separate the parts of a flattened name, which the redaction's keys do not know: any run of
     * parts that spells a credential makes the field one (`user.password`, `private.key.data`,
     * `user.api.key.value`). A field has at most 32 parts that are not empty, so at most 528 runs, and
     * they are compared once per list, not per event.
     */
    private fun isCredential(field: String): Boolean {
        if (wholeKeys.isCredential(field)) return true
        val parts = field.split('.').filter { it.isNotEmpty() }
        for (first in parts.indices) {
            val run = StringBuilder(field.length)
            for (last in first until parts.size) {
                if (credentials.isCredential(run.append(parts[last]).toString())) return true
            }
        }
        return false
    }

    /** A valid list, taken apart once. */
    private class Selection(val csv: String, val fields: List<String>, val credentials: Set<String>)

    private fun scalarOrSelf(value: Any?): Any? = if (value == null || isScalar(value)) value else plainPlatformValue(value)

    private fun isScalar(value: Any?): Boolean = when (value) {
        null, is String, is Boolean, is Long, is Int, is Short, is Byte, is Double, is Float -> true
        else -> false
    }

    private companion object {
        const val PROVIDER = "app"
        const val NO_NAME = "<null>"

        /** Entries of the app's map looked at, as many as a manual event keeps. */
        const val MAX_SCANNED = AnalyticsLimits.MAX_ENTRIES

        /** Under one frame at 60 Hz; walking an ordinary map takes a small fraction of it. */
        val MAX_READ_TIME = 10.milliseconds
    }
}

private const val MAX_FIELDS = 32
private const val MAX_FIELD_CHARS = 64

/**
 * The names in [csv], or null when it is not exactly 0 to 32 names of `[A-Za-z_][A-Za-z0-9_.-]{0,63}`
 * separated by commas. The build validates the list; a wrong one here selects nothing.
 */
internal fun dispatchFields(csv: String): List<String>? {
    if (csv.isEmpty()) return emptyList()
    if (csv.length > MAX_FIELDS * (MAX_FIELD_CHARS + 1) - 1) return null
    val names = csv.split(',')
    return names.takeIf { it.size <= MAX_FIELDS && it.all(::isFieldName) }
}

private fun isFieldName(name: String): Boolean =
    name.length in 1..MAX_FIELD_CHARS && (isAsciiLetter(name[0]) || name[0] == '_') &&
        name.all { isAsciiLetter(it) || it in '0'..'9' || it == '_' || it == '.' || it == '-' }

private fun isAsciiLetter(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'
