package dev.koga.hopi.analytics.internal

/**
 * Marks this thread as inside an app event capture. Returns false when it already is. Other threads,
 * explicit providers and Firebase are unaffected. Each true needs one [exitDispatchCapture].
 */
internal expect fun enterDispatchCapture(): Boolean

/** Ends what [enterDispatchCapture] began on this thread. */
internal expect fun exitDispatchCapture()
