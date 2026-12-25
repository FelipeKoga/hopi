package dev.koga.hopi.analytics.internal

/**
 * The entries of [params], each value read only when its `value` is asked for. `Map.get` is not an
 * option: on a map in access order (`LinkedHashMap(16, 0.75f, true)`, or one that delegates to it) it
 * is a write, which reorders the app's map and breaks its open iterators. Walking the entries is not.
 */
internal expect fun dispatchEntries(params: Map<*, *>): Iterator<Map.Entry<*, *>>
