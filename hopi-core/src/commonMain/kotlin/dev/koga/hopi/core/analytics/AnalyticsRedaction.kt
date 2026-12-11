package dev.koga.hopi.core.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.redact.Redactor
import dev.koga.hopi.core.redact.bodyFieldKey

/**
 * Redacts the credential keys of analytics events before they are stored, so no surface has them
 * (docs/design/analytics-debugger.md, "Privacy"). The keys are [Redactor.DEFAULT_BODY_FIELDS]
 * without `sessionid` (a session ID is shown), plus `api_secret` and [extraKeys] (the start's
 * redacted query parameters; a session ID the app lists there is redacted like any other). A key matches when, ignoring case, `_` and `-`, it equals one of them
 * as a whole, at any depth: in params, in extras, in nested maps and in the maps inside lists. The
 * value of such a key shows as [AnalyticsLimits.REDACTED], whatever its type. Every other value is
 * shown as it is. [enabled] is false only after `unsafeDisableRedaction()`.
 */
@HopiInternalApi
public class AnalyticsRedaction(
    extraKeys: Collection<String> = emptyList(),
    private val enabled: Boolean = true,
) {
    private val keys: Set<String> =
        HashSet<String>().apply {
            (Redactor.DEFAULT_BODY_FIELDS + "api_secret").mapTo(this) { bodyFieldKey(it) }
            // The default list holds it for HTTP bodies; here only the app's own list hides it.
            remove(SESSION_ID)
            extraKeys.mapTo(this) { bodyFieldKey(it.trim()) }
        }

    /** True for a key that names a credential: case, `_` and `-` do not count. */
    public fun isCredential(key: String): Boolean = enabled && bodyFieldKey(key) in keys

    /** A copy of [map] with each credential's value replaced; nested maps and lists are copied too. */
    public fun redact(map: Map<String, Any?>): Map<String, Any?> {
        if (!enabled) return map
        val out = LinkedHashMap<String, Any?>(map.size)
        for ((key, value) in map) {
            out[key] = if (isCredential(key)) AnalyticsLimits.REDACTED else redactValue(value)
        }
        return out
    }

    private fun redactValue(value: Any?): Any? = when (value) {
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>(value.size)
            for ((key, nested) in value) {
                val text = key as? String ?: continue
                out[text] = if (isCredential(text)) AnalyticsLimits.REDACTED else redactValue(nested)
            }
            out
        }
        is List<*> -> value.map { redactValue(it) }
        else -> value
    }

    private companion object {
        const val SESSION_ID = "sessionid"
    }
}
