package dev.koga.hopi.analytics.internal

/**
 * Marks this thread as inside a dispatcher capture; false when it already is. Other threads, and
 * manual or Firebase events on this one, are not affected. Each true needs one [exitDispatchCapture].
 */
internal expect fun enterDispatchCapture(): Boolean

/** Ends what [enterDispatchCapture] began on this thread. */
internal expect fun exitDispatchCapture()
