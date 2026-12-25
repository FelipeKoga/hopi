package dev.koga.hopi.gradle

import java.io.File
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner

/** Inspect the real Kotlin/Native task's inputs without linking an app or requiring a simulator. */
class HopiIosObserverFunctionalTest {
    @Test
    fun theSharedKlibOnlyReceivesTheObserverInEnabledDebugBuilds() {
        val root = File(System.getProperty("hopi.fixturesDir"), "ios-observer")
        root.deleteRecursively()
        root.mkdirs()
        val kotlin = System.getProperty("hopi.kotlinVersion")
        val extra = System.getProperty("hopi.fixtureProperties").orEmpty().replace('|', '\n')
        root.resolve("gradle.properties").writeText("org.gradle.daemon.idletimeout=10000\n$extra\n")
        root.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    maven { url = uri("${System.getProperty("hopi.functionalRepo").replace("\\", "/")}") }
                    mavenCentral()
                }
            }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            """.trimIndent(),
        )
        root.resolve("build.gradle.kts").writeText(
            """
            plugins {
                kotlin("multiplatform") version "$kotlin"
                id("io.github.felipekoga.hopi") version "${System.getProperty("hopi.version")}"
            }
            val simulator = kotlin.iosSimulatorArm64()
            dependencies { debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.0.0") }
            hopi {
                analytics {
                    observe("demo.Checkout.dispatch", "value", "currency")
                    if (providers.gradleProperty("disableAnalytics").isPresent) enabled.set(false)
                }
            }
            abstract class ObserverInputs : DefaultTask() {
                @get:Classpath abstract val jars: ConfigurableFileCollection
                @get:Input abstract val options: ListProperty<String>
                @TaskAction fun report() {
                    println("observer jars=" + jars.files.joinToString { it.name })
                    println("observer options=" + options.get().joinToString())
                }
            }
            tasks.register<ObserverInputs>("observerInputs") {
                val compile = simulator.compilations.getByName("main").compileTaskProvider.get()
                compile.compilerPluginClasspath?.let { jars.from(it.filter { file -> file.name == "hopi-ios-observer.jar" }) }
                options.set(compile.compilerPluginCommandLine.filter { "dev.koga.hopi.analytics" in it })
            }
            """.trimIndent(),
        )
        fun runner(debug: Boolean, vararg args: String): GradleRunner = GradleRunner.create()
            .withProjectDir(root)
            .withTestKitDir(File(System.getProperty("hopi.testKitDir")))
            .let { runner -> System.getProperty("hopi.gradleVersion")?.let(runner::withGradleVersion) ?: runner }
            .withArguments("observerInputs", "--configuration-cache", "--stacktrace", "-Phopi.enabled=$debug", *args)
            .withEnvironment(System.getenv() + ("GRADLE_RO_DEP_CACHE" to File(System.getProperty("user.home"), ".gradle/caches").path))

        fun checkOff(result: BuildResult) {
            assertNull(result.task(":extractHopiIosObserver"))
            assertTrue("observer jars=" in result.output.lines(), result.output)
            assertTrue("observer options=" in result.output.lines(), result.output)
        }
        if (kotlin != "2.2.21") {
            val failure = runner(true).buildAndFail()
            assertTrue("analytics.observe on iOS requires Kotlin 2.2.21" in failure.output, failure.output)
        } else {
            val debug = runner(true).build()
            assertTrue("observer jars=hopi-ios-observer.jar" in debug.output, debug.output)
            for (option in listOf("target=demo.Checkout.dispatch", "field=value", "field=currency")) {
                assertTrue("plugin:dev.koga.hopi.analytics:$option" in debug.output, debug.output)
            }
            JarFile(root.resolve("build/hopi/compiler/hopi-ios-observer.jar")).use { jar ->
                assertNotNull(jar.getEntry("META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"))
                assertNotNull(jar.getEntry("META-INF/services/org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor"))
            }
            val cached = runner(true).build()
            assertTrue("Reusing configuration cache." in cached.output, cached.output)
        }
        checkOff(runner(false).build())
        if (kotlin == "2.2.21") assertNotNull(runner(true).build().task(":extractHopiIosObserver"))
        checkOff(runner(true, "-PdisableAnalytics").build())
    }
}
