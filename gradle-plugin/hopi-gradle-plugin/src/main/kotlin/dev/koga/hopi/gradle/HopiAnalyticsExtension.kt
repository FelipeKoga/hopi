package dev.koga.hopi.gradle

import org.gradle.api.provider.Property

/** Analytics in debug builds that declare `hopi-analytics`. No provider is observed by default. */
public abstract class HopiAnalyticsExtension {
    /** Enable the event pipeline. Explicitly setting this to false also disables [firebase]. */
    public abstract val enabled: Property<Boolean>

    /** Observe Firebase Analytics logEvent calls. Opting in also enables the pipeline by default. */
    public abstract val firebase: Property<Boolean>

    internal fun applyDefaults() {
        firebase.convention(false)
        enabled.convention(firebase)
    }

    internal fun warnIfMissing(project: org.gradle.api.Project, declared: Boolean, target: String) {
        if (!declared && enabled.get() && firebase.get()) {
            project.logger.warn(
                "Hopi: Firebase capture is off in ${project.path} ($target). Add " +
                    "debugImplementation(\"${HopiModules.GROUP}:${HopiModules.ANALYTICS}:$HOPI_VERSION\") to this module.",
            )
        }
    }
}
