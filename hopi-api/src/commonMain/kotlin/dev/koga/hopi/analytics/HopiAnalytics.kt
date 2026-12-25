package dev.koga.hopi.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes

/**
 * Hopi's analytics debugger (docs/design/analytics-debugger.md): shows the events your app sends to
 * its analytics providers, with their parameter values, in the realtime log, the bridge (`hopi
 * events …`) and the macOS viewer's Events section. Hopi reads no traffic. Use [track] for custom events.
 * With `analytics { firebase.set(true) }`, Android and iOS debug builds also observe Firebase
 * `logEvent` calls. Tracking those manually too would show each event twice.
 *
 * Off by default and debug-only. On Android the app adds `debugImplementation` of `hopi-analytics`
 * and sets `hopi { analytics { enabled = true } }`; on iOS and the JVM `hopi-start` brings the
 * runtime and `analytics` turns it on. Keep calls in debug sources or tests. Events sent
 * before registration are dropped. After registration each event is recorded as given,
 * and the value of a key that names a credential (`api_key`, `api_secret`, `token`, `password`,
 * `secret`, `authorization` and the other secret fields HTTP bodies redact, ignoring case, `_` and
 * `-`) is shown as `<redacted>`. Session IDs and every other value are shown in full, in the device log
 * too, so do not pass what you would not want on a shared screen.
 *
 * [track] never throws, returns at once and does its work off the calling thread; the values are
 * copied, bounded by the design's caps, before it returns, so the caller may reuse its maps.
 */
public object HopiAnalytics {
    /** True when a debug build registered the analytics runtime, so [track] records. */
    public val isActive: Boolean get() = HopiRuntimes.analytics != null

    /**
     * Records one event sent to [provider] (for example `amplitude`, `mixpanel`, `ga4`) named [name],
     * with its [params] and [extras]. Values may be strings, numbers, booleans, null, or nested maps
     * and lists of those; anything else is shown as its type name in angle brackets, such as `<Uri>`.
     */
    public fun track(
        provider: String,
        name: String,
        params: Map<String, Any?> = emptyMap(),
        extras: Map<String, Any?> = emptyMap(),
    ) {
        val runtime = HopiRuntimes.analytics
        if (runtime == null) {
            HopiRuntimes.countDroppedAnalyticsCall()
            return
        }
        runtime.track(provider, name, params, extras)
    }
}

/**
 * The analytics runtime [HopiAnalytics] delegates to once one is registered
 * ([dev.koga.hopi.api.HopiRuntimes.analytics]): `hopi-analytics`'s, which its tool registers when a
 * debug build's start starts it. The runtime copies and bounds the values, then queues the event for
 * its own thread; it never throws to the caller.
 */
@HopiInternalApi
public interface HopiAnalyticsRuntime {
    /** Records one event; the maps are read before this returns and not kept. */
    public fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>)
}
