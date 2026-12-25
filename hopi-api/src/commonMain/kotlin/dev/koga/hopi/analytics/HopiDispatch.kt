package dev.koga.hopi.analytics

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes

/**
 * What an instrumented debug build calls at the entry of the app's own analytics dispatcher, once per
 * call and before the original body. The instrumentation names this object, [capture] and its
 * signature, so they are fixed (on the JVM an instance method of `INSTANCE`, not a static one).
 *
 * App code uses [HopiAnalytics.track] instead.
 */
@HopiInternalApi
public object HopiDispatch {
    /**
     * Records the event [name] as provider `app`, with only the entries of [params] that [fields]
     * selects. [fields] is a comma-separated list of 0 to 32 names, each
     * `[A-Za-z_][A-Za-z0-9_.-]{0,63}`, with no spaces; empty records the name alone and never touches
     * [params]. The runtime may scan other keys to find the selected fields.
     *
     * Never throws to the app and keeps neither argument. Without a runtime nothing is read or
     * recorded; the call is only counted.
     */
    public fun capture(name: String?, params: Map<*, *>?, fields: String) {
        try {
            val runtime = HopiRuntimes.analytics as? HopiDispatchRuntime
            if (runtime == null) {
                HopiRuntimes.countDroppedDispatchCall()
            } else {
                runtime.capture(name, params, fields)
            }
        } catch (_: Throwable) {
            // The app's own dispatcher runs next, whatever happened here.
        }
    }
}

/**
 * Optional capability of [HopiRuntimes.analytics] for recording [HopiDispatch] calls.
 * Older implementations of [HopiAnalyticsRuntime] can still load and handle manual events.
 */
@HopiInternalApi
public interface HopiDispatchRuntime {
    /** Records one call; [params] is read, through [fields] only, before this returns and is not kept. */
    public fun capture(name: String?, params: Map<*, *>?, fields: String)
}
