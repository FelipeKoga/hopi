package dev.koga.hopi.core.json

import dev.koga.hopi.api.HopiInternalApi

/**
 * Parses a JSON object whose values are strings, integers, booleans or null. Anything else
 * (nested containers, fractions, duplicate keys, trailing data, input over [maxLength] chars)
 * yields null. Never throws.
 */
@HopiInternalApi
public fun parseFlatJsonObject(text: String, maxLength: Int = 4096): Map<String, Any?>? =
    parseJsonTree(text, maxLength, maxDepth = 1)
