package dev.koga.hopi.analytics.internal

import kotlin.native.concurrent.ThreadLocal

@ThreadLocal
private var capturing = false

internal actual fun enterDispatchCapture(): Boolean {
    if (capturing) return false
    capturing = true
    return true
}

internal actual fun exitDispatchCapture() {
    capturing = false
}
