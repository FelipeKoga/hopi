package dev.koga.hopi.gradle

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Properties
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.gradle.api.GradleException
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.FileCollection

/** A neutral coordinate or project name can hide bundled code. Inspect it before D8, R8 or the native linker. */
internal object HopiReleaseArtifacts {
    /** Include project KLIBs and file dependencies. The graph reports known Hopi nodes separately. */
    fun files(configuration: Configuration): FileCollection = configuration.incoming.artifactView { view ->
        view.componentFilter { !HopiRuntimeGraph.isRuntime(it) }
    }.files

    fun trackFiles(configuration: Configuration): FileCollection = configuration.incoming.artifactView { view ->
        view.componentFilter { HopiRuntimeGraph.isTrackCandidate(it) }
    }.files

    fun androidFiles(configuration: Configuration): FileCollection =
        androidFiles(configuration) { !HopiRuntimeGraph.isRuntime(it) }

    fun androidTrackFiles(configuration: Configuration): FileCollection =
        androidFiles(configuration, HopiRuntimeGraph::isTrackCandidate)

    /**
     * Preserve raw external and local archives, including nested jars. For project dependencies
     * request AGP's classes, avoiding ambiguous Android library outputs and a dependency on
     * assembling the entire AAR. This also resolves projects re-exporting a prebuilt AAR.
     */
    private fun androidFiles(configuration: Configuration, include: (ComponentIdentifier) -> Boolean): FileCollection {
        val archives = configuration.incoming.artifactView { view ->
            view.componentFilter { it !is ProjectComponentIdentifier && include(it) }
        }.files
        val projectClasses = configuration.incoming.artifactView { view ->
            view.componentFilter { it is ProjectComponentIdentifier && include(it) }
            view.attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
        }.files
        return archives + projectClasses
    }

    fun check(files: FileCollection) {
        for (file in files) {
            val found = try {
                containsHopi(file)
            } catch (failure: IOException) {
                throw GradleException("Cannot inspect production dependency $file for Hopi code", failure)
            }
            if (found) throw GradleException(
                "Hopi code in production dependency $file. Remove it from the production classpath or use a debug-only dependency.",
            )
        }
    }

    internal fun containsHopi(file: File): Boolean {
        if (file.isDirectory) {
            // Kotlin/Native also accepts unpacked KLIBs.
            return file.walkTopDown().onFail { _, cause -> throw cause }.filter { it.isFile }.any { entry ->
                val path = entry.relativeTo(file).invariantSeparatorsPath
                isHopiEntry(path) || (path == "default/manifest" && entry.inputStream().use(::hopiManifest))
            }
        }
        if (file.extension.lowercase() !in setOf("jar", "aar", "klib")) return false
        return ZipFile(file).use { zip ->
            zip.entries().asSequence().any { entry ->
                when {
                    isHopiEntry(entry.name) -> true
                    entry.name == "default/manifest" -> zip.getInputStream(entry).use(::hopiManifest)
                    // Android libraries ship bytecode in classes.jar and libs/*.jar.
                    entry.name.endsWith(".jar", ignoreCase = true) ->
                        ZipInputStream(zip.getInputStream(entry)).use { nested ->
                            generateSequence { nested.nextEntry }.any { isHopiEntry(it.name) }
                        }
                    else -> false
                }
            }
        }
    }

    // The demo's own Android shared module uses dev.koga.hopi.sample. Check all its other packages.
    private val hopiClass = Regex("(?:^|/)dev/koga/hopi/(?!sample/)")

    private fun isHopiEntry(path: String): Boolean =
        (path.endsWith(".class") && hopiClass.containsMatchIn(path)) ||
            "/linkdata/package_dev.koga.hopi." in path

    private fun hopiManifest(input: InputStream): Boolean {
        // KLIB manifests use Java properties, including an escaped colon in the unique name.
        val properties = Properties().apply { load(input) }
        return properties.getProperty("unique_name", "").startsWith("${HopiModules.GROUP}:") ||
            properties.getProperty("package", "").startsWith("dev.koga.hopi.")
    }
}
