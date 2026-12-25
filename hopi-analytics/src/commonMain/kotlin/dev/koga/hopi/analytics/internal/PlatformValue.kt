package dev.koga.hopi.analytics.internal

/**
 * [value] as a plain Kotlin value when it is a platform's own wrapper of one (on iOS, the
 * `NSNumber` and `NSNull` a Swift caller's dictionary arrives with), else [value] itself.
 */
internal expect fun plainPlatformValue(value: Any): Any?

/** Only parameters from an SDK hook may expand SDK-specific objects during the bounded copy. */
internal interface SdkParams : Map<String, Any?> {
    fun plainValue(value: Any): Any?
}
