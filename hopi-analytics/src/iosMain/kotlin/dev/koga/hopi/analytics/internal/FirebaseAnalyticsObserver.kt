package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.analytics.internal.firebase.hopi_fa_install
import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.analytics.AnalyticsLimits
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * Tracks each event the app sends through the Firebase SDK's public `Analytics.logEvent`
 * (`+[FIRAnalytics logEventWithName:parameters:]`) as provider `firebase`, with the bounds and the
 * redaction of any other [HopiAnalytics.track] call. The SDK still runs once per call, with the
 * caller's own arguments. Events the SDK logs by itself do not go through that method and are not shown.
 *
 * Nothing is observed until this is called, which the start does after the analytics runtime is
 * registered and only when the app opted in. True once the SDK is observed, also on later calls;
 * false, changing nothing, when the app has no Firebase Analytics or a version with another signature.
 */
@HopiInternalApi
public fun installFirebaseAnalyticsObserver(): Boolean = observeLogEvent("FIRAnalytics")

/** [installFirebaseAnalyticsObserver] on the class named [className]; the process observes one class. */
@OptIn(ExperimentalForeignApi::class)
internal fun observeLogEvent(className: String): Boolean = hopi_fa_install(
    class_name = className,
    max_entries = AnalyticsLimits.MAX_ENTRIES,
    max_values = AnalyticsLimits.MAX_NESTED_VALUES,
    max_depth = AnalyticsLimits.MAX_DEPTH,
    max_chars = AnalyticsLimits.MAX_STRING_CHARS,
) { name, parameters ->
    // The library's snapshot has string keys only.
    @Suppress("UNCHECKED_CAST")
    HopiAnalytics.track("firebase", name.orEmpty(), parameters.orEmpty() as Map<String, Any?>)
}
