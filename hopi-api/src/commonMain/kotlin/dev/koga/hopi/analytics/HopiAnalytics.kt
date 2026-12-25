package dev.koga.hopi.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * Hopi's analytics debugger shows events in the bridge (`hopi events …`) and the macOS viewer's
 * Events section. Register a [destination] with the app's Kotlin analytics service or call [track]
 * for individual events. Hopi reads no traffic and sends nothing to providers.
 * With `analytics { firebase.set(true) }`, Android and iOS debug builds also observe Firebase
 * `logEvent` calls. Recording the same event through two paths shows it twice.
 *
 * Off by default and debug-only. On Android the app adds `debugImplementation` of `hopi-analytics`
 * and sets `hopi { analytics { enabled = true } }`. On iOS and the JVM `hopi-start` brings the
 * runtime and `analytics` turns it on. Only the two Kotlin [track] overloads without a provider
 * are available in shared code with the no-op dependency. Keep other calls in debug sources or
 * tests. Events sent before the runtime starts are dropped. All paths make a bounded copy before
 * returning, so the caller may reuse its maps.
 */
public object HopiAnalytics {
    /** True when a debug build registered the analytics runtime. */
    public val isActive: Boolean get() = HopiRuntimes.analytics != null

    /** Records a Kotlin event under provider `app` without parameters. A no-op in Release. */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    public fun track(name: String) {
        track(name, emptyMap())
    }

    /**
     * Records [name] under provider `app` after the app's consent check. A no-op in Release.
     * Pass only data safe to show in the viewer and CLI. Debug captures up to 32 top-level scalar
     * values (strings, numbers, booleans and null) from [params] in iteration order. Keys must have
     * 1 to 64 characters. The scan checks a 10 ms budget between entries and visits at most 256.
     * Omissions and truncation mark the event partial.
     *
     * Like [destination], this masks credential and configured redaction keys before reading their
     * values, even with redaction disabled. It never writes an event summary to the device log.
     */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    public fun track(name: String, params: Map<String, Any?>) {
        capture { runtime ->
            runtime?.captureAppEvent(name, params) ?: HopiRuntimes.countDroppedAnalyticsCall()
        }
    }

    /**
     * Returns a Kotlin callback to register once in Debug with
     * `analytics.add(HopiAnalytics.destination("value", "currency"))`. Invoke it only for events
     * that pass the app's consent check.
     *
     * Records the name under provider `app` and only the scalar parameters named in [fields].
     * With no fields the callback never reads the map. It always masks credentials, including
     * configured keys, before queuing the event. It never logs an event summary or throws to the app.
     *
     * @throws IllegalArgumentException at creation if [fields] contains more than 32 names,
     * duplicates or a name outside `[A-Za-z_][A-Za-z0-9_.-]{0,63}`.
     */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    public fun destination(vararg fields: String): (String, Map<String, Any?>) -> Unit {
        val field = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}")
        require(fields.size <= 32 && fields.all(field::matches) && fields.distinct().size == fields.size) {
            "Hopi: use up to 32 distinct parameter keys matching ${field.pattern}."
        }
        val selection = fields.joinToString(",")
        return { name, params ->
            capture { runtime ->
                runtime?.capture(name, params, selection) ?: HopiRuntimes.countDroppedDestinationCall()
            }
        }
    }

    private inline fun capture(record: (HopiAnalyticsRuntime?) -> Unit) {
        try {
            record(HopiRuntimes.analytics)
        } catch (_: Throwable) {
            // Hopi must never interrupt delivery to the app's other destinations.
        }
    }

    /**
     * Records one event sent to [provider] (for example `amplitude`, `mixpanel`, `ga4`) named [name],
     * with its [params] and [extras]. Values may be strings, numbers, booleans, null, or nested maps
     * and lists of those. Other values are shown as their type name in angle brackets, such as `<Uri>`.
     * By default credential fields such as `api_key`, `token` and `password` are redacted. Other
     * values, including session IDs, can appear in full in the device log when summary logging is on.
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
    /** Records one event. The maps are read before this returns and never kept. */
    public fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>)

    /** Older runtimes drop app events instead of forwarding their unfiltered parameters to [track]. */
    public fun captureAppEvent(name: String, params: Map<String, Any?>) {
        HopiRuntimes.countDroppedAnalyticsCall()
    }

    /** Records a destination event using the validated comma-separated [fields]. Older runtimes only support [track]. */
    public fun capture(name: String, params: Map<String, Any?>, fields: String) {
        HopiRuntimes.countDroppedDestinationCall()
    }
}
