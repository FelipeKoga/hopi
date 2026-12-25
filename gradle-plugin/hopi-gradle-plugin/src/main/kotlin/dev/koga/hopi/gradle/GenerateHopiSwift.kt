package dev.koga.hopi.gradle

import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

/** The Xcode target uses the original file outside Debug. No Swift tool runs for those builds. */
internal fun configureSwiftObserver(project: Project, hopi: HopiExtension) {
    project.afterEvaluate {
        val swift = hopi.analytics.swift ?: return@afterEvaluate
        // The Xcode Debug target still compiles this file in A/B runs with -Phopi.enabled=false.
        // For a standalone opt-out invocation the caller can run generateHopiSwift explicitly.
        val optOut = project.providers.gradleProperty(IosBuild.PROPERTY).orNull.equals("false", ignoreCase = true)
        val selected = if (hopi.iosRuntime.get()) hopi.analytics.active() else null
        val input = project.file(swift.path)
        val output = project.layout.buildDirectory.file("generated/hopi/swift/ObservedDispatcher.swift")
        if (input.canonicalFile == output.get().asFile.canonicalFile) {
            throw GradleException("Hopi: the Swift dispatcher must be the original source file, not the generated copy.")
        }
        val generate = project.tasks.register("generateHopiSwift", GenerateHopiSwift::class.java) { task ->
            task.source.set(input)
            task.destination.set(output)
            task.framework.set(swift.framework)
            task.owner.set(selected?.owner.orEmpty())
            task.method.set(selected?.method.orEmpty())
            task.fields.set(selected?.fields.orEmpty())
            // SwiftSyntax is supplied by the active Xcode, which can change between builds.
            task.outputs.upToDateWhen { false }
        }
        project.tasks.named("generateHopiSetup", GenerateHopiSetup::class.java).configure { task ->
            if (hopi.iosDebug || optOut) task.dependsOn(generate)
            if (selected != null) task.swiftFields.set(selected.fields)
        }
    }
}

@DisableCachingByDefault(because = "Uses the Swift parser from the selected Xcode")
internal abstract class GenerateHopiSwift @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val source: RegularFileProperty
    @get:OutputFile abstract val destination: RegularFileProperty
    @get:Input abstract val framework: Property<String>
    @get:Input abstract val owner: Property<String>
    @get:Input abstract val method: Property<String>
    @get:Input abstract val fields: Property<String>

    @TaskAction
    fun generate() {
        val input = source.get().asFile
        val output = destination.get().asFile
        // An explicit opt-out keeps the same Xcode file membership and compiles the original.
        val replacement = if (owner.get().isEmpty()) input else observe(input)
        if (!output.isFile || !replacement.readBytes().contentEquals(output.readBytes())) {
            replacement.copyTo(output, overwrite = true)
        }
    }

    private fun observe(input: File): File {
        val script = temporaryDir.resolve("Observe.swift")
        val resource = GenerateHopiSwift::class.java.getResourceAsStream("Observe.swift")
            ?: throw GradleException("Hopi: missing Swift observer generator.")
        resource.use { script.writeBytes(it.readBytes()) }
        val path = ByteArrayOutputStream()
        exec.exec {
            it.commandLine("/usr/bin/xcrun", "--sdk", "macosx", "--find", "swiftc")
            it.standardOutput = path
        }
        val host = File(path.toString("UTF-8").trim()).parentFile.parentFile.resolve("lib/swift/host")
        val rewritten = temporaryDir.resolve("ObservedDispatcher.swift")
        exec.exec {
            it.commandLine(
                "/usr/bin/xcrun", "--sdk", "macosx", "swift", "-I", host, "-L", host, script,
                input, rewritten, framework.get(), owner.get(), method.get(), fields.get(),
            )
        }
        return rewritten
    }
}
