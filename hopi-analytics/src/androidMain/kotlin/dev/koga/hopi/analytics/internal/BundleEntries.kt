package dev.koga.hopi.analytics.internal

import android.os.Bundle
import dev.koga.hopi.core.analytics.AnalyticsLimits

/** What a value shows as when Android cannot read it back from its parcel, such as a class this app lacks. */
internal const val UNREADABLE: String = "<unreadable>"

/** Firebase's items may contain nested Bundles. Keep Bundles in manual track calls opaque. */
private class FirebaseParams : LinkedHashMap<String, Any?>(), SdkParams {
    override fun plainValue(value: Any): Any? = when (value) {
        is Bundle -> bundleEntries(value) ?: UNREADABLE
        is Char -> value.toString()
        is CharSequence -> value.take(AnalyticsLimits.MAX_STRING_CHARS + 1).toString()
        else -> value
    }
}

/**
 * The entries of [bundle], their values as they are, or null when it cannot be read. [AnalyticsCopy]
 * applies the bounds; this stops at one entry over its limit per map, enough for it to mark the event
 * partial.
 *
 * It reads a shallow copy. Reading a Bundle that came from another process unparcels it in place,
 * and a failure there empties it, which the app's own reader would then see instead of its error.
 */
internal fun bundleEntries(bundle: Bundle): Map<String, Any?>? = try {
    val copy = Bundle(bundle)
    val entries = FirebaseParams()
    for (key: String? in copy.keySet()) {
        entries[key.toString()] = copy.read(key)
        if (entries.size > AnalyticsLimits.MAX_ENTRIES) break
    }
    entries
} catch (_: RuntimeException) {
    null
}

/** One value; from Android 13 on each is unparcelled by itself, so one that fails loses only itself. */
@Suppress("DEPRECATION") // The typed getters need the type, which only the app knows.
private fun Bundle.read(key: String?): Any? = try {
    get(key)
} catch (_: RuntimeException) {
    UNREADABLE
}
