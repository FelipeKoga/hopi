@file:JvmName("HopiFirebaseHooks")

package dev.koga.hopi.analytics.internal

import android.os.Bundle
import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.api.HopiInternalApi

/**
 * Called before each `FirebaseAnalytics.logEvent` of a debuggable variant with
 * `hopi { analytics { firebase = true } }`, with the same arguments. The Gradle plugin's rewriter
 * names it (`HookDescriptors.FIREBASE_HOOKS`), so its class, name and descriptor are fixed. It names
 * no Firebase type, never changes [params] and never throws: the app's own call comes next.
 */
@HopiInternalApi
@JvmName("logEvent")
public fun logEvent(name: String?, params: Bundle?) {
    try {
        val event = name ?: NO_NAME
        // Without a runtime nothing is read; `track` counts the event as lost.
        val entries = if (params == null || !HopiAnalytics.isActive) emptyMap() else bundleEntries(params)
        if (entries != null) {
            HopiAnalytics.track(PROVIDER, event, entries)
        } else {
            HopiAnalytics.track(PROVIDER, event, extras = mapOf("params" to UNREADABLE))
        }
    } catch (_: Throwable) {
        // Hopi's failure must not reach the app, whose event goes to Firebase either way.
    }
}

private const val PROVIDER = "firebase"
private const val NO_NAME = "<null>"
