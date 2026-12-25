package dev.koga.hopi.gradle

import dev.koga.hopi.instrument.DexReader
import dev.koga.hopi.instrument.DexReader.MethodRef
import dev.koga.hopi.instrument.HookDescriptors
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome

/**
 * `analytics { observe(...) }` in an app with a library module, built with AGP by Gradle TestKit: the
 * named method, and no other, calls Hopi's hook in the debug APK, and no debug APK or bundle is
 * packaged when it cannot be observed, in incremental builds too. `-Ptarget` and `-Pexclude` set the
 * block. `hopi-core` and `hopi-analytics` are stand-ins with the runtimes' class names.
 */
class HopiDispatchFunctionalTest {
    private val testKit = File(System.getProperty("hopi.testKitDir"))
    private val project = File(System.getProperty("hopi.fixturesDir")).resolve("dispatch")
    private val library = project.resolve("lib/src/main/java/com/example/lib/LibraryTracker.java")
    private val app = project.resolve("app/src/main/java/com/example/app/AppTracker.java")

    @Test
    fun theNamedMethodIsObservedInDebugOrTheDebugBuildFails() {
        writeFixture()
        val target = "-Ptarget=com.example.lib.LibraryTracker.dispatch"

        val first = runner(":app:assembleDebug", ":app:assembleRelease", target).build()
        assertEquals(TaskOutcome.SUCCESS, first.task(VERIFY)?.outcome)
        assertNull(first.task(":app:verifyReleaseHopiDispatch"))
        assertNull(first.task(":app:transformReleaseClassesWithAsm"))
        assertEquals(setOf("com/example/lib/LibraryTracker"), dex("debug").callersOf(CAPTURE))
        assertEquals(emptyList(), dex("release").referencedTypes.filter { it.startsWith("dev/koga/hopi/") })
        assertTrue(dex("release").referencedMethods.none { it.name == HookDescriptors.DISPATCH_BRIDGE })

        val again = runner(":app:assembleDebug", ":app:assembleRelease", target).build()
        assertTrue("Reusing configuration cache." in again.output, again.output)
        assertEquals(TaskOutcome.UP_TO_DATE, again.task(VERIFY)?.outcome)

        // Incremental: the library's method is renamed, then restored.
        val source = library.readText()
        library.writeText(source.replace("void dispatch(", "void send("))
        assertRefused(runner(":app:assembleDebug", target).buildAndFail(), "declares no dispatch(String, java.util.Map)")
        library.writeText(source)
        assertNotNull(runner(":app:assembleDebug", target).build().task(VERIFY))
        assertEquals(setOf("com/example/lib/LibraryTracker"), dex("debug").callersOf(CAPTURE))

        // Another target, in the app itself: the library's class loses the call.
        val own = "-Ptarget=com.example.app.AppTracker.dispatch"
        runner(":app:assembleDebug", own).build()
        assertEquals(setOf("com/example/app/AppTracker"), dex("debug").callersOf(CAPTURE))
        val ownSource = app.readText()
        app.delete()
        assertRefused(runner(":app:assembleDebug", own).buildAndFail(), "found no class com.example.app.AppTracker")
        app.writeText(ownSource)

        assertRefused(runner(":app:bundleDebug", "-Ptarget=com.example.app.Missing.dispatch").buildAndFail(), "found no class com.example.app.Missing")
        assertRefused(runner(":app:assembleDebug", "-Ptarget=com.example.app.AppTracker.fixed").buildAndFail(), "is static")
        assertRefused(runner(":app:assembleDebug", target, "-Pexclude=com.example.lib.**").buildAndFail(), "was not instrumented")

        // javac's bridge to dispatch(String, HashMap), which the app's calls do not pass through.
        assertRefused(runner(":app:assembleDebug", "-Ptarget=com.example.app.HashTracker.dispatch").buildAndFail(), "as a bridge or synthetic method")

        // A runtime of another version, whose capture takes no fields.
        val hook = project.resolve(HOOK)
        val hookSource = hook.readText()
        hook.writeText(hookSource.replace(", String fields", ""))
        assertRefused(runner(":app:assembleDebug", target).buildAndFail(), "has no public capture(String, java.util.Map, String)")
        hook.writeText(hookSource)

        // AGP's own duplicate check is not in the way of the task alone.
        val copy = project.resolve("app/src/main/java/com/example/lib/LibraryTracker.java")
        copy.apply { parentFile.mkdirs() }.writeText(source)
        assertRefused(runner(VERIFY, target).buildAndFail(), "found 2 classes named com.example.lib.LibraryTracker")
        copy.delete()

        // Without observe the plugin adds neither the task nor the instrumentation.
        val off = runner(":app:assembleDebug").build()
        assertNull(off.task(VERIFY))
        assertNull(off.task(":app:transformDebugClassesWithAsm"))
        assertEquals(emptySet(), dex("debug").callersOf(CAPTURE))
    }

    private fun assertRefused(result: BuildResult, reason: String) {
        assertEquals(TaskOutcome.FAILED, result.task(VERIFY)?.outcome, result.output)
        assertTrue(reason in result.output, result.output)
        for (packaging in listOf(":app:packageDebug", ":app:packageDebugBundle")) assertNull(result.task(packaging), packaging)
    }

    private fun dex(buildType: String): DexReader =
        DexReader.ofApk(project.resolve("app/build/outputs/apk/$buildType").walkTopDown().single { it.extension == "apk" })

    private fun runner(vararg arguments: String): GradleRunner = GradleRunner.create()
        .withProjectDir(project)
        .withTestKitDir(testKit)
        .let { runner -> System.getProperty("hopi.gradleVersion")?.let(runner::withGradleVersion) ?: runner }
        .withArguments(*arguments, "--configuration-cache", "--stacktrace")
        .withEnvironment(System.getenv() + ("GRADLE_RO_DEP_CACHE" to File(System.getProperty("user.home"), ".gradle/caches").path))
        .forwardOutput()

    private fun writeFixture() {
        project.deleteRecursively()
        val agp = System.getProperty("hopi.agpVersion")
        write("local.properties", "sdk.dir=${System.getProperty("hopi.sdkDir")}\n")
        write(
            "gradle.properties",
            // The daemon ends soon after the last build.
            "org.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m\norg.gradle.daemon.idletimeout=10000\nandroid.useAndroidX=true\n" +
                System.getProperty("hopi.fixtureProperties")?.split('|').orEmpty().joinToString("") { "$it\n" },
        )
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    maven { url = uri("${System.getProperty("hopi.functionalRepo").replace("\\", "/")}") }
                    google()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement { repositories { google(); mavenCentral() } }
            include(":app", ":lib", ":hopi-core", ":hopi-analytics")
            """,
        )
        write(
            "build.gradle.kts",
            """
            plugins {
                id("com.android.application") version "$agp" apply false
                id("com.android.library") version "$agp" apply false
                id("io.github.felipekoga.hopi") version "${System.getProperty("hopi.version")}" apply false
            }
            """,
        )
        module(
            "app", "com.android.application", "com.example.app",
            dependencies = "implementation(project(\":lib\")); debugImplementation(project(\":hopi-analytics\"))",
            extra = """
                hopi {
                    providers.gradleProperty("target").orNull?.let { target -> analytics { observe(target, "value", "currency") } }
                    providers.gradleProperty("exclude").orNull?.let { pattern -> network { excludeClasses(pattern) } }
                }
            """,
        )
        write("app/src/main/AndroidManifest.xml", "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"><application /></manifest>\n")
        module("lib", "com.android.library", "com.example.lib")
        module("hopi-core", "com.android.library", "dev.koga.hopi.core")
        module("hopi-analytics", "com.android.library", "dev.koga.hopi.analytics", dependencies = "api(project(\":hopi-core\"))")
        library.apply { parentFile.mkdirs() }.writeText(tracker("com.example.lib", "LibraryTracker"))
        app.apply { parentFile.mkdirs() }.writeText(tracker("com.example.app", "AppTracker"))
        write(
            "hopi-core/src/main/java/dev/koga/hopi/android/internal/HopiConfigValues.java",
            """
            package dev.koga.hopi.android.internal;
            public abstract class HopiConfigValues {
                protected HopiConfigValues(int maxEntries, long maxTotalBytes, long maxBodyBytes, boolean summaryLog, boolean agentBridge, boolean persistRules,
                        boolean redactionDisabled, String[] redactHeaders, String[] redactQueryParameters, dev.koga.hopi.core.start.HopiTool... tools) {}
            }
            """,
        )
        write("hopi-core/src/main/java/dev/koga/hopi/core/start/HopiTool.java", "package dev.koga.hopi.core.start;\npublic interface HopiTool {}\n")
        write(
            "hopi-analytics/src/main/java/dev/koga/hopi/analytics/internal/AnalyticsEntry.java",
            "package dev.koga.hopi.analytics.internal;\npublic final class AnalyticsEntry implements dev.koga.hopi.core.start.HopiTool {}\n",
        )
        write(
            "app/src/main/java/com/example/app/HashTracker.java",
            """
            package com.example.app;
            import java.util.HashMap;
            import java.util.Map;
            public final class HashTracker implements Generic<HashMap<String, Object>> {
                @Override public void dispatch(String name, HashMap<String, Object> params) {}
            }
            interface Generic<M extends Map<String, Object>> { void dispatch(String name, M params); }
            """,
        )
        write(
            HOOK,
            """
            package dev.koga.hopi.analytics;
            public final class HopiDispatch {
                public static final HopiDispatch INSTANCE = new HopiDispatch();
                public void capture(String name, java.util.Map<?, ?> params, String fields) {}
            }
            """,
        )
    }

    private fun tracker(packageName: String, name: String): String =
        """
        package $packageName;
        import java.util.Map;
        public final class $name {
            public void dispatch(String name, Map<String, Object> params) {}
            public void dispatch(String name) {}
            public static void fixed(String name, Map<String, Object> params) {}
        }
        """.trimIndent()

    private fun module(name: String, plugin: String, namespace: String, dependencies: String = "", extra: String = "") {
        val hopi = if (extra.isEmpty()) "" else "id(\"io.github.felipekoga.hopi\")"
        val buildTools = System.getProperty("hopi.buildToolsVersion")?.let { "buildToolsVersion = \"$it\"" }.orEmpty()
        write(
            "$name/build.gradle.kts",
            """
            plugins { id("$plugin"); $hopi }
            android {
                namespace = "$namespace"
                compileSdk = ${System.getProperty("hopi.compileSdk") ?: "36"}
                $buildTools
                defaultConfig { minSdk = 24 }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
                lint { checkReleaseBuilds = false }
            }
            dependencies { $dependencies }
            """.trimIndent() + "\n" + extra.trimIndent(),
        )
    }

    private fun write(path: String, text: String) {
        project.resolve(path).apply { parentFile.mkdirs() }.writeText(text.trimIndent())
    }

    private companion object {
        const val HOOK = "hopi-analytics/src/main/java/dev/koga/hopi/analytics/HopiDispatch.java"
        const val VERIFY = ":app:verifyDebugHopiDispatch"
        val CAPTURE = MethodRef(HookDescriptors.DISPATCH_HOOK, HookDescriptors.CAPTURE, HookDescriptors.CAPTURE_DESCRIPTOR)
    }
}
