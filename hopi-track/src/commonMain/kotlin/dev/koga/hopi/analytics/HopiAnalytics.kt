package dev.koga.hopi.analytics

import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * Shared Kotlin entry point for the app's analytics service. These methods are empty in Release.
 * The Hopi plugin selects the matching implementation in hopi-api for instrumented Debug builds.
 * Kotlin evaluates arguments before calling either implementation. Reuse the app's existing map.
 */
@OptIn(ExperimentalObjCRefinement::class)
@HiddenFromObjC
public object HopiAnalytics {
    /** Records the name of an authorized event in Debug when analytics is enabled. */
    public fun track(name: String): Unit = Unit

    /** Pass only parameters that may be inspected in Debug. Release never reads the map. */
    public fun track(name: String, params: Map<String, Any?>): Unit = Unit
}
