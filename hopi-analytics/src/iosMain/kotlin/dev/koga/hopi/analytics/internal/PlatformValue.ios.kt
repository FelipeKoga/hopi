package dev.koga.hopi.analytics.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import platform.CoreFoundation.CFBooleanGetTypeID
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSNull
import platform.Foundation.NSNumber

@OptIn(ExperimentalForeignApi::class)
internal actual fun plainPlatformValue(value: Any): Any? = when (value) {
    is NSNull -> null
    is NSNumber -> {
        val ref = CFBridgingRetain(value)
        val isBoolean = CFGetTypeID(ref) == CFBooleanGetTypeID()
        CFRelease(ref)
        // Objective-C's type encoding: 'f' and 'd' are the floating-point ones.
        val type = value.objCType?.get(0)?.toInt()?.toChar()
        when {
            isBoolean -> value.boolValue
            type == 'f' -> value.stringValue.toDouble()
            type == 'd' -> value.doubleValue
            else -> value.longLongValue
        }
    }
    else -> value
}
