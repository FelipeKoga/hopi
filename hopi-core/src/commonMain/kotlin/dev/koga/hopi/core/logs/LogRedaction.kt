package dev.koga.hopi.core.logs

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.redact.Redactor
import dev.koga.hopi.core.redact.bodyFieldKey
import dev.koga.hopi.core.redact.redactJsonFields

/**
 * Free text shared by logs and analytics. Match credential fields ignoring case, '_' and '-'.
 * A header can contain several cookies or a whole authentication exchange on the same line.
 * For other unquoted values, keep the surrounding text (a query string, a data class, etc.).
 */
@HopiInternalApi
public class LogRedaction(
    extraKeys: Collection<String> = emptyList(),
    private val enabled: Boolean = true,
) {
    private val headers = (Redactor.DEFAULT_HEADERS + extraKeys).mapTo(HashSet()) { bodyFieldKey(it.trim()) }
    private val customNames = extraKeys.map { it.trim() }.filter { name -> name.any { !isKeyChar(it) } }
    private val keys = HashSet<String>().apply {
        Redactor.DEFAULT_BODY_FIELDS.mapTo(this) { bodyFieldKey(it) }
        // Analytics session IDs are shown unless the app explicitly configured that key.
        remove("sessionid")
        addAll(headers)
    }
    private val urls = Redactor.create(queryParameters = headers)

    internal fun isCredential(key: String): Boolean = bodyFieldKey(key) in keys

    /** [text] with each credential replaced. */
    public fun redact(text: String): String = redact(text, truncated = false)

    internal fun redact(text: String, truncated: Boolean): String {
        if (!enabled || text.isEmpty()) return text
        // Most analytics values are short labels, with no key, URL or token to inspect.
        if (':' !in text && '=' !in text) return redactBearer(text)
        val bounded = if (truncated) maskCutAuthority(text) else text
        val json = if ('{' in bounded && '"' in bounded) redactJsonFields(bounded, keys) else bounded
        return redactBearer(redactKeys(urls.textMentioning(json, "")))
    }

    /** A cut before the '@' leaves the username and password looking like a host and port. */
    private fun maskCutAuthority(text: String): String {
        val scheme = text.lastIndexOf("://")
        if (scheme < 0) return text
        val start = scheme + 3
        for (i in start until text.length) {
            if (text[i].isWhitespace() || text[i] in "/?#\"'<>") return text
        }
        return text.substring(0, start) + Redactor.REDACTED
    }

    private fun redactKeys(text: String): String {
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (text[i] != '=' && text[i] != ':') {
                i++
                continue
            }
            val span = credentialSpan(text, i)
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

    /** The name before the separator determines how far its value extends. */
    private fun credentialSpan(text: String, at: Int): IntRange? {
        var end = at
        while (end > 0 && text[end - 1] in " \t") end--
        val quotedKey = end > 0 && text[end - 1] in "\"'"
        while (end > 0 && text[end - 1] in "\"'\\") end--
        var start = end
        while (start > 0 && isKeyChar(text[start - 1])) start--
        // A configured header can include other punctuation, for example X.Partner.Ref.
        for (name in customNames) {
            val from = end - name.length
            if (from in 0 until start && (from == 0 || !isKeyChar(text[from - 1])) &&
                text.regionMatches(from, name, 0, name.length, ignoreCase = true)
            ) start = from
        }
        if (start == end) return null
        val key = bodyFieldKey(text.subSequence(start, end))
        val query = text[at] == '=' && start > 0 && text[start - 1] in "?&#;"
        if (key !in keys && !(query && urls.isRedactedQueryParameter(key))) return null
        var i = at + 1
        // `==` is a comparison, `::` a scope.
        if (i < text.length && text[i] == text[at]) return null
        while (i < text.length && text[i] in " \t") i++
        if (i >= text.length) return null
        if (query && text.startsWith(Redactor.REDACTED + "#", i)) return null
        if (!query && key in headers && (!quotedKey || text[i] !in "\"'\\")) {
            if (text[at] == '=' && !quotedKey) {
                assignment(text, key, start, end, i)?.let { return it }
            }
            return header(text, i)
        }
        val escaped = i + 1 < text.length && text[i] == '\\' && text[i + 1] in "\"'"
        if (escaped) i++
        return when (val first = text[i]) {
            '"', '\'' -> quoted(text, i + 1, first, escaped)
            '{' -> null
            '[' -> {
                var endValue = i + 1
                while (endValue < text.length && text[endValue] != ']' && text[endValue] != '\n') endValue++
                span(i + 1, endValue)
            }
            else -> span(i, wordEnd(text, i))
        }
    }

    // Log and analytics configurations supply headers and extra fields together. Recognize a
    // simple Kotlin property or apiKey=value only when another assignment bounds the value.
    // A space by itself is never enough to end a header, cookie or multi-word credential.
    private fun assignment(text: String, key: String, start: Int, end: Int, from: Int): IntRange? {
        if (key in HEADER_ONLY || (start until end).any { !text[it].isLetterOrDigit() && text[it] != '_' }) return null
        val last = wordEnd(text, from)
        if (last == from || last == text.length || text[from] in "{[\\" || text[last - 1] == '\\') return null
        if (SCHEMES.any { it.length == last - from && text.regionMatches(from, it, 0, it.length, ignoreCase = true) }) return null
        var next = last
        if (text[next] == ',') {
            var before = start
            while (before > 0 && text[before - 1] in " \t") before--
            if (before == 0 || text[before - 1] !in "(,") return null
            next++
        } else if (key != "apikey" || text[next] !in " \t") return null
        while (next < text.length && text[next] in " \t") next++
        val name = next
        while (next < text.length && isKeyChar(text[next])) next++
        if (next == name || next >= text.length || text[next] != '=') return null
        return from until last
    }

    private fun header(text: String, from: Int): IntRange? {
        var end = from
        while (end < text.length && text[end] != '\n' && text[end] != '\r') end++
        // Preserve a familiar scheme, never guess where credentials of an unknown scheme end.
        val first = wordEnd(text, from)
        val scheme = text.substring(from, first)
        if (first < end && text[first] in " \t" && SCHEMES.any { it.equals(scheme, ignoreCase = true) }) {
            var start = first + 1
            while (start < end && text[start] in " \t") start++
            return span(start, end)
        }
        return span(from, end)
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

    private fun wordEnd(text: String, from: Int): Int {
        var end = from
        while (end < text.length && !text[end].isWhitespace() && text[end] !in VALUE_ENDS) end++
        return end
    }

    private fun span(start: Int, end: Int): IntRange? = if (end > start) start until end else null

    /** `Bearer <token>` without a key before it, and bare JSON Web Tokens. */
    private fun redactBearer(text: String): String {
        var result = text
        if ((' ' in result || '\t' in result) && result.contains("bearer", ignoreCase = true)) {
            result = BEARER.replace(result) { match ->
                val token = match.groupValues[2]
                if (token.equals("authentication", ignoreCase = true)) match.value else match.groupValues[1] + Redactor.REDACTED
            }
        }
        if ('.' in result && result.contains("eyJ")) result = JWT.replace(result, Redactor.REDACTED)
        return result
    }

    private fun isKeyChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '-'

    private companion object {
        val HEADER_ONLY = Redactor.DEFAULT_HEADERS.mapTo(HashSet(), ::bodyFieldKey) - "apikey"
        const val VALUE_ENDS = "&,;)]}\"'"
        val SCHEMES = listOf("Bearer", "Basic", "Token", "ApiKey", "Digest")
        val BEARER = Regex("(?i)\\b(bearer[ \\t]+)([A-Za-z0-9._~+/=-]+)")
        val JWT = Regex("eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]*")
    }
}
