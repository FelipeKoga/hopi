import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

description = "The analytics debugger's runtime: the queue, the store and the log line behind hopi-api's HopiAnalytics."
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

// The analytics debugger (docs/design/analytics-debugger.md): the app's track calls, redacted and
// shown in the realtime log, the bridge (`hopi events`) and the macOS viewer. The model, the store,
// the queue, the redaction and the JSON live in hopi-core; the consumer API (HopiAnalytics) in
// hopi-api; this module holds the caller's bounded copy, the runtime that `track` calls, and the
// tool the start sequence lists. An Android app declares it as debugImplementation and turns it on
// with `hopi { analytics { enabled = true } }`; hopi-start brings it to Debug iOS frameworks and to
// JVM apps.
kotlin {
    explicitApi()

    // Everything here is in dev.koga.hopi.analytics.internal, so the dumps stay empty.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled.set(true)
        filters {
            excluded {
                byNames.add("dev.koga.hopi.analytics.internal.**")
            }
        }
    }

    compilerOptions {
        optIn.add("dev.koga.hopi.api.HopiInternalApi")
        optIn.add("kotlin.concurrent.atomics.ExperimentalAtomicApi")
    }

    android {
        namespace = "dev.koga.hopi.analytics"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        // An app needs compileSdk 34, not this module's: see hopi-perf for the reason.
        aarMetadata { minCompileSdk = libs.versions.android.minCompileSdk.get().toInt() }
        // Keeps AnalyticsEntry, the tool the generated configuration names, in a minified debuggable build.
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.file("consumer-rules.pro")
        }
        withHostTest {
            // android.* are stubs on the host.
            isReturnDefaultValues = true
        }
    }
    // JDK 17 bytecode whatever JDK builds it (the floor, README "Requirements").
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        // The Firebase Analytics observer, compiled per target and embedded in the cinterop klib, so
        // consumers need no extra linker setup. It names no Firebase symbol and does nothing until
        // installFirebaseAnalyticsObserver runs. The fixtures are the test compilation's only.
        val objc = "src/nativeInterop/objc"
        listOf(
            Triple("main", "firebase", "$objc/hopi_firebase.m"),
            Triple("test", "firebaseFixtures", "$objc/test/hopi_firebase_fixtures.m"),
        ).forEach { (compilation, name, source) ->
            val archive = objcArchive(target.name, name, source)
            val interop = target.compilations.getByName(compilation).cinterops.create(name) {
                definitionFile.set(project.file("src/nativeInterop/cinterop/$name.def"))
                includeDirs(project.file(source).parentFile)
                extraOpts("-libraryPath", layout.buildDirectory.dir("$name/${target.name}").get().asFile.absolutePath)
            }
            tasks.named(interop.interopProcessingTaskName) { dependsOn(archive) }
        }
    }

    sourceSets {
        commonMain.dependencies {
            // The model, the store, the queue and the log line; none of its types are in this module's API.
            implementation(project(":hopi-core"))
            // HopiAnalytics' runtime interface and HopiRuntimes' slot.
            implementation(project(":hopi-api"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        androidMain.dependencies {
            // An app names this runtime itself (debugImplementation): core comes with it, on the
            // compile classpath the plugin's generated configuration needs.
            api(project(":hopi-core"))
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

// Include both the ABI check and the Android hook's signature and behavior in CI.
tasks.named("check") { dependsOn("checkLegacyAbi", "testAndroidHostTest") }

// Reuse the simulator selected for the rest of the suite.
providers.gradleProperty("hopi.simulator").orNull?.let { udid ->
    tasks.withType<KotlinNativeSimulatorTest>().configureEach {
        device.set(udid)
        standalone.set(false)
    }
}

/** Compiles [sourcePath] and archives it as `build/<name>/<target>/lib<source>.a` for one iOS target; returns the archive task. */
fun objcArchive(targetName: String, name: String, sourcePath: String): TaskProvider<Exec> {
    val suffix = name.replaceFirstChar(Char::uppercase) + targetName.replaceFirstChar(Char::uppercase)
    val simulator = targetName == "iosSimulatorArm64"
    val source = layout.projectDirectory.file(sourcePath)
    val header = layout.projectDirectory.file(sourcePath.removeSuffix(".m") + ".h")
    val library = source.asFile.nameWithoutExtension
    val outDir = layout.buildDirectory.dir("$name/$targetName")
    val objectFile = outDir.map { it.file("$library.o") }
    // Kotlin/Native's minimum iOS, as hopi-network's URLSession library (checkUrlSessionMinIos).
    val minIos = "12.0"
    val compile = tasks.register<Exec>("compile$suffix") {
        description = "Compiles $library for $targetName."
        inputs.files(source, header).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.property("minIos", minIos)
        outputs.file(objectFile)
        val target = "arm64-apple-ios$minIos" + if (simulator) "-simulator" else ""
        val objectPath = objectFile.get().asFile
        doFirst { objectPath.parentFile.mkdirs() }
        commandLine(
            "xcrun", "--sdk", if (simulator) "iphonesimulator" else "iphoneos", "clang", "-c", "-x", "objective-c",
            "-fobjc-arc", "-fmodules", "-O2", "-Wall", "-Wextra", "-Werror", "-target", target,
            "-o", objectPath.absolutePath, source.asFile.absolutePath,
        )
    }
    val archiveFile = outDir.map { it.file("lib$library.a") }
    return tasks.register<Exec>("archive$suffix") {
        description = "Archives $library for $targetName."
        dependsOn(compile)
        inputs.file(objectFile).withPathSensitivity(PathSensitivity.NONE)
        outputs.file(archiveFile)
        commandLine("xcrun", "libtool", "-static", "-o", archiveFile.get().asFile.absolutePath, objectFile.get().asFile.absolutePath)
    }
}
