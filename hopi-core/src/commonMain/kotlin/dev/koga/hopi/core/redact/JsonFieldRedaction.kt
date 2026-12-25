package dev.koga.hopi.core.redact

/** [name] as body field names compare: lowercase, without `_` and `-` (`accessToken` is `access_token`). */
internal fun bodyFieldKey(name: CharSequence): String = buildString(name.length) {
    for (c in name) appendFieldChar(c)
}

private fun StringBuilder.appendFieldChar(c: Char) {
    if (c != '_' && c != '-') append(c.lowercaseChar())
}

/**
 * [text] (JSON, possibly truncated) with the value of every member whose key is in [names] (as
 * [bodyFieldKey]s) replaced by `"<redacted>"`, including whole objects and arrays. Strings are skipped
 * whole, so a key quoted inside a string is not a key. Returns [text] itself when nothing matched.
 */
internal fun redactJsonFields(text: String, names: Set<String>): String {
    val maxKeyLength = names.maxOfOrNull { it.length } ?: return text
    var out: StringBuilder? = null
    var cursor = 0
    var i = 0
    val n = text.length
    while (i < n) {
        if (text[i] != '"') {
            i++
            continue
        }
        val keyEnd = jsonStringEnd(text, i)
        if (keyEnd < 0) break
        var j = keyEnd
        while (j < n && text[j].isWhitespace()) j++
        if (j >= n || text[j] != ':') {
            i = keyEnd
            continue
        }
        j++
        while (j < n && text[j].isWhitespace()) j++
        if (j < n && jsonFieldKey(text, i + 1, keyEnd - 1, maxKeyLength) in names) {
            val valueEnd = when (text[j]) {
                '{', '[' -> containerEnd(text, j)
                // A string cut by truncation runs to the end.
                '"' -> jsonStringEnd(text, j).let { if (it < 0) n else it }
                else -> {
                    var k = j
                    while (k < n && text[k] != ',' && text[k] != '}' && text[k] != ']' && !text[k].isWhitespace()) k++
                    k
                }
            }
            if (valueEnd > j) {
                val builder = out ?: StringBuilder(n - (valueEnd - j) + Redactor.REDACTED.length + 2).also { out = it }
                builder.append(text, cursor, j).append('"').append(Redactor.REDACTED).append('"')
                cursor = valueEnd
                i = valueEnd
                continue
            }
        }
        i = j
    }
    val result = out ?: return text
    result.append(text, cursor, n)
    return result.toString()
}

/** Decode escapes before comparing. Only the longest configured, normalized key needs to fit. */
private fun jsonFieldKey(text: String, start: Int, end: Int, maxLength: Int): String? {
    val key = StringBuilder(minOf(end - start, maxLength))
    var i = start
    while (i < end) {
        var c = text[i++]
        if (c == '\\') {
            if (i == end) return null
            c = when (val escape = text[i++]) {
                '"', '\\', '/' -> escape
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    if (end - i < 4) return null
                    var code = 0
                    repeat(4) {
                        val digit = text[i++].digitToIntOrNull(16) ?: return null
                        code = (code shl 4) or digit
                    }
                    code.toChar()
                }
                else -> return null
            }
        }
        key.appendFieldChar(c)
        if (key.length > maxLength) return null
    }
    return key.toString()
}

/** Skip a sensitive subtree in constant space. A truncated container or string consumes the tail. */
private fun containerEnd(text: String, start: Int): Int {
    var depth = 1
    var i = start + 1
    while (i < text.length) {
        when (text[i]) {
            '{', '[' -> depth++
            '}', ']' -> if (--depth == 0) return i + 1
            '"' -> {
                i = jsonStringEnd(text, i)
                if (i < 0) return text.length
                continue
            }
        }
        i++
    }
    return text.length
}

/** The index after the string that opens at [start] (a `"`), or -1 when it is not closed. */
private fun jsonStringEnd(text: String, start: Int): Int {
    var i = start + 1
    while (i < text.length) {
        when (text[i]) {
            '\\' -> i += 2
            '"' -> return i + 1
            else -> i++
        }
    }
    return -1
}
