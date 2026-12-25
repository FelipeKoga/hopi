package dev.koga.hopi.gradle

import dev.koga.hopi.instrument.DexReader
import dev.koga.hopi.instrument.DexReader.MethodRef
import dev.koga.hopi.instrument.HookDescriptors
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome

/**
 * The plugin applied to fixture Android apps, built with AGP by Gradle TestKit
 * (docs/design/android-capture.md, "Tests"): the debug variant is instrumented and gets the network
 * runtime and its provider, the release variant is not touched, gets no runtime and passes its
 * release guard, and an app with no OkHttp builds and is instrumented for its `URL` calls. A
 * flavored app on OkHttp 5 (the `okhttp-android` artifact) with a custom debuggable, minified build
 * type and a custom non-debuggable one has exactly its debuggable variants instrumented and its
 * non-debuggable one guarded. With `network { enabled = false }` a debug build gets no transform and
 * no network runtime but still core, its provider and a generated configuration, whose tool list
 * names perf's tool or nothing. The fixture's `hopi-core`, `hopi-network` and `hopi-perf` are
 * stand-ins with the runtimes' class names (the plugin takes a project of that name over the
 * coordinates): core's holds the provider, its manifest and the generated configuration's base
 * class, `hopi-network`'s the hooks and the network tool the generated class names, `hopi-perf`'s
 * perf's tool; the real runtimes are tested by their own tests. The network tool references the
 * Ktor plugin's recorder, as the real one does, compiled against stubs of `hopi-ktor`, Ktor and
 * kotlinx-io (`ktorstubs`) that no app has, so the minified `staging` variant shows R8 accepts the
 * runtime's consumer rules over those missing classes. An app with no such projects gets core and
 * the runtimes by their published coordinates, beside the `hopi-ktor` and `hopi-api` the shared
 * module names, as a consumer of Maven Local does. A runtime that reaches a release variant fails
 * the build in the release guard, before any dex task. In an iOS-only Kotlin Multiplatform module
 * of a build with no AGP, the Gradle invocation's Xcode configuration (or `-Phopi.enabled`) decides
 * whether the iOS compilations and frameworks get `hopi-start` and what the generated `Hopi`
 * does, and every Release link gets the iOS release guard. A KMP module whose Kotlin plugin is
 * declared below the plugin's scope fails with the same-scope rule.
 *
 * functionalTest runs them on the catalog's Gradle, AGP and Kotlin; functionalTestFloor on the
 * plugin's floor (Gradle 8.0.2, AGP 8.0.2 with compileSdk 34, the Kotlin Gradle plugin 2.2.0), where
 * AGP has no `lifecycleTasks` and the release guard is a dependency of the variant's preBuild task.
 */
class HopiPluginFunctionalTest {
    private val fixtures = File(System.getProperty("hopi.fixturesDir"))
    private val testKit = File(System.getProperty("hopi.testKitDir"))

    /** The fixtures' Gradle, when not the one running these tests (functionalTestFloor's). */
    private val gradleVersion: String? = System.getProperty("hopi.gradleVersion")
    private val compileSdk: String = System.getProperty("hopi.compileSdk") ?: "36"
    private val buildToolsVersion: String? = System.getProperty("hopi.buildToolsVersion")

    /** Lines of every fixture's gradle.properties beyond its own (functionalTestFloor's AGP 8.0 flag). */
    private val fixtureProperties: List<String> = System.getProperty("hopi.fixtureProperties")?.split('|').orEmpty()

    /** The fixtures' Gradle as (major, minor); null when it is the one running these tests (9.7.1). */
    private val fixtureGradle: Pair<Int, Int>? = gradleVersion?.split('.')?.map { it.toInt() }?.let { (major, minor) -> major to minor }

    /** Gradle 8.2 added `=` for lazy properties in Kotlin build scripts; 8.0 and 8.1 need `set`. */
    private val lazyAssignment: Boolean = fixtureGradle?.let { (major, minor) -> major > 8 || major == 8 && minor >= 2 } ?: true

    /**
     * A project as the fixtures' Gradle displays it in the release guards' failures, which name what
     * the resolution result names: `project ':app'` on Gradle 9.7.1, `project :app` on Gradle 8.0.
     */
    private fun projectComponent(path: String): String = if ((fixtureGradle?.first ?: 9) >= 9) "project '$path'" else "project $path"

    /** One instance per test: a fixture daemon this test started logs after this. */
    private val started = System.currentTimeMillis()

    @AfterTest
    fun stopTheFixtureDaemon() {
        // The daemons this test started in the TestKit directory, never the developer's: their logs name
        // their pids. Logs of earlier runs stay there and the system reuses pids, so a log counts only when
        // it was created during this test and its pid is still a Gradle daemon.
        val pids = testKit.walkTopDown()
            .filter { it.isFile && it.createdMillis() >= started - 1_000 }
            .mapNotNull { DAEMON_LOG.matchEntire(it.name)?.groupValues?.get(1)?.toLong() }
            .toSet()
        for (pid in pids) {
            ProcessHandle.of(pid).filter { it.isGradleDaemon() }.ifPresent { handle ->
                handle.destroy()
                handle.onExit().get(30, TimeUnit.SECONDS)
            }
        }
    }

    @Test
    fun debugIsInstrumentedReleaseIsUntouchedAndAnAppWithoutOkHttpWorks() {
        val project = fixture("apps")
        val tasks = arrayOf(
            ":app:assembleDebug", ":app:assembleRelease", ":plain:assembleDebug", ":plain:assembleRelease",
            ":flavored:assembleFreeDebug", ":flavored:assembleFreeStaging", ":flavored:assembleFreeQa",
            ":nonet:assembleDebug", ":notools:assembleDebug",
        )
        val result = runner(project, *tasks).build()
        // The release guard: one per non-debuggable variant, run before its build (it found no
        // runtime); a debuggable variant has none.
        for (guard in listOf(":app:hopiReleaseGuardRelease", ":plain:hopiReleaseGuardRelease", ":flavored:hopiReleaseGuardFreeQa")) {
            assertEquals(TaskOutcome.SUCCESS, result.task(guard)?.outcome, guard)
        }
        for (debuggable in listOf(":app:hopiReleaseGuardDebug", ":flavored:hopiReleaseGuardFreeDebug", ":flavored:hopiReleaseGuardFreeStaging", ":nonet:hopiReleaseGuardDebug")) {
            assertNull(result.task(debuggable), debuggable)
        }
        // Instrumentation is registered for debuggable variants only: no transform task for release.
        assertNotNull(result.task(":app:transformDebugClassesWithAsm"), result.output)
        assertNull(result.task(":app:transformReleaseClassesWithAsm"))
        assertNull(result.task(":plain:transformReleaseClassesWithAsm"))
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:generateDebugHopiConfig")?.outcome)
        assertNull(result.task(":app:generateReleaseHopiConfig"))

        val debug = DexReader.ofApk(project.resolve("app/build/outputs/apk/debug/app-debug.apk"))
        assertEquals(setOf(REAL_CALL), debug.callersOf(OKHTTP_HOOK).filter { it.startsWith("okhttp3/") }.toSet())
        assertFalse(REAL_CALL in debug.callersOf(INTERCEPTORS))
        assertTrue("com/example/sdk/Sdk" in debug.callersOf(URL_HOOK), debug.invokesByClass["com/example/sdk/Sdk"].toString())
        assertTrue("com/example/app/AppCode" in debug.callersOf(URL_HOOK))
        assertTrue(debug.callersOf(OPEN_CONNECTION).none { !it.startsWith(HookDescriptors.RUNTIME_PACKAGE) })
        assertTrue("dev/koga/hopi/android/generated/HopiGeneratedConfig" in debug.definedClasses)
        assertTrue("dev/koga/hopi/android/internal/HopiInitProvider" in debug.definedClasses)
        assertTrue(PROVIDER in mergedManifest(project, "app", "debug"))

        val release = DexReader.ofApk(project.resolve("app/build/outputs/apk/release/app-release-unsigned.apk"))
        assertEquals(emptyList(), release.referencedTypes.filter { it.startsWith("dev/koga/hopi/") })
        assertTrue(REAL_CALL in release.callersOf(INTERCEPTORS))
        assertTrue("com/example/sdk/Sdk" in release.callersOf(OPEN_CONNECTION))
        assertTrue("com/example/app/AppCode" in release.callersOf(OPEN_CONNECTION))
        // No runtime at all: the fixture's release variant names no Hopi module.
        assertEquals(emptyList(), release.definedClasses.filter { it.startsWith("dev/koga/hopi/") }, "release defines no Hopi class")
        assertFalse(PROVIDER in mergedManifest(project, "app", "release"))

        // No OkHttp anywhere in this app: it builds, its URL call goes to the hook, and no okhttp3 class exists.
        val plain = DexReader.ofApk(project.resolve("plain/build/outputs/apk/debug/plain-debug.apk"))
        assertTrue(plain.definedClasses.none { it.startsWith("okhttp3/") })
        assertTrue("com/example/plain/PlainCode" in plain.callersOf(MethodRef(HookDescriptors.URL_HOOKS, "openStream", "(Ljava/net/URL;)Ljava/io/InputStream;")))
        val plainRelease = DexReader.ofApk(project.resolve("plain/build/outputs/apk/release/plain-release-unsigned.apk"))
        assertTrue(plainRelease.definedClasses.none { it.startsWith("dev/koga/hopi/") })
        assertTrue(plainRelease.referencedTypes.none { it.startsWith("dev/koga/hopi/") })

        assertFlavoredVariants(project, result)
        assertNetworkOff(project, result)

        // The configuration cache stores and reuses the plugin's configuration; the guards, which
        // have no outputs, run again from the stored entry.
        val again = runner(project, *tasks).build()
        assertTrue("Reusing configuration cache." in again.output, again.output)
        assertEquals(TaskOutcome.UP_TO_DATE, again.task(":app:transformDebugClassesWithAsm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, again.task(":app:hopiReleaseGuardRelease")?.outcome)
    }

    /**
     * `nonet` names only perf's runtime: no transform and no network runtime, so no network tool and
     * no hook class, and the app's own `URL` call stays as written; core (which perf brings), its
     * provider and a generated configuration constructing perf's tool. `notools` names no runtime:
     * the plugin gives it nothing at all, no configuration, no core, no provider (ARCHITECTURE,
     * "Consumer API").
     */
    private fun assertNetworkOff(project: File, result: org.gradle.testkit.runner.BuildResult) {
        assertNull(result.task(":nonet:transformDebugClassesWithAsm"))
        assertEquals(TaskOutcome.SUCCESS, result.task(":nonet:generateDebugHopiConfig")?.outcome)
        val nonet = DexReader.ofApk(project.resolve("nonet/build/outputs/apk/debug/nonet-debug.apk"))
        assertTrue(GENERATED_CLASS in nonet.definedClasses)
        assertTrue("dev/koga/hopi/android/internal/HopiInitProvider" in nonet.definedClasses)
        assertTrue(PROVIDER in mergedManifest(project, "nonet", "debug"))
        assertFalse(NETWORK_TOOL_CLASS in nonet.definedClasses, "nonet has no network tool")
        assertEquals(emptyList(), nonet.definedClasses.filter { it == HookDescriptors.OKHTTP_HOOKS || it == HookDescriptors.URL_HOOKS }, "nonet has no hook class")
        assertTrue(PERF_ENTRY_CLASS in nonet.definedClasses)
        val constructed = nonet.invokesByClass[GENERATED_CLASS].orEmpty().filter { it.name == "<init>" && it.owner != CONFIG_VALUES_CLASS }.map { it.owner }
        assertEquals(listOf(PERF_ENTRY_CLASS), constructed)
        assertTrue("com/example/nonet/AppCode" in nonet.callersOf(OPEN_CONNECTION))
        assertFalse("com/example/nonet/AppCode" in nonet.callersOf(URL_HOOK))

        assertNull(result.task(":notools:transformDebugClassesWithAsm"))
        assertNull(result.task(":notools:generateDebugHopiConfig"))
        assertTrue("notools variant debug declares no Hopi runtime" in result.output, result.output)
        val notools = DexReader.ofApk(project.resolve("notools/build/outputs/apk/debug/notools-debug.apk"))
        assertEquals(emptyList(), notools.definedClasses.filter { it.startsWith("dev/koga/hopi/") }, "notools defines no Hopi class")
        assertFalse(PROVIDER in mergedManifest(project, "notools", "debug"))
        assertTrue("com/example/notools/AppCode" in notools.callersOf(OPEN_CONNECTION))
    }

    /**
     * Product flavors and custom build types: `staging` (debuggable, minified) is instrumented like
     * `debug`, `qa` (not debuggable) like `release`; OkHttp 5's Android artifact is rewritten.
     */
    private fun assertFlavoredVariants(project: File, result: org.gradle.testkit.runner.BuildResult) {
        assertNotNull(result.task(":flavored:transformFreeDebugClassesWithAsm"), result.output)
        assertNotNull(result.task(":flavored:transformFreeStagingClassesWithAsm"), result.output)
        assertNull(result.task(":flavored:transformFreeQaClassesWithAsm"))
        assertEquals(TaskOutcome.SUCCESS, result.task(":flavored:generateFreeStagingHopiConfig")?.outcome)
        assertNull(result.task(":flavored:generateFreeQaHopiConfig"))

        val debug = DexReader.ofApk(apk(project, "flavored", "free", "debug"))
        assertTrue(OKHTTP_ANDROID_CLASS in debug.definedClasses, "OkHttp 5's Android artifact")
        assertEquals(setOf(REAL_CALL), debug.callersOf(OKHTTP_HOOK).filter { it.startsWith("okhttp3/") }.toSet())
        assertTrue("com/example/flavored/FlavoredCode" in debug.callersOf(URL_HOOK))
        assertTrue(PROVIDER in mergedManifest(project, "flavored", "freeDebug"))

        // Minified with the runtime's consumer rules: the hooks, the provider, the generated
        // configuration and RealCall's rewrite survive R8.
        val staging = DexReader.ofApk(apk(project, "flavored", "free", "staging"))
        assertTrue(staging.callersOf(OKHTTP_HOOK).any { it.startsWith("okhttp3/") }, staging.callersOf(OKHTTP_HOOK).toString())
        assertTrue("com/example/flavored/FlavoredCode" in staging.callersOf(URL_HOOK))
        assertTrue("dev/koga/hopi/android/generated/HopiGeneratedConfig" in staging.definedClasses)
        assertTrue("dev/koga/hopi/android/internal/HopiInitProvider" in staging.definedClasses)
        assertTrue(PROVIDER in mergedManifest(project, "flavored", "freeStaging"))
        // The positive control of the consumer rules' -dontwarn lines: R8 kept the network tool's
        // reference to the Ktor recorder, whose hopi-ktor, Ktor and kotlinx-io classes are missing
        // here, and the build passed (-dontobfuscate: the name is the source's).
        assertTrue(KTOR_HOOKS_CLASS in staging.definedClasses, staging.definedClasses.filter { it.startsWith("dev/koga/hopi/") }.toString())

        val qa = DexReader.ofApk(apk(project, "flavored", "free", "qa"))
        assertEquals(emptyList(), qa.referencedTypes.filter { it.startsWith("dev/koga/hopi/") })
        assertTrue(REAL_CALL in qa.callersOf(INTERCEPTORS))
        assertTrue("com/example/flavored/FlavoredCode" in qa.callersOf(OPEN_CONNECTION))
        assertEquals(emptyList(), qa.definedClasses.filter { it.startsWith("dev/koga/hopi/") }, "qa defines no Hopi class")
        assertFalse(PROVIDER in mergedManifest(project, "flavored", "freeQa"))
    }

    private fun apk(project: File, module: String, flavor: String, buildType: String): File =
        project.resolve("$module/build/outputs/apk/$flavor/$buildType").walkTopDown().single { it.extension == "apk" }

    /**
     * The published-coordinates path (a consumer of Maven Local): the app names
     * `io.github.felipekoga.hopi:hopi-network` and `hopi-perf` as debugImplementation, which bring
     * `hopi-core`. A debug-only adapter brings in `hopi-ktor` and `hopi-api`. The release APK
     * must contain none of these. The stand-ins are jars with one marker class
     * each, published by a build of their own into a repository of the fixture; core's also holds
     * the generated configuration's base class and the tool interface, and the network and perf
     * tools the generated class names implement it (the fixture enables perf).
     */
    @Test
    fun publishedCoordinatesArePerVariant() {
        val root = fixtures.resolve("coordinates")
        root.deleteRecursively()
        val version = System.getProperty("hopi.version")
        val project = consumer(root, publishStandIns(root), "app", "shared")
        project.write(
            "shared/build.gradle.kts",
            """
            plugins { `java-library` }
            java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
            dependencies {
                api("io.github.felipekoga.hopi:hopi-ktor:$version")
                api("io.github.felipekoga.hopi:hopi-api:$version")
            }
            """.trimIndent(),
        )
        project.write(
            "app/build.gradle.kts",
            androidModule(
                "com.android.application", "com.example.consumer", hopi = true,
                // The stand-in repository has no noop. Both a KMP dependency and a platform
                // dependency from a POM must resolve to the debug API already in :shared.
                dependencies = "debugImplementation(project(\":shared\")); " +
                    "debugImplementation(\"io.github.felipekoga.hopi:hopi-track:$version\"); " +
                    "debugImplementation(\"io.github.felipekoga.hopi:hopi-track-jvm:$version\"); " +
                    "debugImplementation(\"io.github.felipekoga.hopi:hopi-network:$version\"); " +
                    "debugImplementation(\"io.github.felipekoga.hopi:hopi-perf:$version\")",
            ),
        )
        project.write("app/src/main/AndroidManifest.xml", MANIFEST)
        project.write(
            "app/src/main/java/com/example/consumer/AppCode.java",
            "package com.example.consumer; public final class AppCode {}",
        )

        val result = runner(project, ":app:assembleDebug", ":app:assembleRelease").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:generateDebugHopiConfig")?.outcome, result.output)
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:hopiReleaseGuardRelease")?.outcome, result.output)
        val debug = DexReader.ofApk(project.resolve("app/build/outputs/apk/debug/app-debug.apk")).definedClasses
        val release = DexReader.ofApk(project.resolve("app/build/outputs/apk/release/app-release-unsigned.apk"))
        for (module in listOf("hopi-ktor", "hopi-api", "hopi-core", "hopi-network", "hopi-perf")) {
            assertTrue("dev/koga/hopi/standin/${marker(module)}" in debug, "debug has $module: ${debug.filter { it.startsWith("dev/koga/hopi/") }}")
        }
        assertTrue("dev/koga/hopi/android/generated/HopiGeneratedConfig" in debug)
        assertTrue("com/example/consumer/AppCode" in release.definedClasses)
        assertEquals(emptyList(), release.definedClasses.filter { it.startsWith("dev/koga/hopi/") })
        assertEquals(emptyList(), release.referencedTypes.filter { it.startsWith("dev/koga/hopi/") })
    }

    /** `hopi-network` → `HopiNetwork`. */
    private fun marker(module: String): String = module.split('-').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

    /**
     * Publishes stand-ins of the published modules into `<root>/repo`, by a build of their own, and
     * returns that repository: jars with one marker class each; core's also holds the generated
     * configuration's base class and the tool interface, and the network and perf tools the
     * generated class names implement it, so both depend on core, as the runtimes do.
     */
    private fun publishStandIns(root: File): String {
        val version = System.getProperty("hopi.version")
        val repo = root.resolve("repo").path.replace("\\", "/")
        val standIns = root.resolve("stand-ins")
        writeGradleFiles(standIns)
        val published = listOf("hopi-api", "hopi-core", "hopi-network", "hopi-ktor", "hopi-perf", "vendor")
        standIns.write("settings.gradle.kts", published.joinToString("\n") { "include(\":$it\")" })
        standIns.write(
            "build.gradle.kts",
            """
            subprojects {
                apply(plugin = "java-library")
                apply(plugin = "maven-publish")
                group = "io.github.felipekoga.hopi"
                version = "$version"
                configure<JavaPluginExtension> {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
                configure<PublishingExtension> {
                    repositories { maven { name = "standIns"; url = uri("$repo") } }
                    publications { create<MavenPublication>("maven") { from(components["java"]) } }
                }
            }
            // The tools the generated configuration names implement core's tool interface, and
            // bring core as the runtimes do (api): an app names only the runtimes.
            for (tool in listOf(":hopi-network", ":hopi-perf")) {
                project(tool) { dependencies { "api"(project(":hopi-core")) } }
            }
            """.trimIndent(),
        )
        for (module in published) {
            val name = marker(module)
            val pkg = if (module == "vendor") "com.example.vendor" else "dev.koga.hopi.standin"
            standIns.write("$module/src/main/java/${pkg.replace('.', '/')}/$name.java", "package $pkg;\npublic final class $name {}\n")
        }
        // The generated configuration of a debuggable variant extends core's HopiConfigValues and
        // constructs the tools it lists.
        standIns.write("hopi-core/src/main/java/dev/koga/hopi/android/internal/HopiConfigValues.java", CONFIG_VALUES)
        standIns.write("hopi-core/src/main/java/dev/koga/hopi/core/start/HopiTool.java", TOOL)
        standIns.write("hopi-network/src/main/java/dev/koga/hopi/android/internal/NetworkTool.java", NETWORK_TOOL)
        standIns.write("hopi-perf/src/main/java/dev/koga/hopi/perf/internal/PerfEntry.java", PERF_ENTRY)
        runner(standIns, "publishAllPublicationsToStandInsRepository").build()
        return repo
    }

    /**
     * A consumer of the published coordinates, as of Maven Local, in `<root>/consumer`: the plugin
     * from the TestKit repository, `io.github.felipekoga.hopi` from [repo] only, and [modules] included.
     */
    private fun consumer(root: File, repo: String, vararg modules: String, kmp: Boolean = false): File {
        val project = root.resolve("consumer")
        writeGradleFiles(project)
        project.write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri("${System.getProperty("hopi.functionalRepo").replace("\\", "/")}") }
                    google()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    maven {
                        url = uri("$repo")
                        content { includeGroup("io.github.felipekoga.hopi") }
                    }
                    google()
                    mavenCentral()
                }
            }
            """.trimIndent() + modules.joinToString("") { "\ninclude(\":$it\")" } + "\n",
        )
        val platform = if (kmp) "org.jetbrains.kotlin.multiplatform" else "com.android.application"
        val platformVersion = System.getProperty(if (kmp) "hopi.kotlinVersion" else "hopi.agpVersion")
        project.write(
            "build.gradle.kts",
            """
            plugins {
                id("$platform") version "$platformVersion" apply false
                id("io.github.felipekoga.hopi") version "${System.getProperty("hopi.version")}" apply false
            }
            """.trimIndent(),
        )
        return project
    }

    /**
     * The release guard's negative cases (E3.6-c of the runtime-split evaluation): a runtime on a
     * release runtime classpath fails the build in `hopiReleaseGuardRelease`, before any dex task and
     * with no APK, and the failure names the runtime and what brings it. The runtime is named by
     * project (`releaseImplementation(project(":hopi-network"))`, in the apps fixture), by its
     * published coordinates (`releaseImplementation("io.github.felipekoga.hopi:hopi-network:…")`), or by a
     * library for every variant (`implementation(project(":sdk"))`, whose own `implementation`
     * names it); `-Phopi.guardCase` picks the case, which each fixture's app script reads. The
     * failure says to remove only the runtime something other than a runtime brings: `hopi-network`,
     * never the core it brings.
     */
    @Test
    fun aRuntimeInANonDebuggableVariantFailsTheBuild() {
        val apps = fixture("apps")
        val byProject = runner(apps, ":app:assembleRelease", "-Phopi.guardCase=project").buildAndFail()
        // Each component as Gradle displays it, then what depends on it, the app itself left out.
        val networkProject = projectComponent(":hopi-network")
        assertGuardFailed(apps, byProject, networkProject, networkProject, "${projectComponent(":hopi-core")} (via $networkProject)")

        val root = fixtures.resolve("guard")
        root.deleteRecursively()
        val version = System.getProperty("hopi.version")
        val consumer = consumer(root, publishStandIns(root), "app", "sdk", "vendor-sdk")
        consumer.write(
            "vendor-sdk/build.gradle.kts",
            """
            configurations.create("default")
            artifacts.add("default", file("vendor.aar"))
            """.trimIndent(),
        )
        consumer.write(
            "sdk/build.gradle.kts",
            """
            plugins { `java-library` }
            java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
            val ktor = providers.gradleProperty("hopi.guardCase").orNull == "ktor"
            dependencies {
                if (ktor) implementation("io.github.felipekoga.hopi:hopi-ktor:$version")
                else implementation("io.github.felipekoga.hopi:hopi-network:$version")
            }
            """.trimIndent(),
        )
        consumer.write(
            "app/build.gradle.kts",
            androidModule("com.android.application", "com.example.consumer", hopi = true) + "\n" +
                """
                val guardCase = providers.gradleProperty("hopi.guardCase").orNull
                // Disabling the debug tools cannot disable either production check.
                if (guardCase == "api" || guardCase == "debuggable") hopi { enabled.set(false) }
                if (guardCase == "coordinates") dependencies { "releaseImplementation"("io.github.felipekoga.hopi:hopi-network:$version") }
                if (guardCase == "transitive" || guardCase == "ktor") dependencies { "implementation"(project(":sdk")) }
                if (guardCase == "compileOnly") dependencies { "compileOnly"("io.github.felipekoga.hopi:hopi-network:$version") }
                if (guardCase == "api") dependencies { "implementation"("io.github.felipekoga.hopi:hopi-api:$version") }
                if (guardCase == "aar") dependencies { "implementation"(files("vendor.aar")) }
                if (guardCase == "jar") dependencies { "compileOnly"(files("vendor.jar")) }
                if (guardCase == "wrapped") dependencies { "implementation"(project(":vendor-sdk")) }
                if (guardCase == "debuggable") android { buildTypes.getByName("release").isDebuggable = true }
                """.trimIndent() + "\n",
        )
        consumer.write("app/src/main/AndroidManifest.xml", MANIFEST)
        val network = "io.github.felipekoga.hopi:hopi-network:$version"
        val core = "io.github.felipekoga.hopi:hopi-core:$version (via $network)"
        val byCoordinates = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=coordinates").buildAndFail()
        assertGuardFailed(consumer, byCoordinates, network, network, core)
        val byLibrary = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=transitive").buildAndFail()
        assertGuardFailed(consumer, byLibrary, network, "$network (via ${projectComponent(":sdk")})", core)
        // compileOnly would compile, package nothing and fail at run time: the compile classpath is walked too.
        val byCompileOnly = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=compileOnly").buildAndFail()
        assertGuardFailed(consumer, byCompileOnly, network, network, core)

        val api = "io.github.felipekoga.hopi:hopi-api:$version"
        val ktor = "io.github.felipekoga.hopi:hopi-ktor:$version"
        assertGuardFailed(consumer, runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=api").buildAndFail(), api, api)
        val byKtor = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=ktor").buildAndFail()
        assertGuardFailed(consumer, byKtor, ktor, "$ktor (via ${projectComponent(":sdk")})")

        // File dependencies lack coordinates. Neither the AAR nor its nested JAR names Hopi.
        val jar = root.resolve("repo/io/github/felipekoga/hopi/hopi-network/$version/hopi-network-$version.jar")
        jar.copyTo(consumer.resolve("app/vendor.jar"))
        val local = consumer.resolve("app/vendor.aar")
        writeAar(local, jar)
        for (extension in listOf("jar", "aar")) {
            val result = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=$extension").buildAndFail()
            assertTrue("Hopi code in production dependency" in result.output && "vendor.$extension" in result.output, result.output)
            assertEquals(TaskOutcome.FAILED, result.task(":app:hopiReleaseGuardRelease")?.outcome, result.output)
            assertFalse(consumer.resolve("app/build/outputs/apk/release").exists(), "no release APK")
        }
        val unsafe = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=debuggable").buildAndFail()
        assertTrue("release variant release must not be debuggable" in unsafe.output, unsafe.output)

        // A project's default artifact can expose the same file under a neutral project name.
        val wrapped = consumer.resolve("vendor-sdk/vendor.aar")
        local.copyTo(wrapped)
        val rejected = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=wrapped").buildAndFail()
        assertEquals(TaskOutcome.FAILED, rejected.task(":app:hopiReleaseGuardRelease")?.outcome, rejected.output)
        assertTrue("Hopi code in production dependency" in rejected.output, rejected.output)
        assertFalse(consumer.resolve("app/build/outputs/apk/release").exists(), "no release APK")

        // Change only the bytes in that AAR. A clean SDK must make it through to the APK.
        writeAar(wrapped, root.resolve("repo/io/github/felipekoga/hopi/vendor/$version/vendor-$version.jar"))
        val clean = runner(consumer, ":app:assembleRelease", "-Phopi.guardCase=wrapped").build()
        assertEquals(TaskOutcome.SUCCESS, clean.task(":app:hopiReleaseGuardRelease")?.outcome, clean.output)
        val dex = DexReader.ofApk(consumer.resolve("app/build/outputs/apk/release/app-release-unsigned.apk"))
        assertTrue("com/example/vendor/Vendor" in dex.definedClasses)
        assertTrue(dex.referencedTypes.none { it.startsWith("dev/koga/hopi/") })
    }

    private fun writeAar(file: File, jar: File) {
        java.util.zip.ZipOutputStream(file.outputStream()).use { aar ->
            aar.putNextEntry(java.util.zip.ZipEntry("AndroidManifest.xml"))
            aar.write("""<manifest package="com.example.vendor"/>""".encodeToByteArray())
            aar.putNextEntry(java.util.zip.ZipEntry("classes.jar"))
            jar.inputStream().use { it.copyTo(aar) }
        }
    }

    /**
     * The guard failed [result], naming each of [components] and saying to remove [remove] alone,
     * and nothing was dexed (`dexBuilder…`, `merge…Dex…`) or packaged.
     */
    private fun assertGuardFailed(project: File, result: org.gradle.testkit.runner.BuildResult, remove: String, vararg components: String) {
        assertTrue("variant release is not debuggable" in result.output, result.output)
        for (component in components) assertTrue(component in result.output, "the failure names $component: ${result.output}")
        assertTrue("declare $remove as debugImplementation" in result.output, "the failure names $remove alone: ${result.output}")
        assertEquals(TaskOutcome.FAILED, result.task(":app:hopiReleaseGuardRelease")?.outcome, result.output)
        val dexTasks = result.tasks.map { it.path }.filter { path -> path.substringAfterLast(':').let { it.startsWith("dex") || "Dex" in it } }
        assertEquals(emptyList(), dexTasks, "no dex task ran")
        assertFalse(project.resolve("app/build/outputs/apk/release").exists(), "no release APK")
    }

    @Test
    fun applyingItToALibraryFailsWithTheReason() {
        val project = fixture("library")
        val result = runner(project, ":lib:assembleDebug").buildAndFail()
        assertTrue("apply io.github.felipekoga.hopi to the Android application module" in result.output, result.output)
    }

    /** A desktop classpath must have exactly one provider of HopiAnalytics, regardless of JAR order. */
    @Test
    fun jvmPrefersTheApiOnlyWhenAlreadyOnTheClasspath() {
        val root = fixtures.resolve("kmp-desktop")
        root.deleteRecursively()
        val version = System.getProperty("hopi.version")
        val group = "io.github.felipekoga.hopi"
        val repo = root.resolve("repo")
        // Stand-ins for the KMP coordinates and for JVM coordinates named directly by Maven POMs.
        // Only dependency resolution matters here. Neither the fixture nor the stand-ins need a compiler.
        for (module in listOf("hopi-track", "hopi-api", "hopi-ktor", "hopi-start", "hopi-track-jvm", "hopi-api-jvm")) {
            val path = "${group.replace('.', '/')}/$module/$version/$module-$version"
            val apiScope = when (module) {
                "hopi-ktor" -> "compile"
                "hopi-start" -> "runtime" // In the real graph the runtime dependency comes through core.
                else -> null
            }
            val dependency = if (apiScope != null) {
                "<dependencies><dependency><groupId>$group</groupId><artifactId>hopi-api</artifactId>" +
                    "<version>$version</version><scope>$apiScope</scope></dependency></dependencies>"
            } else ""
            repo.write(
                "$path.pom",
                "<project><modelVersion>4.0.0</modelVersion><groupId>$group</groupId>" +
                    "<artifactId>$module</artifactId><version>$version</version>$dependency</project>",
            )
            java.util.jar.JarOutputStream(repo.resolve("$path.jar").outputStream()).use { }
        }
        val cases = listOf("noop", "direct", "ktor", "start", "platform")
        val project = consumer(root, repo.invariantSeparatorsPath, *cases.toTypedArray(), kmp = true)
        for (name in cases) {
            project.write(
                "$name/build.gradle.kts",
                """
                plugins {
                    kotlin("multiplatform")
                    id("io.github.felipekoga.hopi")
                }
                kotlin {
                    jvm("desktop")
                    sourceSets.commonMain.dependencies {
                        implementation(if (project.name == "platform") "$group:hopi-track-jvm:$version" else "$group:hopi-track:$version")
                    }
                    sourceSets.getByName("desktopMain").dependencies {
                        when (project.name) {
                            "direct" -> implementation("$group:hopi-api:$version")
                            "ktor" -> implementation("$group:hopi-ktor:$version")
                            "start" -> implementation("$group:hopi-start:$version")
                            "platform" -> implementation("$group:hopi-api-jvm:$version")
                            else -> Unit
                        }
                    }
                }
                tasks.register<Sync>("collectHopi") {
                    for (scope in listOf("Compile", "Runtime")) {
                        from(configurations.getByName("desktop" + scope + "Classpath")) { into(scope) }
                    }
                    include("hopi-*.jar")
                    into(layout.buildDirectory.dir("hopi"))
                }
                """.trimIndent(),
            )
        }
        val result = kmpRunner(project, emptyMap(), "collectHopi", "-Phopi.enabled=true").build()
        fun expect(name: String, scope: String, vararg modules: String) {
            val jars = project.resolve("$name/build/hopi/$scope").listFiles().orEmpty().map { it.name.removeSuffix("-$version.jar") }
            assertEquals(modules.sorted(), jars.sorted(), "$name $scope\n${result.output}")
        }
        for (scope in listOf("Compile", "Runtime")) {
            expect("noop", scope, "hopi-track")
            expect("direct", scope, "hopi-api")
            expect("ktor", scope, "hopi-api", "hopi-ktor")
            expect("platform", scope, "hopi-api-jvm")
        }
        expect("start", "Compile", "hopi-start", "hopi-track")
        expect("start", "Runtime", "hopi-start", "hopi-api")
    }

    /** Switch a single consumer between Debug and Release without cleaning the source directory. */
    @Test
    fun aKmpModuleGetsHopiStartInADebugBuildOnly() {
        val project = kmpFixture()
        val setup = project.resolve("shared/build/generated/hopi/iosMain/kotlin/dev/koga/hopi/setup/Hopi.kt")
        val tasks = arrayOf(":shared:hopiReport", ":shared:generateHopiSetup")
        val guard = ":shared:hopiReleaseGuardLinkReleaseFrameworkIosSimulatorArm64"

        val debug = kmpRunner(project, mapOf("CONFIGURATION" to "Debug"), *tasks).build()
        val debugReport = report(debug.output)
        assertEquals(":hopi-api,:hopi-core,:hopi-start", debugReport["compile"], debug.output)
        assertEquals("false", debugReport["commonMain API"], debug.output)
        assertEquals(":hopi-api,:hopi-start", debugReport["export debugFramework"], debug.output)
        assertEquals("", debugReport["export releaseFramework"], debug.output)
        assertEquals("", debugReport["link debugFramework"], "a Debug link has no guard")
        assertEquals("hopiReleaseGuardLinkReleaseFrameworkIosSimulatorArm64", debugReport["link releaseFramework"])
        assertEquals("1", debugReport["generated source sets"], "each iOS compilation must see Hopi's source exactly once")
        assertEquals("iosMain", debugReport["setup source"], "the shared Kotlin entry point needs to see Hopi.start()")
        val debugSetup = setup.readText()
        assertTrue("        dev.koga.hopi.start.Hopi.start {\n" in debugSetup, debugSetup)
        for (line in listOf("agentBridge = true", "persistRules = false", "maxBodyBytes = 1024L", "redactHeaders(\"X-Api-Key\")", "network = true", "perf = true", "rules = true", "analytics = false", "logs = false", "a11y = true")) {
            assertTrue("            $line\n" in debugSetup, "$line in $debugSetup")
        }

        val again = kmpRunner(project, mapOf("CONFIGURATION" to "Debug"), *tasks).build()
        assertTrue("Reusing configuration cache." in again.output, again.output)
        assertEquals(debugReport, report(again.output))

        val release = kmpRunner(project, mapOf("CONFIGURATION" to "Release"), *tasks).build()
        assertTrue("environment variable 'CONFIGURATION' has changed" in release.output, "Release configures again: ${release.output}")
        val releaseReport = report(release.output)
        assertEquals("", releaseReport["compile"], release.output)
        assertEquals("", releaseReport["export debugFramework"], release.output)
        assertEquals("", releaseReport["export releaseFramework"], release.output)
        assertFalse(setup.exists(), "a Release build must remove the Debug setup")
        val passed = kmpRunner(project, mapOf("CONFIGURATION" to "Release"), guard).build()
        assertEquals(TaskOutcome.SUCCESS, passed.task(guard)?.outcome, passed.output)

        val disabled = kmpRunner(project, mapOf("CONFIGURATION" to "Debug"), *tasks, "-Phopi.enabled=false").build()
        assertEquals("", report(disabled.output)["compile"], disabled.output)
        assertFalse(setup.exists(), "a disabled Debug build must not generate Hopi")

        // A module with a single iOS target may have no intermediate iosMain source set.
        val single = kmpRunner(project, mapOf("CONFIGURATION" to "Debug"), *tasks, "-PsingleIos").build()
        assertEquals(":hopi-api,:hopi-core,:hopi-start", report(single.output)["compile"], single.output)
        assertEquals("1", report(single.output)["generated source sets"], single.output)
        assertTrue(setup.isFile)

        // A Release link still shares the Debug compilation when both are requested together.
        val refused = kmpRunner(project, emptyMap(), guard, "-Phopi.enabled=true").buildAndFail()
        assertEquals(TaskOutcome.FAILED, refused.task(guard)?.outcome, refused.output)
        val failure = "Hopi's iOS release guard: :shared:linkReleaseFrameworkIosSimulatorArm64 has Hopi on its classpath: "
        assertTrue(failure in refused.output, refused.output)
        val start = projectComponent(":hopi-start")
        for (component in listOf(start, "${projectComponent(":hopi-core")} (via $start)", projectComponent(":hopi-api"))) {
            assertTrue(component in refused.output, "the failure names $component: ${refused.output}")
        }
        val legacy = kmpRunner(project, emptyMap(), ":shared:verifyIosReleaseExcludesCapture", "-Phopi.enabled=true").buildAndFail()
        assertEquals(TaskOutcome.FAILED, legacy.task(guard)?.outcome, legacy.output)

        val installGuard = ":shared:hopiReleaseGuardLinkDebugFrameworkIosSimulatorArm64"
        val archive = kmpRunner(project, mapOf("CONFIGURATION" to "Debug", "ACTION" to "install"), installGuard).buildAndFail()
        assertEquals(TaskOutcome.FAILED, archive.task(installGuard)?.outcome, archive.output)
        assertTrue(projectComponent(":hopi-start") in archive.output, archive.output)
    }

    @Test
    fun aReleaseLinkRefusesHopiFromTheAppAndLocalKlibs() {
        val project = kmpFixture()
        val guard = ":shared:hopiReleaseGuardLinkReleaseFrameworkIosSimulatorArm64"
        for (name in listOf("hopi-api", "hopi-ktor")) {
            val failed = kmpRunner(project, emptyMap(), guard, "-PincludeModule=$name", "-Phopi.enabled=false").buildAndFail()
            assertEquals(TaskOutcome.FAILED, failed.task(guard)?.outcome, failed.output)
            assertTrue(projectComponent(":$name") in failed.output, failed.output)
        }
        val export = kmpRunner(project, emptyMap(), guard, "-PexportApi").buildAndFail()
        assertEquals(TaskOutcome.FAILED, export.task(guard)?.outcome, export.output)
        assertTrue(projectComponent(":hopi-api") in export.output, export.output)

        val local = project.resolve("shared/vendor.klib")
        java.util.zip.ZipOutputStream(local.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("default/manifest"))
            zip.write("unique_name=io.github.felipekoga.hopi\\:hopi-api\n".toByteArray())
            zip.closeEntry()
        }
        val file = kmpRunner(project, emptyMap(), guard, "-PlocalKlib").buildAndFail()
        assertEquals(TaskOutcome.FAILED, file.task(guard)?.outcome, file.output)
        assertTrue("Hopi code in production dependency" in file.output && local.name in file.output, file.output)
    }

    @Test
    fun aReleaseLinkInspectsKlibsProvidedByAnotherProject() {
        val project = kmpFixture()
        project.resolve("settings.gradle.kts").appendText("include(\":vendor\")\n")
        project.write(
            "vendor/build.gradle.kts",
            """
            configurations.create("default")
            artifacts.add("default", file("repacked.klib"))
            """.trimIndent() + "\n",
        )
        val artifact = project.resolve("vendor/repacked.klib")
        fun writeKlib(packageName: String) {
            java.util.zip.ZipOutputStream(artifact.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("default/manifest"))
                zip.write("unique_name=vendor\n".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("default/linkdata/package_$packageName/0_library.knm"))
                zip.closeEntry()
            }
        }

        val guard = ":shared:hopiReleaseGuardLinkReleaseFrameworkIosSimulatorArm64"
        val tasks = arrayOf(":shared:hopiReport", guard, "-PincludeModule=vendor")
        writeKlib("example.vendor")
        val clean = kmpRunner(project, emptyMap(), *tasks).build()
        assertEquals(":vendor", report(clean.output)["compile"], clean.output)
        assertEquals(TaskOutcome.SUCCESS, clean.task(guard)?.outcome, clean.output)

        // Same project, manifest and filename. Only the package inside the KLIB changes.
        writeKlib("dev.koga.hopi.api")
        val failed = kmpRunner(project, emptyMap(), *tasks).buildAndFail()
        assertEquals(TaskOutcome.FAILED, failed.task(guard)?.outcome, failed.output)
        assertTrue("Hopi code in production dependency" in failed.output && artifact.name in failed.output, failed.output)
    }

    /**
     * `io.github.felipekoga.hopi` in the root's `plugins { }` (with `apply false`) and the Kotlin plugin in the
     * module's: the plugin's classes, in the root's scope, cannot see the module's Kotlin plugin, so
     * applying it fails with the same-scope rule, not by calling that Kotlin plugin too old.
     */
    @Test
    fun aKotlinPluginOutOfTheHopiPluginsScopeFailsWithTheScopeRule() {
        val root = fixtures.resolve("kmp-scope")
        root.deleteRecursively()
        writeGradleFiles(root)
        root.write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri("${System.getProperty("hopi.functionalRepo").replace("\\", "/")}") }
                    mavenCentral()
                }
            }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            include(":shared")
            """.trimIndent() + "\n",
        )
        root.write("build.gradle.kts", "plugins {\n    id(\"io.github.felipekoga.hopi\") version \"${System.getProperty("hopi.version")}\" apply false\n}\n")
        root.write(
            "shared/build.gradle.kts",
            """
            plugins {
                kotlin("multiplatform") version "${System.getProperty("hopi.kotlinVersion")}"
                id("io.github.felipekoga.hopi")
            }
            kotlin { iosSimulatorArm64() }
            """.trimIndent() + "\n",
        )
        val result = kmpRunner(root, emptyMap(), ":shared:help").buildAndFail()
        val rule = "io.github.felipekoga.hopi cannot see the classes of the Kotlin Gradle plugin that :shared applies, which it runs on: " +
            "declare org.jetbrains.kotlin.multiplatform and io.github.felipekoga.hopi in the same plugins { } block"
        assertTrue(rule in result.output, result.output)
        assertFalse("too old to report itself" in result.output, result.output)
    }

    /** The `hopi-report <key>: <value>` lines of the KMP fixture's `hopiReport`. */
    private fun report(output: String): Map<String, String> = output.lines()
        .filter { it.startsWith("hopi-report ") }
        .associate { it.removePrefix("hopi-report ").substringBefore(": ") to it.substringAfter(": ", "") }

    /** [runner] with no Xcode variable of the developer's environment, then [environment]. */
    private fun kmpRunner(project: File, environment: Map<String, String>, vararg arguments: String): GradleRunner =
        runner(project, *arguments).withEnvironment(
            System.getenv() - setOf("CONFIGURATION", "KOTLIN_FRAMEWORK_BUILD_TYPE", "ACTION") +
                ("GRADLE_RO_DEP_CACHE" to File(System.getProperty("user.home"), ".gradle/caches").path) + environment,
        )

    /**
     * An iOS-only KMP build with no AGP: `shared` applies the plugin (with a `hopi { }` block, a
     * legacy release-check exemption and `hopiReport`, which reports the project dependencies
     * of each configuration and link). The Hopi projects are stand-ins without source files.
     */
    private fun kmpFixture(): File {
        val root = fixtures.resolve("kmp")
        root.deleteRecursively()
        writeGradleFiles(root)
        val kotlin = System.getProperty("hopi.kotlinVersion")
        root.write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri("${System.getProperty("hopi.functionalRepo").replace("\\", "/")}") }
                    mavenCentral()
                }
            }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            include(":shared", ":hopi-api", ":hopi-start", ":hopi-core", ":hopi-ktor")
            """.trimIndent() + "\n",
        )
        root.write(
            "build.gradle.kts",
            """
            plugins {
                kotlin("multiplatform") version "$kotlin" apply false
                id("io.github.felipekoga.hopi") version "${System.getProperty("hopi.version")}" apply false
            }
            """.trimIndent() + "\n",
        )
        val standIn = "plugins { kotlin(\"multiplatform\") }\nkotlin {\n    iosArm64()\n    iosSimulatorArm64()\n"
        root.write("hopi-api/build.gradle.kts", "$standIn}\n")
        root.write("hopi-ktor/build.gradle.kts", "$standIn    sourceSets.commonMain.dependencies { implementation(project(\":hopi-api\")) }\n}\n")
        root.write("hopi-core/build.gradle.kts", "$standIn}\n")
        root.write("hopi-start/build.gradle.kts", "$standIn    sourceSets.commonMain.dependencies { implementation(project(\":hopi-core\")) }\n}\n")
        root.write("shared/build.gradle.kts", KMP_MODULE)
        return root
    }

    private fun runner(project: File, vararg tasks: String): GradleRunner = GradleRunner.create()
        .withProjectDir(project)
        .withTestKitDir(testKit)
        .let { runner -> gradleVersion?.let(runner::withGradleVersion) ?: runner }
        .withArguments(*tasks, "--configuration-cache", "--stacktrace")
        // Gradle's read-only dependency cache: AGP and its dependencies come from the developer's
        // cache without writing to it; anything missing is downloaded into the TestKit directory.
        .withEnvironment(System.getenv() + ("GRADLE_RO_DEP_CACHE" to File(System.getProperty("user.home"), ".gradle/caches").path))
        .forwardOutput()

    private fun mergedManifest(project: File, module: String, variant: String): String =
        project.resolve("$module/build/intermediates/merged_manifest/$variant").walkTopDown().first { it.name == "AndroidManifest.xml" }.readText()

    private fun fixture(name: String): File {
        val root = fixtures.resolve(name)
        root.deleteRecursively()
        val version = System.getProperty("hopi.version")
        val agp = System.getProperty("hopi.agpVersion")
        val okhttp = System.getProperty("hopi.okhttpVersion")
        val repo = System.getProperty("hopi.functionalRepo")
        writeGradleFiles(root)
        val modules = if (name == "apps") listOf("app", "plain", "flavored", "nonet", "notools", "sdk", "ktorstubs", "hopi-core", "hopi-network", "hopi-perf") else listOf("lib")
        root.write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri("${repo.replace("\\", "/")}") }
                    google()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                }
            }
            ${modules.joinToString("\n") { "include(\":$it\")" }}
            """.trimIndent(),
        )
        root.write(
            "build.gradle.kts",
            """
            plugins {
                id("com.android.application") version "$agp" apply false
                id("com.android.library") version "$agp" apply false
                id("io.github.felipekoga.hopi") version "$version" apply false
            }
            """.trimIndent(),
        )
        if (name == "library") {
            root.write("lib/build.gradle.kts", androidModule("com.android.library", "com.example.lib", hopi = true))
            return root
        }
        root.write(
            "app/build.gradle.kts",
            androidModule(
                "com.android.application", "com.example.app", hopi = true,
                dependencies = "implementation(project(\":sdk\")); debugImplementation(project(\":hopi-network\"))",
            ) + "\n" +
                """
                // The release guard's negative case by project (aRuntimeInANonDebuggableVariantFailsTheBuild).
                if (providers.gradleProperty("hopi.guardCase").orNull == "project") dependencies { "releaseImplementation"(project(":hopi-network")) }
                """.trimIndent() + "\n",
        )
        root.write(
            "app/src/main/java/com/example/app/AppCode.java",
            """
            package com.example.app;

            public final class AppCode {
                public static java.net.URLConnection open(String url) throws java.io.IOException {
                    return new java.net.URL(url).openConnection();
                }
            }
            """.trimIndent(),
        )
        root.write("plain/build.gradle.kts", androidModule("com.android.application", "com.example.plain", hopi = true, dependencies = "debugImplementation(project(\":hopi-network\"))"))
        val okhttp5 = System.getProperty("hopi.okhttp5Version")
        root.write(
            "flavored/build.gradle.kts",
            androidModule(
                "com.android.application", "com.example.flavored", hopi = true,
                // The runtime in each debuggable build type, the custom one included.
                dependencies = "implementation(\"com.squareup.okhttp3:okhttp:$okhttp5\"); debugImplementation(project(\":hopi-network\")); \"stagingImplementation\"(project(\":hopi-network\"))",
                extra = """
                    flavorDimensions += "tier"
                    productFlavors {
                        create("free") { dimension = "tier" }
                        create("paid") { dimension = "tier" }
                    }
                    buildTypes {
                        create("staging") {
                            initWith(getByName("debug"))
                            isDebuggable = true
                            isMinifyEnabled = true
                            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro")
                            matchingFallbacks += "debug"
                        }
                        create("qa") {
                            initWith(getByName("release"))
                            isDebuggable = false
                            matchingFallbacks += "release"
                        }
                    }
                """.trimIndent(),
            ),
        )
        root.write("flavored/rules.pro", "-dontobfuscate\n-keep class com.example.** { *; }\n")
        root.write(
            "flavored/src/main/java/com/example/flavored/FlavoredCode.java",
            """
            package com.example.flavored;

            import okhttp3.OkHttpClient;
            import okhttp3.Request;

            public final class FlavoredCode {
                public static Object call(String url) throws java.io.IOException {
                    new OkHttpClient().newCall(new Request.Builder().url(url).build()).execute().close();
                    return new java.net.URL(url).openConnection();
                }
            }
            """.trimIndent(),
        )
        // Perf's runtime alone, and no runtime at all: a generated configuration with perf's tool, or nothing.
        root.write(
            "nonet/build.gradle.kts",
            androidModule("com.android.application", "com.example.nonet", hopi = true, dependencies = "debugImplementation(project(\":hopi-perf\"))"),
        )
        root.write("notools/build.gradle.kts", androidModule("com.android.application", "com.example.notools", hopi = true))
        for (module in listOf("nonet", "notools")) {
            root.write(
                "$module/src/main/java/com/example/$module/AppCode.java",
                """
                package com.example.$module;

                public final class AppCode {
                    public static java.net.URLConnection open(String url) throws java.io.IOException {
                        return new java.net.URL(url).openConnection();
                    }
                }
                """.trimIndent(),
            )
        }
        for (app in listOf("app", "plain", "flavored", "nonet", "notools")) {
            root.write("$app/src/main/AndroidManifest.xml", MANIFEST)
        }
        root.write(
            "plain/src/main/java/com/example/plain/PlainCode.java",
            """
            package com.example.plain;

            public final class PlainCode {
                public static java.io.InputStream read(String url) throws java.io.IOException {
                    return new java.net.URL(url).openStream();
                }
            }
            """.trimIndent(),
        )
        root.write(
            "sdk/build.gradle.kts",
            """
            plugins { `java-library` }
            java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
            dependencies { implementation("com.squareup.okhttp3:okhttp:$okhttp") }
            """.trimIndent(),
        )
        // Stubs of what the Ktor recorder is compiled against (hopi-ktor's hooks interface, Ktor's
        // plugin builder, kotlinx-io's Buffer): compileOnly for the hopi-network stand-in, so no app
        // of the fixture has them, as an app without Ktor has none of them.
        root.write(
            "ktorstubs/build.gradle.kts",
            """
            plugins { `java-library` }
            java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
            """.trimIndent(),
        )
        root.write("ktorstubs/src/main/java/io/ktor/client/plugins/api/ClientPluginBuilder.java", "package io.ktor.client.plugins.api;\npublic class ClientPluginBuilder {}\n")
        root.write("ktorstubs/src/main/java/kotlinx/io/Buffer.java", "package kotlinx.io;\npublic class Buffer {}\n")
        root.write(
            "ktorstubs/src/main/java/dev/koga/hopi/ktor/HopiKtorHooks.java",
            "package dev.koga.hopi.ktor;\npublic interface HopiKtorHooks {\n    void install(io.ktor.client.plugins.api.ClientPluginBuilder plugin);\n}\n",
        )
        root.write(
            "sdk/src/main/java/com/example/sdk/Sdk.java",
            """
            package com.example.sdk;

            import okhttp3.OkHttpClient;
            import okhttp3.Request;

            /** A third-party library: its own OkHttp client and HttpURLConnection, no Hopi. */
            public final class Sdk {
                private static final OkHttpClient CLIENT = new OkHttpClient();

                public static Object call(String url) throws java.io.IOException {
                    CLIENT.newCall(new Request.Builder().url(url).build()).execute().close();
                    return new java.net.URL(url).openConnection();
                }
            }
            """.trimIndent(),
        )
        // Stand-ins of core and the runtime with their class names: what the plugin adds, rewrites
        // calls to, constructs in the generated configuration, and declares in the manifest.
        root.write(
            "hopi-core/build.gradle.kts",
            androidModule(
                "com.android.library", "dev.koga.hopi.core", hopi = false,
                extra = "defaultConfig { consumerProguardFiles(\"consumer-rules.pro\") }",
            ),
        )
        File(System.getProperty("hopi.coreConsumerRules")).copyTo(root.resolve("hopi-core/consumer-rules.pro"))
        root.write(
            "hopi-core/src/main/AndroidManifest.xml",
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application>
                    <provider android:name="$PROVIDER" android:authorities="${'$'}{applicationId}.hopi-init" android:exported="false" />
                </application>
            </manifest>
            """.trimIndent(),
        )
        val coreInternal = "hopi-core/src/main/java/dev/koga/hopi/android/internal"
        root.write("$coreInternal/HopiConfigValues.java", CONFIG_VALUES)
        root.write("hopi-core/src/main/java/dev/koga/hopi/core/start/HopiTool.java", TOOL)
        root.write(
            "$coreInternal/HopiInitProvider.java",
            """
            package dev.koga.hopi.android.internal;
            import android.content.ContentProvider;
            import android.content.ContentValues;
            import android.database.Cursor;
            import android.net.Uri;
            public final class HopiInitProvider extends ContentProvider {
                @Override public boolean onCreate() { return true; }
                @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
                @Override public String getType(Uri u) { return null; }
                @Override public Uri insert(Uri u, ContentValues v) { return null; }
                @Override public int delete(Uri u, String s, String[] a) { return 0; }
                @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
            }
            """.trimIndent(),
        )
        root.write(
            "hopi-network/build.gradle.kts",
            androidModule(
                "com.android.library", "dev.koga.hopi.network", hopi = false,
                dependencies = "compileOnly(\"com.squareup.okhttp3:okhttp:$okhttp\"); api(project(\":hopi-core\")); compileOnly(project(\":ktorstubs\"))",
                extra = "defaultConfig { consumerProguardFiles(\"consumer-rules.pro\") }",
            ),
        )
        File(System.getProperty("hopi.consumerRules")).copyTo(root.resolve("hopi-network/consumer-rules.pro"))
        val internal = "hopi-network/src/main/java/dev/koga/hopi/android/internal"
        root.write("$internal/HopiOkHttpHooks.java", "package dev.koga.hopi.android.internal;\npublic final class HopiOkHttpHooks {\n    public static java.util.List<okhttp3.Interceptor> interceptors(okhttp3.OkHttpClient client) { return client.interceptors(); }\n}\n")
        root.write(
            "$internal/HopiUrlHooks.java",
            """
            package dev.koga.hopi.android.internal;
            import java.io.IOException;
            import java.net.URL;
            public final class HopiUrlHooks {
                public static java.net.URLConnection openConnection(URL url) throws IOException { return url.openConnection(); }
                public static java.net.URLConnection openConnection(URL url, java.net.Proxy proxy) throws IOException { return url.openConnection(proxy); }
                public static java.io.InputStream openStream(URL url) throws IOException { return url.openStream(); }
                public static Object getContent(URL url) throws IOException { return url.getContent(); }
                public static Object getContent(URL url, Class<?>[] types) throws IOException { return url.getContent(types); }
            }
            """.trimIndent(),
        )
        root.write("$internal/HopiInstrumented.java", "package dev.koga.hopi.android.internal;\n@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)\npublic @interface HopiInstrumented {}\n")
        root.write("$internal/NetworkTool.java", NETWORK_TOOL_WITH_KTOR)
        root.write("hopi-network/src/main/java/dev/koga/hopi/network/internal/ktor/KtorHooks.java", KTOR_HOOKS)
        // perf's runtime, which nonet names: its tool implements core's interface.
        root.write("hopi-perf/build.gradle.kts", androidModule("com.android.library", "dev.koga.hopi.perf", hopi = false, dependencies = "api(project(\":hopi-core\"))"))
        root.write("hopi-perf/src/main/java/dev/koga/hopi/perf/internal/PerfEntry.java", PERF_ENTRY)
        return root
    }

    private fun androidModule(plugin: String, namespace: String, hopi: Boolean, dependencies: String = "", extra: String = ""): String =
        """
        plugins {
            id("$plugin")
            ${if (hopi) "id(\"io.github.felipekoga.hopi\")" else ""}
        }
        android {
            namespace = "$namespace"
            compileSdk = $compileSdk
            ${buildToolsVersion?.let { "buildToolsVersion = \"$it\"" }.orEmpty()}
            defaultConfig { minSdk = 24 }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            lint { checkReleaseBuilds = false }
        ${extra.prependIndent("    ").trimStart()}
        }
        dependencies { $dependencies }
        """.trimIndent()

    /** The fixture build's machine-specific files: its SDK and a small daemon that stops soon after. */
    private fun writeGradleFiles(root: File) {
        root.mkdirs()
        root.write("local.properties", "sdk.dir=${System.getProperty("hopi.sdkDir")}\n")
        root.write(
            "gradle.properties",
            """
            org.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m
            org.gradle.daemon.idletimeout=60000
            android.useAndroidX=true
            """.trimIndent() + fixtureProperties.joinToString("") { "\n$it" } + "\n",
        )
    }

    /** `property = value` in a fixture's build script, or `property.set(value)` before Gradle 8.2. */
    private fun assign(property: String, value: String): String = if (lazyAssignment) "$property = $value" else "$property.set($value)"

    private fun File.write(path: String, text: String) {
        resolve(path).apply { parentFile.mkdirs() }.writeText(text)
    }

    private companion object {
        val DAEMON_LOG = Regex("daemon-(\\d+)\\.out\\.log")
        const val DAEMON_MAIN = "org.gradle.launcher.daemon.bootstrap.GradleDaemon"

        fun File.createdMillis(): Long = Files.readAttributes(toPath(), BasicFileAttributes::class.java).creationTime().toMillis()

        /** A JVM running Gradle's daemon entry point; false when the arguments cannot be read. */
        fun ProcessHandle.isGradleDaemon(): Boolean = info().arguments().map { DAEMON_MAIN in it }.orElse(false)
        const val PROVIDER = "dev.koga.hopi.android.internal.HopiInitProvider"

        /** The KMP fixture's module: the plugin, its block, a named release check and the report. */
        val KMP_MODULE = """
            import org.gradle.api.artifacts.component.ProjectComponentIdentifier
            import org.gradle.api.artifacts.result.ResolvedComponentResult
            import org.gradle.api.artifacts.result.ResolvedDependencyResult
            import org.jetbrains.kotlin.gradle.plugin.mpp.Framework
            import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

            plugins {
                kotlin("multiplatform")
                id("io.github.felipekoga.hopi")
            }

            kotlin {
                val simulator = iosSimulatorArm64()
                if (!providers.gradleProperty("singleIos").isPresent) iosArm64()
                simulator.binaries.framework {
                    baseName = "Shared"
                    if (providers.gradleProperty("exportApi").isPresent) export(project(":hopi-api"))
                }
                sourceSets.getByName("iosSimulatorArm64Main").dependencies {
                    providers.gradleProperty("includeModule").orNull?.let { implementation(project(":" + it)) }
                    if (providers.gradleProperty("localKlib").isPresent) implementation(files("vendor.klib"))
                }
            }

            hopi {
                agentBridge.set(true)
                persistRules.set(false)
                maxBodyBytes.set(1024L)
                redactHeaders("X-Api-Key")
            }

            // The runtimes, declared as an Android app declares them; the plugin applies them to
            // Debug frameworks only (a list it reads, never resolved here).
            dependencies {
                debugImplementation("io.github.felipekoga.hopi:hopi-network:0.0.0")
                debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.0.0")
                debugImplementation("io.github.felipekoga.hopi:hopi-a11y:0.0.0")
            }

            // Keeping the old exception in a consumer must never disable the guard.
            extra["hopiIosReleaseGuardExemptLink"] = "linkReleaseFrameworkIosSimulatorArm64"
            tasks.register("verifyIosReleaseExcludesCapture") { dependsOn("hopiReleaseGuardLinkReleaseFrameworkIosSimulatorArm64") }

            /** Prints the Hopi projects each configuration resolves to, then [facts]. */
            abstract class HopiReport : DefaultTask() {
                @get:Input abstract val keys: ListProperty<String>
                @get:Internal abstract val graphs: ListProperty<ResolvedComponentResult>
                @get:Input abstract val facts: ListProperty<String>

                @TaskAction
                fun report() {
                    for ((key, root) in keys.get().zip(graphs.get())) {
                        val found = sortedSetOf<String>()
                        val seen = mutableSetOf(root.id)
                        val queue = ArrayDeque(listOf(root))
                        while (queue.isNotEmpty()) {
                            for (dependency in queue.removeFirst().dependencies) {
                                if (dependency !is ResolvedDependencyResult || !seen.add(dependency.selected.id)) continue
                                (dependency.selected.id as? ProjectComponentIdentifier)?.let { found += it.projectPath }
                                queue += dependency.selected
                            }
                        }
                        println("hopi-report ${'$'}key: ${'$'}{found.joinToString(",")}")
                    }
                    facts.get().forEach { println("hopi-report ${'$'}it") }
                }
            }

            tasks.register<HopiReport>("hopiReport") {
                val target = kotlin.targets.withType<KotlinNativeTarget>().getByName("iosSimulatorArm64")
                val compile = configurations.getByName(target.compilations.getByName("main").compileDependencyConfigurationName)
                keys.add("compile")
                graphs.add(compile.incoming.resolutionResult.rootComponent)
                for (framework in target.binaries.withType<Framework>()) {
                    keys.add("export ${'$'}{framework.name}")
                    graphs.add(configurations.getByName(framework.exportConfigurationName).incoming.resolutionResult.rootComponent)
                    val guards = tasks.getByName(framework.linkTaskName).dependsOn
                        .mapNotNull { (it as? TaskProvider<*>)?.name ?: (it as? Task)?.name }
                        .filter { it.startsWith("hopi") }
                    facts.add("link ${'$'}{framework.name}: ${'$'}{guards.joinToString(",")}")
                }
                val common = configurations.getByName(kotlin.sourceSets.getByName("commonMain").apiConfigurationName)
                facts.add("commonMain API: ${'$'}{common.dependencies.any { it.name == "hopi-api" }}")
                val generated = target.compilations.getByName("main").allKotlinSourceSets.filter { source ->
                    source.kotlin.srcDirs.any { it.invariantSeparatorsPath.endsWith("build/generated/hopi/iosMain/kotlin") }
                }
                facts.add("generated source sets: ${'$'}{generated.size}")
                facts.add("setup source: ${'$'}{generated.singleOrNull()?.name}")
            }
        """.trimIndent() + "\n"
        const val GENERATED_CLASS = "dev/koga/hopi/android/generated/HopiGeneratedConfig"
        const val CONFIG_VALUES_CLASS = "dev/koga/hopi/android/internal/HopiConfigValues"
        const val NETWORK_TOOL_CLASS = "dev/koga/hopi/android/internal/NetworkTool"
        const val KTOR_HOOKS_CLASS = "dev/koga/hopi/network/internal/ktor/KtorHooks"
        const val PERF_ENTRY_CLASS = "dev/koga/hopi/perf/internal/PerfEntry"
        const val MANIFEST = "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n    <application />\n</manifest>\n"

        /** Core's base class of the generated configuration, with its constructor: the global settings, then the tool list. */
        val CONFIG_VALUES = """
            package dev.koga.hopi.android.internal;
            public abstract class HopiConfigValues {
                protected HopiConfigValues(int maxEntries, long maxTotalBytes, long maxBodyBytes, boolean summaryLog, boolean agentBridge, boolean persistRules,
                        boolean redactionDisabled, String[] redactHeaders, String[] redactQueryParameters, dev.koga.hopi.core.start.HopiTool... tools) {}
            }
        """.trimIndent()

        /** Core's tool interface, the element type of the tool list. */
        val TOOL = """
            package dev.koga.hopi.core.start;
            public interface HopiTool {}
        """.trimIndent()

        /** hopi-network's Android network tool, with the constructor the generated configuration calls. */
        val NETWORK_TOOL = """
            package dev.koga.hopi.android.internal;
            public final class NetworkTool implements dev.koga.hopi.core.start.HopiTool {
                public NetworkTool(boolean okhttp, boolean urlConnection, boolean rules) {}
            }
        """.trimIndent()

        /**
         * [NETWORK_TOOL] that also registers the Ktor recorder's forwarder as the real tool does, a
         * direct reference inside a `LinkageError` catch, kept live by a field of the tool (which the
         * consumer rules keep whole), so R8 meets the forwarder's missing classes.
         */
        val NETWORK_TOOL_WITH_KTOR = """
            package dev.koga.hopi.android.internal;
            public final class NetworkTool implements dev.koga.hopi.core.start.HopiTool {
                static Object ktorHooks;

                public NetworkTool(boolean okhttp, boolean urlConnection, boolean rules) {
                    try {
                        ktorHooks = new dev.koga.hopi.network.internal.ktor.KtorHooks();
                    } catch (LinkageError e) {
                        ktorHooks = null;
                    }
                }
            }
        """.trimIndent()

        /**
         * The recorder's forwarder: it implements hopi-ktor's hooks interface and names Ktor's and
         * kotlinx-io's classes in its constructor's statements, which R8 keeps (a missing class's
         * constructor cannot be shown free of side effects), not only in a signature it may drop.
         */
        val KTOR_HOOKS = """
            package dev.koga.hopi.network.internal.ktor;
            public final class KtorHooks implements dev.koga.hopi.ktor.HopiKtorHooks {
                private final Object buffer;
                private final Object builder;

                public KtorHooks() {
                    buffer = new kotlinx.io.Buffer();
                    builder = new io.ktor.client.plugins.api.ClientPluginBuilder();
                }

                @Override
                public void install(io.ktor.client.plugins.api.ClientPluginBuilder plugin) {}
            }
        """.trimIndent()

        /** hopi-perf's tool, with the constructor the generated configuration calls under `perf { enabled = true }`. */
        val PERF_ENTRY = """
            package dev.koga.hopi.perf.internal;
            public final class PerfEntry implements dev.koga.hopi.core.start.HopiTool {
                public PerfEntry(int autoStart, long hangThresholdMs, boolean hangHeartbeat, boolean remoteControl) {}
            }
        """.trimIndent()
        const val REAL_CALL = "okhttp3/internal/connection/RealCall"
        const val OKHTTP_ANDROID_CLASS = "okhttp3/internal/platform/android/AndroidLog"
        val OKHTTP_HOOK = MethodRef(HookDescriptors.OKHTTP_HOOKS, HookDescriptors.INTERCEPTORS, HookDescriptors.OKHTTP_HOOK_DESCRIPTOR)
        val INTERCEPTORS = MethodRef(HookDescriptors.OKHTTP_CLIENT, HookDescriptors.INTERCEPTORS, HookDescriptors.INTERCEPTORS_DESCRIPTOR)
        val URL_HOOK = MethodRef(HookDescriptors.URL_HOOKS, "openConnection", "(Ljava/net/URL;)Ljava/net/URLConnection;")
        val OPEN_CONNECTION = MethodRef(HookDescriptors.URL, "openConnection", "()Ljava/net/URLConnection;")
    }
}
