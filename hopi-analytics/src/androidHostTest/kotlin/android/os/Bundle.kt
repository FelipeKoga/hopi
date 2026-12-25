package android.os

/**
 * Stands in for Android's `Bundle` in the host tests, where the SDK's is a stub that holds nothing;
 * the test classes come before that stub on the classpath. It has what `bundleEntries` calls, plus
 * [failing] and [unreadable] for a value, or a whole Bundle, that cannot be unparcelled. [reads]
 * counts what was read from this instance, not from its copies.
 */
class Bundle() {
    private val map = LinkedHashMap<String?, Any?>()
    private val failing = HashSet<String?>()
    private var unreadable = false
    var reads: Int = 0
        private set

    constructor(source: Bundle) : this() {
        map.putAll(source.map)
        failing += source.failing
        unreadable = source.unreadable
    }

    fun put(key: String?, value: Any?): Bundle = apply { map[key] = value }

    fun putFailing(key: String): Bundle = apply {
        map[key] = null
        failing += key
    }

    fun makeUnreadable(): Bundle = apply { unreadable = true }

    fun keySet(): Set<String?> {
        reads++
        if (unreadable) throw IllegalStateException("BadParcelableException")
        return map.keys
    }

    fun get(key: String?): Any? {
        reads++
        if (key in failing) throw IllegalStateException("BadParcelableException: $key")
        return map[key]
    }

    /** The entries as they are, for asserting that the hook changed none. */
    fun contents(): Map<String?, Any?> = LinkedHashMap(map)
}
