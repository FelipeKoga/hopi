package dev.koga.hopi.analytics.internal

/**
 * Kotlin/Native's view of an `NSDictionary`, what a Swift caller's dictionary arrives as, fetches and
 * converts every value while its entries are walked. Its keys are walked instead, and a lookup there
 * changes nothing. A Kotlin map, whose `get` may be the app's own, is walked by entries.
 */
internal actual fun dispatchEntries(params: Map<*, *>): Iterator<Map.Entry<*, *>> =
    if (isFoundationMap(params)) LazyEntries(params) else params.entries.iterator()

/** The view is a class internal to the standard library, and `is NSDictionary` is true for every Kotlin map. */
private fun isFoundationMap(params: Map<*, *>): Boolean =
    params::class.qualifiedName?.startsWith("kotlin.native.internal.") == true

private class LazyEntries(private val params: Map<*, *>) : Iterator<Map.Entry<*, *>> {
    private val keys = params.keys.iterator()

    override fun hasNext(): Boolean = keys.hasNext()

    override fun next(): Map.Entry<*, *> = LazyEntry(params, keys.next())
}

private class LazyEntry(private val params: Map<*, *>, override val key: Any?) : Map.Entry<Any?, Any?> {
    override val value: Any? get() = params[key]
}
