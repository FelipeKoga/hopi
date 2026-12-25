package dev.koga.hopi.analytics.internal

import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsLimits
import dev.koga.hopi.core.analytics.AnalyticsRedaction
import dev.koga.hopi.core.redact.Redactor
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Turns a Kotlin track or destination call into an event of provider `app` on the caller's thread.
 *
 * Iterating entries preserves access order in the app's map ([dispatchEntries]). For credential
 * keys, Hopi writes [AnalyticsLimits.REDACTED] without reading the value, even after
 * `unsafeDisableRedaction()`. The scan stops once every selected field is found or [MAX_FIELDS]
 * have been kept, or at [MAX_SCANNED] entries or [MAX_READ_TIME]. Only scalar values are kept (strings,
 * booleans, numbers, null and their Foundation equivalents). [AnalyticsCopy] bounds string length.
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
    private val wholeKeys = AnalyticsRedaction(credentialKeys + Redactor.DEFAULT_HEADERS, enabled = true)
    private val credentials = AnalyticsRedaction(
        credentialKeys.map { it.replace(".", "") }.filter { it.any(Char::isLetterOrDigit) } + Redactor.DEFAULT_HEADERS,
        enabled = true,
    )
    // App keys can also contain spaces, brackets and other separators. Match configured keys
    // such as "partner id" in "profile[partner id]" without changing destination matching.
    private val appCredentials = if (credentialKeys.any { it.any(::isExtraSeparator) }) {
        AnalyticsRedaction(
            credentialKeys.map { it.filter(Char::isLetterOrDigit) }.filter { it.isNotEmpty() } + Redactor.DEFAULT_HEADERS,
            enabled = true,
        )
    } else credentials

    /** The same destination reuses its field list across calls. */
    @Volatile
    private var lastSelection: Selection? = null

    /**
     * A null [fields] captures the app's parameters in map order. An empty list captures only the
     * name. An invalid destination list returns null without touching the map.
     */
    fun event(name: String, params: Map<*, *>, fields: String?, timeMs: Long): AnalyticsEvent? {
        val selection = fields?.let { selection(it) ?: return null }
        val kept = LinkedHashMap<String, Any?>()
        val complete = selection?.fields?.isEmpty() == true || project(params, selection, kept)
        val copy = AnalyticsCopy.event(PROVIDER, name, kept, emptyMap(), timeMs)
        if (complete) return copy
        return AnalyticsEvent(copy.seq, copy.timeMs, copy.provider, copy.name, copy.params, copy.extras, partial = true, copy.approxBytes)
    }

    /** Fills [kept] from [params]. Only a destination needs to restore its selection order. */
    private fun project(params: Map<*, *>, selection: Selection?, kept: MutableMap<String, Any?>): Boolean {
        val start = clock.markNow()
        val missing = selection?.let { HashSet(it.fields) }
        val found = if (selection == null) kept else HashMap<String, Any?>()
        var complete = true
        try {
            val entries = dispatchEntries(params)
            var scanned = 0
            while ((missing == null || missing.isNotEmpty()) && entries.hasNext()) {
                // One step of the app's own map cannot be interrupted, the rest can be skipped.
                if (found.size == MAX_FIELDS || scanned == MAX_SCANNED || start.elapsedNow() >= MAX_READ_TIME) {
                    complete = false
                    break
                }
                scanned++
                val entry = entries.next()
                val key = entry.key
                // The length first: hashing a string costs its length.
                if (key !is String || key.length !in 1..MAX_FIELD_CHARS) {
                    if (selection == null) complete = false
                    continue
                }
                if (missing != null && !missing.remove(key)) continue
                val masked = if (selection == null) isCredential(key, app = true) else key in selection.credentials
                if (masked) {
                    found[key] = AnalyticsLimits.REDACTED
                } else if (!readScalar(entry, key, found)) {
                    complete = false
                }
            }
        } catch (_: Exception) {
            // Such as another thread changing the map: what was found before stays.
            complete = false
        }
        if (selection != null) {
            for (field in selection.fields) if (field in found) kept[field] = found[field]
        }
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
        return Selection(csv, fields, fields.filterTo(HashSet()) { isCredential(it) }).also { lastSelection = it }
    }

    /**
     * Dots separate the parts of a flattened name, which the redaction's keys do not know: any run of
     * parts that spells a credential makes the field one (`user.password`, `private.key.data`,
     * `user.api.key.value`). A field has at most 32 parts that are not empty, so at most 528 runs, and
     * a destination compares them once per list. App events check their keys during the bounded scan.
     */
    private fun isCredential(field: String, app: Boolean = false): Boolean {
        if (wholeKeys.isCredential(field)) return true
        val keys = if (app) appCredentials else credentials
        val dotted = if (app && field.any(::isExtraSeparator)) {
            buildString(field.length) { for (c in field) append(if (isExtraSeparator(c)) '.' else c) }
        } else field
        if ('.' !in dotted) return keys.isCredential(dotted)
        val parts = dotted.split('.').filter { it.isNotEmpty() }
        for (first in parts.indices) {
            val run = StringBuilder(field.length)
            for (last in first until parts.size) {
                if (keys.isCredential(run.append(parts[last]).toString())) return true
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

        /** Entries of the app's map looked at, as many as a manual event keeps. */
        const val MAX_SCANNED = AnalyticsLimits.MAX_ENTRIES

        /** Under one frame at 60 Hz; walking an ordinary map takes a small fraction of it. */
        val MAX_READ_TIME = 10.milliseconds
    }
}

private const val MAX_FIELDS = 32
private const val MAX_FIELD_CHARS = 64

private fun isExtraSeparator(c: Char): Boolean = !c.isLetterOrDigit() && c != '_' && c != '-' && c != '.'

/**
 * The names in [csv], or null when it is not exactly 0 to 32 names of `[A-Za-z_][A-Za-z0-9_.-]{0,63}`
 * separated by commas. The destination validates the list before joining the names.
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
