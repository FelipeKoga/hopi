import java.io.ByteArrayOutputStream
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    // The plugin adds and exports the API and start only in an enabled iOS Debug build.
    id("io.github.felipekoga.hopi")
}

// The start's settings, which Hopi passes to Hopi.start in a Debug build: the Android app's
// (sample/androidApp). The CLI and the macOS viewer reach the app through its bridge; the
// giant-body measurements set the caps at build time (`-Psample.maxBodyBytes=8388608`, through the
// Xcode build phase's SAMPLE_GRADLE_ARGS); the monitors are registered, none started.
hopi {
    agentBridge.set(true)
    analytics { enabled.set(true) }
    logs { enabled.set(true) }
    maxBodyBytes.set(providers.gradleProperty("sample.maxBodyBytes").map { it.toLong() }.orElse(256L * 1024))
    maxTotalBytes.set(providers.gradleProperty("sample.maxTotalBytes").map { it.toLong() }.orElse(16L * 1024 * 1024))
}

// The runtimes, Debug frameworks only (the plugin applies them there), declared as the Android app
// declares them: the URLSession capture, the performance monitors, the accessibility audit, none
// started, the analytics debugger and the log viewer.
dependencies {
    debugImplementation(project(":hopi-network"))
    debugImplementation(project(":hopi-perf"))
    debugImplementation(project(":hopi-a11y"))
    debugImplementation(project(":hopi-analytics"))
    debugImplementation(project(":hopi-logs"))
}

/** The plugin's choice for this invocation: a Debug build, whose iOS framework links Hopi's runtimes. */
val hopiRuntime: Boolean = hopi.iosRuntime.get()

kotlin {
    explicitApi()

    compilerOptions {
        // ui-backhandler's BackHandler.
        optIn.add("androidx.compose.ui.ExperimentalComposeUiApi")
    }

    android {
        namespace = "dev.koga.hopi.sample.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        // A static framework, linked into the iOS app and copied by embedAndSignAppleFrameworkForXcode.
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                // The sample's Compose, 1.10.3 (the catalog's compose-multiplatform-sample): Kotlin/Native
                // 2.2.21 reads its iOS klibs.
                implementation(libs.compose.sample.runtime)
                implementation(libs.compose.sample.foundation)
                implementation(libs.compose.sample.ui)
                implementation(libs.compose.sample.ui.backhandler)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)
            }
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        iosMain {
            // These sources are also used by the Android app's debug source set. The
            // URLSession runtime captures the Darwin engine without a Ktor plugin.
            if (hopiRuntime) {
                kotlin.srcDir("src/inspected/kotlin")
                kotlin.srcDir("src/iosCaptureProbe/kotlin")
            }
            dependencies {
                implementation(libs.ktor.client.darwin)
                // The probe's store (the plugin adds hopi-start, which brings core, in a Debug build).
                if (hopiRuntime) implementation(project(":hopi-core"))
            }
        }
    }
}

/**
 * Inspect the linked framework, independently of the dependency guard. The simulator Release
 * must be entirely clean, including API, Ktor, generated entry and capture probes. A separate
 * Debug link with -Phopi.enabled=true proves the checks see every runtime and the Swift entry.
 */
abstract class VerifyIosCaptureSelection : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val binary: RegularFileProperty

    /** The framework's Objective-C header, `Headers/Shared.h` beside [binary]. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val header: RegularFileProperty

    @get:Input
    abstract val real: Property<Boolean>

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun verify() {
        val file = binary.get().asFile
        val output = ByteArrayOutputStream()
        exec.exec {
            commandLine("xcrun", "nm", "-m", file.absolutePath)
            standardOutput = output
        }
        val symbols = output.toString(Charsets.UTF_8).lines()
        val declared = declarations(header.get().asFile.readText())
        // Each family must be absent from Release and present in the Debug positive control.
        val families = linkedMapOf(
            "_hopi_us_ symbols" to symbols.count { "_hopi_us_" in it },
            "capture classes" to symbols.count { "HopiUSTask" in it || "HopiUSObserver" in it },
            "rule symbols" to symbols.count { "HopiUSRuleProtocol" in it || "_hopi_us_rule" in it },
            "_hopi_hits_ symbols" to symbols.count { "_hopi_hits_" in it },
            "runtime Kotlin symbols" to symbols.count { RUNTIME_KOTLIN.containsMatchIn(it) },
            "_hopi_perf_ symbols" to symbols.count { "_hopi_perf_" in it },
            "perf classes" to symbols.count { "HopiPerfCadence" in it },
            "library Kotlin symbols" to symbols.count { LIBRARY_KOTLIN.containsMatchIn(it) },
            "Hopi Objective-C classes" to symbols.count { "_OBJC_CLASS_\$_SharedHopi" in it },
            "Hopi header types" to declared.count { it.startsWith("SharedHopi") },
            "analytics Kotlin symbols" to symbols.count { ANALYTICS_KOTLIN.containsMatchIn(it) },
            "Firebase observer symbols" to symbols.count { "_hopi_fa_" in it },
            "logs Kotlin symbols" to symbols.count { LOGS_KOTLIN.containsMatchIn(it) },
            "a11y Kotlin symbols" to symbols.count { A11Y_KOTLIN.containsMatchIn(it) },
            "HopiStartConfig declarations" to declared.count { it == "SharedHopiStartConfig" },
            "capture probe declarations" to declared.count { it == "SharedSampleCaptureProbe" },
        )
        val bytes = file.readBytes()
        // C strings, NUL included: the capture and rule queues' labels, the private selectors' names.
        // A Kotlin string literal is stored as UTF-16: the hang watchdog's and the sampler's thread names.
        val strings = C_STRINGS.associateWith { contains(bytes, it.toByteArray() + 0) } +
            KOTLIN_STRINGS.associateWith { contains(bytes, it.toByteArray(Charsets.UTF_16LE)) }
        // 0 with and without the flag.
        val never = linkedMapOf(
            "module-prefixed Hopi declarations" to declared.count { it.startsWith("SharedHopi_") },
            "HopiRuntimes declarations" to declared.count { it == "SharedHopiRuntimes" },
        )
        // Exactly one generated entry in Debug and none in Release.
        val once = linkedMapOf(
            "Hopi classes" to symbols.count { it.trimEnd().endsWith(HOPI_CLASS) },
            // Its `@interface`; the `@class` forward list names it once more.
            "Hopi declarations" to header.get().asFile.readLines().count { it.startsWith("@interface SharedHopi ") },
        )
        val found = (families + never + once).entries.joinToString { "${it.value} ${it.key}" } + "; strings $strings"
        if (never.values.any { it != 0 }) {
            throw GradleException("The framework's header declares an internal Hopi type: $found")
        }
        val expectedEntries = if (real.get()) 1 else 0
        if (once.values.any { it != expectedEntries }) {
            throw GradleException("Expected $expectedEntries generated Hopi entries: $found")
        }
        if (real.get()) {
            if (families.values.any { it == 0 } || strings.values.any { !it }) {
                throw GradleException("The -Phopi.enabled=true framework lacks a runtime's code (the check would not see it): $found")
            }
        } else if (families.values.any { it != 0 } || strings.values.any { it }) {
            throw GradleException("The Release framework contains Hopi: $found")
        }
        logger.lifecycle("${file.name} (${if (real.get()) "Debug" else "Release"}): $found")
    }

    /**
     * The names the header declares or forward-declares: `@interface X …` and `@protocol X …` (a
     * category is its class's name again), and each name of an `@class …;` or `@protocol …;` list.
     */
    private fun declarations(header: String): List<String> {
        val names = ArrayList<String>()
        for (line in header.lines()) {
            val text = line.trim()
            if (!text.startsWith("@interface ") && !text.startsWith("@protocol ") && !text.startsWith("@class ")) continue
            if (text.endsWith(";")) {
                text.substringAfter(' ').removeSuffix(";").split(',').mapNotNullTo(names) { NAME.find(it.trim())?.value }
            } else if (!text.startsWith("@class ")) {
                NAME.find(text.substringAfter(' '))?.value?.let(names::add)
            }
        }
        return names
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private companion object {
        /** Every Kotlin/Native symbol kind (`_kfun:`, `_kclass:`, `_ktypew:`, …) of a runtime's package. */
        val LIBRARY_KOTLIN = Regex("""dev\.koga\.hopi\.(?!sample[.#])""")
        val RUNTIME_KOTLIN = Regex("""_k[a-z]+:dev\.koga\.hopi\.(core|network|urlsession|android|ui|perf\.internal|start)[.#]""")
        val ANALYTICS_KOTLIN = Regex("""_k[a-z]+:dev\.koga\.hopi\.analytics\.internal[.#]""")
        val LOGS_KOTLIN = Regex("""_k[a-z]+:dev\.koga\.hopi\.logs\.internal[.#]""")
        val A11Y_KOTLIN = Regex("""_k[a-z]+:dev\.koga\.hopi\.a11y\.internal[.#]""")
        const val HOPI_CLASS = "_OBJC_CLASS_\$_SharedHopi"
        val NAME = Regex("""^[A-Za-z_][A-Za-z0-9_]*""")
        val C_STRINGS = listOf("dev.koga.hopi.urlsession-capture", "dev.koga.hopi.urlsession-rules", "_didReceiveData:", "_didFinishWithError:")
        val KOTLIN_STRINGS = listOf("hopi-perf-hang", "hopi-perf-samp")
    }
}

// A Release link must always be safe, even when this verification task is requested by name.
fun verifyFramework(name: String, buildType: String) = tasks.register<VerifyIosCaptureSelection>(name) {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Checks the Hopi symbols and Swift API of the iOS $buildType framework."
    val link = tasks.named<KotlinNativeLink>("link${buildType}FrameworkIosSimulatorArm64")
    dependsOn(link)
    binary.set(link.flatMap { it.outputFile }.map { project.layout.projectDirectory.file(it.resolve("Shared").absolutePath) })
    header.set(link.flatMap { it.outputFile }.map { project.layout.projectDirectory.file(it.resolve("Headers/Shared.h").absolutePath) })
    real.set(buildType == "Debug")
}

verifyFramework("verifyIosReleaseExcludesCapture", "Release")
verifyFramework("verifyIosDebugIncludesCapture", "Debug")

if (System.getProperty("os.name").startsWith("Mac")) {
    tasks.named("check") { dependsOn("verifyIosReleaseExcludesCapture") }
}
