package dev.koga.hopi.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Runs before every Kotlin/Native Release link and iOS links used by Xcode install actions.
 * A Debug and a Release binary can share one compilation. Check both the compilation graph
 * and exported dependencies, including local libraries with no component coordinates.
 */
@DisableCachingByDefault(because = "A check with no outputs")
public abstract class HopiIosReleaseGuard : DefaultTask() {
    /** `<project path>:<link task>`, for the failure. */
    @get:Input
    public abstract val linkPath: Property<String>

    /** Hopi components on the compile or export classpath and the dependencies that bring them. */
    @get:Input
    public abstract val runtimes: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    internal abstract val localArtifacts: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    internal abstract val trackArtifacts: ConfigurableFileCollection

    @TaskAction
    public fun check() {
        val found = runtimes.get().distinct()
        if (found.isNotEmpty()) throw GradleException(message(linkPath.get(), found))
        HopiReleaseArtifacts.check(localArtifacts)
        HopiTrackArtifacts.checkNative(trackArtifacts)
    }

    internal companion object {
        fun message(link: String, components: List<String>): String =
            "Hopi's iOS release guard: $link has Hopi on its classpath: ${components.joinToString()}. " +
                "Release and Xcode install builds allow only the hopi-track stub at $HOPI_VERSION. Build Release separately " +
                "with -Phopi.enabled=false and remove Hopi dependencies from shared sources and exports. " +
                "Use debugImplementation for debug tools."
    }
}
