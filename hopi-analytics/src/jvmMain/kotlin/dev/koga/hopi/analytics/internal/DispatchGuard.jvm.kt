package dev.koga.hopi.analytics.internal

private val capturing = ThreadLocal<Boolean>()

internal actual fun enterDispatchCapture(): Boolean {
    if (capturing.get() != null) return false
    capturing.set(true)
    return true
}

internal actual fun exitDispatchCapture() {
    // Removed, not set to false: nothing of Hopi stays on the app's threads.
    capturing.remove()
}
