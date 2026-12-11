import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

description = "The log viewer's runtime: reads the app's log lines and serves them through Hopi's bridge."
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

// The log viewer (docs/design/logs-viewer.md): the app's log lines, redacted, on the bridge
// (`hopi logs`) and in the macOS viewer. The model, the store, the queue, the redaction and the JSON
// live in hopi-core; the consumer API (HopiLogs) in hopi-api; this module holds the platforms'
// sources (logcat, the standard streams), the runtime `log` calls and the tool the start sequence
// lists. An Android app declares it as debugImplementation and turns it on with
// `hopi { logs { enabled = true } }`; hopi-start brings it to Debug iOS frameworks and to JVM apps.
kotlin {
    explicitApi()

    // Everything here is in dev.koga.hopi.logs.internal, so the dumps stay empty.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled.set(true)
        filters {
            excluded {
                byNames.add("dev.koga.hopi.logs.internal.**")
            }
        }
    }

    compilerOptions {
        optIn.add("dev.koga.hopi.api.HopiInternalApi")
        optIn.add("kotlin.concurrent.atomics.ExperimentalAtomicApi")
    }

    android {
        namespace = "dev.koga.hopi.logs"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        // An app needs compileSdk 34, not this module's: see hopi-perf for the reason.
        aarMetadata { minCompileSdk = libs.versions.android.minCompileSdk.get().toInt() }
        // Keeps LogsEntry, the tool the generated configuration names, in a minified debuggable build.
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
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            // The model, the store, the queue and the log line; none of its types are in this module's API.
            implementation(project(":hopi-core"))
            // HopiLogs' runtime interface and HopiRuntimes' slot.
            implementation(project(":hopi-api"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(project(":hopi-core"))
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

// KGP 2.2's ABI check (`./gradlew :hopi-logs:updateLegacyAbi`) is not part of `check` by itself.
tasks.named("check") { dependsOn("checkLegacyAbi") }
