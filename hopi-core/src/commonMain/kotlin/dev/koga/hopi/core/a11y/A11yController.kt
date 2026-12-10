package dev.koga.hopi.core.a11y

import dev.koga.hopi.api.HopiInternalApi
import kotlin.concurrent.atomics.AtomicReference

/** What the accessibility runtime answers to `a11y.audit` and `a11y.tree`. */
@HopiInternalApi
public sealed interface A11yReply {
    /** The whole result as one JSON object (one NDJSON line). */
    public class Line(public val json: String) : A11yReply

    /** This device cannot do it (Android below API 34). */
    public class Unsupported(public val message: String) : A11yReply

    /** There is no screen to read: the app has no resumed Activity. */
    public class NoScreen(public val message: String) : A11yReply

    /** The main thread did not run the walk in time. */
    public class Busy(public val message: String) : A11yReply
}

/** The accessibility runtime (`hopi-a11y`), as the bridge calls it. Both calls block the caller. */
@HopiInternalApi
public interface A11yController {
    /** The checks over the focused screen. */
    public fun audit(): A11yReply

    /** The platform accessibility tree of the focused screen. */
    public fun tree(): A11yReply
}

/** Where `hopi-a11y` registers itself; without it the bridge answers `UNSUPPORTED`. */
@HopiInternalApi
public object A11yHook {
    private val registered = AtomicReference<A11yController?>(null)

    public val controller: A11yController? get() = registered.load()

    /** Registers [controller] unless one is. */
    public fun register(controller: A11yController) {
        registered.compareAndSet(null, controller)
    }

    /** Tests only. */
    public fun reset() {
        registered.store(null)
    }
}
