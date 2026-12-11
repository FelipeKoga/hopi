package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.analytics.AnalyticsRedaction
import dev.koga.hopi.core.redact.Redactor

/**
 * Redacts credentials from a log line before it is stored (docs/design/logs-viewer.md,
 * "Privacy"). The key names and how they compare are [AnalyticsRedaction]'s, so logs and analytics
 * hide the same keys. A log line is free text, so this is a best effort: it finds
 *
 * - a credential key followed by `=` or `:`, quoted or not, plain, JSON or escaped JSON, in query
 *   strings and in `toString()` output;
 * - the credential after `Bearer`, and JSON Web Tokens, wherever they are.
 *
 * An unquoted value ends at white space or at `& , ; ) ] }`. [enabled] is false only after
 * `unsafeDisableRedaction()`.
 */
@HopiInternalApi
public class LogRedaction(
    extraKeys: Collection<String> = emptyList(),
    private val enabled: Boolean = true,
) {
    private val keys = AnalyticsRedaction(extraKeys, enabled)

    /** [text] with each credential replaced; [text] itself when none was found. */
    public fun redact(text: String): String = if (!enabled) text else redactBearer(redactKeys(text))

    private fun redactKeys(text: String): String {
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (text[i] != '=' && text[i] != ':') {
                i++
                continue
            }
            if (!isCredentialBefore(text, i)) {
                i++
                continue
            }
            val span = valueAfter(text, i + 1)
            if (span == null) {
                i++
                continue
            }
            val builder = out ?: StringBuilder(text.length).also { out = it }
            builder.append(text, copied, span.first).append(Redactor.REDACTED)
            copied = span.last + 1
            i = copied
        }
        val result = out ?: return text
        result.append(text, copied, text.length)
        return result.toString()
    }

    /** True when the word that ends just before the separator at [at] names a credential. */
    private fun isCredentialBefore(text: String, at: Int): Boolean {
        var end = at
        while (end > 0 && (text[end - 1] == ' ' || text[end - 1] == '"' || text[end - 1] == '\'' || text[end - 1] == '\\')) end--
        var start = end
        while (start > 0 && end - start <= MAX_KEY_CHARS && isKeyChar(text[start - 1])) start--
        if (start == end || end - start > MAX_KEY_CHARS) return false
        return keys.isCredential(text.substring(start, end))
    }

    /** The characters of the value that starts at or after [from], or null when there is none. */
    private fun valueAfter(text: String, from: Int): IntRange? {
        var i = from
        // `==` is a comparison, `::` a scope, not a key and its value.
        if (i < text.length && (text[i] == '=' || text[i] == ':')) return null
        while (i < text.length && text[i] == ' ') i++
        val escaped = i + 1 < text.length && text[i] == '\\' && (text[i + 1] == '"' || text[i + 1] == '\'')
        if (escaped) i++
        if (i >= text.length) return null
        return when (val first = text[i]) {
            '"', '\'' -> quoted(text, i + 1, first, escaped)
            // An object's own members are checked as the scan goes on.
            '{' -> null
            '[' -> {
                var end = i + 1
                while (end < text.length && text[end] != ']' && text[end] != '\n') end++
                span(i + 1, end)
            }
            else -> unquoted(text, i)
        }
    }

    private fun quoted(text: String, from: Int, quote: Char, escaped: Boolean): IntRange? {
        var end = from
        while (end < text.length && text[end] != '\n') {
            if (escaped) {
                if (text[end] == '\\' && end + 1 < text.length && text[end + 1] == quote) break
            } else {
                if (text[end] == '\\') {
                    end += 2
                    continue
                }
                if (text[end] == quote) break
            }
            end++
        }
        return span(from, minOf(end, text.length))
    }

    private fun unquoted(text: String, from: Int): IntRange? {
        var end = wordEnd(text, from)
        val word = text.substring(from, end)
        // `Authorization: Bearer abc`: the scheme stays, what follows it goes.
        if (SCHEMES.any { it.equals(word, ignoreCase = true) } && end < text.length && text[end] == ' ') {
            val start = end + 1
            if (word.equals("Digest", ignoreCase = true)) {
                var line = start
                while (line < text.length && text[line] != '\n') line++
                return span(start, line)
            }
            end = wordEnd(text, start)
            return span(start, end)
        }
        return span(from, end)
    }

    private fun wordEnd(text: String, from: Int): Int {
        var end = from
        while (end < text.length && !text[end].isWhitespace() && text[end] !in VALUE_ENDS) end++
        return end
    }

    private fun span(start: Int, end: Int): IntRange? {
        if (end <= start) return null
        // Redacted already (by the app, or by this pass).
        return start until end
    }

    /** `Bearer <token>` without a key before it, and bare JSON Web Tokens. */
    private fun redactBearer(text: String): String {
        var result = text
        if (result.contains("bearer ", ignoreCase = true)) {
            result = BEARER.replace(result) { match ->
                val token = match.groupValues[2]
                // A word such as "Bearer authentication" is prose.
                if (token.length < 20 && token.all { it.isLetter() }) match.value else match.groupValues[1] + Redactor.REDACTED
            }
        }
        if (result.contains("eyJ")) result = JWT.replace(result, Redactor.REDACTED)
        return result
    }

    private fun isKeyChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '-'

    private companion object {
        const val MAX_KEY_CHARS = 40
        const val VALUE_ENDS = "&,;)]}\"'"
        val SCHEMES = listOf("Bearer", "Basic", "Token", "ApiKey", "Digest")
        val BEARER = Regex("(?i)\\b(bearer )([A-Za-z0-9._~+/=-]{8,})")
        val JWT = Regex("eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]*")
    }
}
