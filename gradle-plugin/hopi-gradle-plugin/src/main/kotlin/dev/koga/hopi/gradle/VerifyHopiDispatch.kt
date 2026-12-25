package dev.koga.hopi.gradle

import dev.koga.hopi.instrument.DispatchHook
import dev.koga.hopi.instrument.DispatchTarget
import dev.koga.hopi.instrument.HookDescriptors
import java.io.File
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * `verify<Variant>HopiDispatch`: fails the build unless the method `analytics { observe(...) }` names
 * is in exactly one of the variant's classes and calls Hopi's hook once, and the variant's runtime
 * has that hook. It reads the classes AGP packages after instrumentation. A visitor sees only
 * one class at a time and cannot
 * tell that a class is missing, declared twice or excluded. The classes are its inputs, so a rename
 * runs it again in an incremental build.
 */
@DisableCachingByDefault(because = "Only reads the dispatcher and runtime class in the variant's archives")
public abstract class VerifyHopiDispatch : DefaultTask() {
    @get:Input
    public abstract val variantName: Property<String>

    /** The dispatcher's class, with dots, and its method. */
    @get:Input
    public abstract val owner: Property<String>

    @get:Input
    public abstract val method: Property<String>

    /** The comma-separated fields the class must pass to the hook. */
    @get:Input
    public abstract val fields: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val jars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val directories: ListProperty<Directory>

    /** Left empty: what makes packaging wait for this task. */
    @get:OutputDirectory
    public abstract val outputDirectory: DirectoryProperty

    @TaskAction
    public fun verify() {
        val target = DispatchTarget(owner.get(), method.get(), fields.get())
        val (hooks, found) = find(target.classNames + HookDescriptors.DISPATCH_HOOK).partition { it.name == HookDescriptors.DISPATCH_HOOK }
        val problem = when (found.size) {
            0 -> "found no class ${target.owner} in the app or its dependencies"
            1 -> target.problem(found.single().bytes) ?: hookProblem(hooks)
            else -> "found ${found.size} classes named ${target.owner}: ${found.joinToString { "${it.name} in ${it.file}" }}"
        }
        if (problem != null) {
            throw GradleException("Hopi: analytics { observe(\"${target.owner}.${target.method}\") } in variant ${variantName.get()}: $problem.")
        }
    }

    /** Whether the runtime is one the instrumented class can call; the call itself never fails in the app. */
    private fun hookProblem(hooks: List<Found>): String? {
        val name = HookDescriptors.DISPATCH_HOOK.replace('/', '.')
        val problem = if (hooks.isEmpty()) {
            "found no class $name in the app's dependencies"
        } else {
            hooks.firstNotNullOfOrNull { hook ->
                DispatchHook.problem(hook.bytes)?.let { "$name in ${hook.file} $it" }
            }
        }
        return problem?.let { "$it. Use ${HopiModules.GROUP}:${HopiModules.ANALYTICS} $HOPI_VERSION, the plugin's version" }
    }

    private class Found(val name: String, val file: File, val bytes: ByteArray)

    private fun find(classNames: Set<String>): List<Found> {
        val found = ArrayList<Found>()
        for (jar in jars.get().map { it.asFile }.distinct()) {
            if (!jar.isFile) continue
            ZipFile(jar).use { zip ->
                for (name in classNames) {
                    val entry = zip.getEntry("$name.class") ?: continue
                    found += Found(name, jar, zip.getInputStream(entry).use { it.readBytes() })
                }
            }
        }
        for (directory in directories.get().map { it.asFile }.distinct()) {
            for (name in classNames) {
                val file = directory.resolve("$name.class")
                // The name as stored: a file system that ignores case finds `Tracker` for `tracker`.
                if (file.isFile && file.canonicalFile.invariantSeparatorsPath.endsWith("/$name.class")) found += Found(name, directory, file.readBytes())
            }
        }
        return found
    }
}
