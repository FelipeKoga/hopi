package dev.koga.hopi.instrument

/**
 * The one table of what the rewrite replaces and with what (docs/design/android-capture.md,
 * "Interception points"). The rewriter reads it, and hopi-network's tests check every network hook
 * here against the hook classes it compiles, so the two cannot drift apart. The Firebase hook is
 * `hopi-analytics`' own, whose tests check its name and descriptor.
 */
public object HookDescriptors {
    /** Internal names of OkHttp's call class: 4.x and 5.x, then 3.x. */
    public val REAL_CALL_CLASSES: Set<String> = setOf("okhttp3/internal/connection/RealCall", "okhttp3/RealCall")

    public const val OKHTTP_CLIENT: String = "okhttp3/OkHttpClient"
    public const val INTERCEPTORS: String = "interceptors"
    public const val INTERCEPTORS_DESCRIPTOR: String = "()Ljava/util/List;"

    /** The class of the OkHttp hook; it names okhttp3 types, so it is never the URL hooks' class. */
    public const val OKHTTP_HOOKS: String = "dev/koga/hopi/android/internal/HopiOkHttpHooks"
    public const val OKHTTP_HOOK_DESCRIPTOR: String = "(Lokhttp3/OkHttpClient;)Ljava/util/List;"

    /** The class annotation a rewritten RealCall carries, so the runtime knows OkHttp is covered. */
    public const val INSTRUMENTED_ANNOTATION: String = "Ldev/koga/hopi/android/internal/HopiInstrumented;"

    public const val URL: String = "java/net/URL"
    public const val URL_HOOKS: String = "dev/koga/hopi/android/internal/HopiUrlHooks"

    /** Hopi's own runtime: never rewritten, because its hooks call the original methods. */
    public const val RUNTIME_PACKAGE: String = "dev/koga/hopi/android/"

    /** Firebase Analytics' entry point, a final class: every call of [LOG_EVENT] names it as the owner. */
    public const val FIREBASE_ANALYTICS: String = "com/google/firebase/analytics/FirebaseAnalytics"
    public const val LOG_EVENT: String = "logEvent"
    public const val LOG_EVENT_DESCRIPTOR: String = "(Ljava/lang/String;Landroid/os/Bundle;)V"

    /** The class of the Firebase hook, in `hopi-analytics`; the hook has [LOG_EVENT]'s name and descriptor, and no receiver. */
    public const val FIREBASE_HOOKS: String = "dev/koga/hopi/analytics/internal/HopiFirebaseHooks"

    /**
     * The private static method a class that logs to Firebase gains: it calls the hook, then the real
     * [LOG_EVENT]. Its descriptor is [LOG_EVENT]'s with the receiver first.
     */
    public const val FIREBASE_BRIDGE: String = "hopi\$firebase\$logEvent"
    public const val FIREBASE_BRIDGE_DESCRIPTOR: String = "(L$FIREBASE_ANALYTICS;Ljava/lang/String;Landroid/os/Bundle;)V"

    /** What an observed dispatcher method is given and returns: a name, its parameters, void. */
    public const val DISPATCH_DESCRIPTOR: String = "(Ljava/lang/String;Ljava/util/Map;)V"

    /** The private static method an observed class gains: it calls [CAPTURE] on [DISPATCH_HOOK]'s `INSTANCE` and never throws. */
    public const val DISPATCH_BRIDGE: String = "hopi\$analytics\$dispatch"

    /** The dispatcher's hook, a Kotlin object of `hopi-api`; it takes the two arguments, then the fields to copy. */
    public const val DISPATCH_HOOK: String = "dev/koga/hopi/analytics/HopiDispatch"
    public const val CAPTURE: String = "capture"
    public const val CAPTURE_DESCRIPTOR: String = "(Ljava/lang/String;Ljava/util/Map;Ljava/lang/String;)V"

    /** The provider's own code, whose calls are not the app's: its public package and Play services. */
    private val FIREBASE_PACKAGES: List<String> = listOf("com/google/firebase/analytics/", "com/google/android/gms/")

    /**
     * The provider's Kotlin extensions, `logEvent(name) { }`: inline, so a Kotlin caller holds the
     * call itself, but a Java caller goes through the body compiled here.
     */
    private val FIREBASE_EXTENSIONS: Set<String> =
        setOf("com/google/firebase/analytics/AnalyticsKt", "com/google/firebase/analytics/ktx/AnalyticsKt")

    /** Whether the class [internalName] is the provider's own, never rewritten for Firebase capture. */
    public fun isFirebaseInternal(internalName: String): Boolean =
        internalName !in FIREBASE_EXTENSIONS && FIREBASE_PACKAGES.any { internalName.startsWith(it) }

    /** One `java.net.URL` instance method and the static hook that takes its receiver first. */
    public class UrlHook(public val name: String, public val descriptor: String) {
        /** The hook's descriptor: the original's with the `URL` receiver as the first parameter. */
        public val hookDescriptor: String = "(L$URL;" + descriptor.removePrefix("(")

        override fun toString(): String = "URL.$name$descriptor"
    }

    /** Every `URL` method that opens a connection, with its hook's name (the same name). */
    public val URL_HOOK_METHODS: List<UrlHook> = listOf(
        UrlHook("openConnection", "()Ljava/net/URLConnection;"),
        UrlHook("openConnection", "(Ljava/net/Proxy;)Ljava/net/URLConnection;"),
        UrlHook("openStream", "()Ljava/io/InputStream;"),
        UrlHook("getContent", "()Ljava/lang/Object;"),
        UrlHook("getContent", "([Ljava/lang/Class;)Ljava/lang/Object;"),
    )

    /** The hook for `URL.<name><descriptor>`, or null when that method is not rewritten. */
    public fun urlHook(name: String, descriptor: String): UrlHook? =
        URL_HOOK_METHODS.firstOrNull { it.name == name && it.descriptor == descriptor }
}
