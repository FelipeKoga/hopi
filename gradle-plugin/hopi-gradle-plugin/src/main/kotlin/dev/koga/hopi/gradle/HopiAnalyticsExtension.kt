package dev.koga.hopi.gradle

import org.gradle.api.GradleException
import org.gradle.api.provider.Property

/** Analytics in debug builds that declare `hopi-analytics`. No provider is observed by default. */
public abstract class HopiAnalyticsExtension {
    /** Enable the event pipeline. Explicitly setting this to false disables all observers. */
    public abstract val enabled: Property<Boolean>

    /** Observe Firebase Analytics logEvent calls. Opting in also enables the pipeline by default. */
    public abstract val firebase: Property<Boolean>

    private var selected: HopiDispatcher? = null
    internal var swift: SwiftSource? = null
        private set

    /**
     * Observe a concrete instance method (String, Map) returning Unit or void, after consent.
     * Use the fully qualified class and method name. Only the named scalar fields are copied.
     * Configure the Android application or the iOS framework module that compiles this method.
     */
    public fun observe(method: String, vararg fields: String) {
        select(method, fields)
    }

    /**
     * Observe a Swift method in a Debug-only copy of [source], relative to this KMP module.
     * [framework] exports Hopi, [method] is Type.method. See the Xcode setup in docs/GUIDE.md.
     */
    public fun observeSwift(source: String, framework: String, method: String, vararg fields: String) {
        require(source.endsWith(".swift") && source.isNotBlank()) { "Hopi: provide a Swift source file." }
        require(IDENTIFIER.matches(framework)) { "Hopi: expected a Swift framework module name." }
        require(method.count { it == '.' } == 1) { "Hopi: expected a top-level Swift Type.method." }
        select(method, fields)
        swift = SwiftSource(source, framework)
    }

    private fun select(method: String, fields: Array<out String>) {
        require(selected == null) { "Hopi: select just one analytics dispatcher per module." }
        require(method.length <= 512 && '.' in method && method.split('.').all(IDENTIFIER::matches)) {
            "Hopi: expected a named Class.method, without a wildcard or parameter list."
        }
        require(fields.size <= 32 && fields.distinct().size == fields.size && fields.all(FIELD::matches)) {
            "Hopi: use up to 32 distinct parameter keys matching ${FIELD.pattern}."
        }
        selected = HopiDispatcher(method.substringBeforeLast('.'), method.substringAfterLast('.'), fields.joinToString(","))
        enabled.convention(true)
    }

    internal fun dispatcherOrNull(): HopiDispatcher? = active()?.takeIf { swift == null }

    internal fun active(): HopiDispatcher? {
        val target = selected ?: return null
        if (!enabled.get()) return null
        if (firebase.get()) throw GradleException("Hopi: choose either the app dispatcher or Firebase capture to avoid duplicate events.")
        return target
    }

    internal fun applyDefaults() {
        firebase.convention(false)
        enabled.convention(firebase)
    }

    internal fun warnIfMissing(project: org.gradle.api.Project, declared: Boolean, target: String) {
        if (active() != null && !declared) {
            throw GradleException(
                "Hopi: ${project.path} ($target) observes an analytics dispatcher but has no " +
                    "debugImplementation(\"${HopiModules.GROUP}:${HopiModules.ANALYTICS}:$HOPI_VERSION\").",
            )
        }
        if (!declared && enabled.get() && firebase.get()) {
            project.logger.warn(
                "Hopi: Firebase capture is off in ${project.path} ($target). Add " +
                    "debugImplementation(\"${HopiModules.GROUP}:${HopiModules.ANALYTICS}:$HOPI_VERSION\") to this module.",
            )
        }
    }

    private companion object {
        val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")
        val FIELD = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}")
    }
}

internal data class HopiDispatcher(val owner: String, val method: String, val fields: String)

internal data class SwiftSource(val path: String, val framework: String)
