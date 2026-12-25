package dev.koga.hopi.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

/** The compiler API is version-specific. The regular KMP integration keeps its own floor. */
internal object HopiIosObserver {
    private const val KOTLIN = "2.2.21"
    private const val PLUGIN_ID = "dev.koga.hopi.analytics"

    fun configure(project: Project, targets: List<KotlinNativeTarget>, dispatcher: HopiDispatcher) {
        checkVersion(project.path, project.getKotlinPluginVersion())
        val extract = project.tasks.register("extractHopiIosObserver", ExtractHopiIosObserver::class.java) { task ->
            task.jar.set(project.layout.buildDirectory.file("hopi/compiler/hopi-ios-observer.jar"))
        }
        val jar = project.files(extract.flatMap { it.jar })
        for (target in targets) {
            // The main klib is shared between build types. KGP tracks the jar as @Classpath and
            // the options as @Input, including their removal on the next Release invocation.
            target.compilations.getByName("main").compileTaskProvider.configure { task ->
                checkVersion(task.path, task.kotlinNativeVersion)
                task.compilerPluginClasspath = task.compilerPluginClasspath?.plus(jar) ?: jar
                task.compilerPluginOptions.addPluginArgument(PLUGIN_ID, SubpluginOption("target", "${dispatcher.owner}.${dispatcher.method}"))
                // The Kotlin command line also uses commas to separate plugin options.
                for (field in dispatcher.fields.split(',').filter { it.isNotEmpty() }) {
                    task.compilerPluginOptions.addPluginArgument(PLUGIN_ID, SubpluginOption("field", field))
                }
            }
        }
    }

    private fun checkVersion(path: String, version: String) {
        if (version != KOTLIN) throw GradleException(
            "Hopi: analytics.observe on iOS requires Kotlin $KOTLIN. $path uses Kotlin $version. " +
                "Use $KOTLIN or disable observation in this module.",
        )
    }
}

/** The task's implementation classpath includes the embedded resource. */
@CacheableTask
internal abstract class ExtractHopiIosObserver : DefaultTask() {
    @get:OutputFile abstract val jar: RegularFileProperty

    @TaskAction
    fun extract() {
        val source = ExtractHopiIosObserver::class.java.getResourceAsStream("hopi-ios-observer.jar")
            ?: throw GradleException("Hopi: missing embedded iOS analytics compiler plugin.")
        source.use { input -> jar.get().asFile.outputStream().use { output -> input.copyTo(output) } }
    }
}
