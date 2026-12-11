import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

description = "The accessibility audit (Android 14+): checks and the platform accessibility tree, over Hopi's bridge."
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

// The accessibility audit (docs/design/accessibility-audit.md): on request only, no consumer API.
// Android only. The bridge commands and the hook live in hopi-core; this module holds the walk, the
// checks and the tool the Gradle plugin lists when an app declares it with debugImplementation.
kotlin {
    explicitApi()

    compilerOptions {
        optIn.add("dev.koga.hopi.api.HopiInternalApi")
        optIn.add("kotlinx.cinterop.ExperimentalForeignApi")
        optIn.add("kotlinx.cinterop.BetaInteropApi")
    }

    android {
        namespace = "dev.koga.hopi.a11y"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        aarMetadata { minCompileSdk = libs.versions.android.minCompileSdk.get().toInt() }
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.file("consumer-rules.pro")
        }
        withHostTest {
            isReturnDefaultValues = true
        }
    }

    // The checks and the walk are shared (commonMain); Android reads the platform tree, iOS UIAccessibility.
    listOf(iosArm64(), iosSimulatorArm64())

    sourceSets {
        commonMain.dependencies {
            // An app names this runtime itself (debugImplementation): core comes with it.
            api(project(":hopi-core"))
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

// There is no ABI guard on this module: KGP's ABI validation writes no dump for an Android-only
// multiplatform library, so it would check nothing. Keep every declaration in the internal package;
// a public one is not caught by any task.

// The Android host tests are not part of `check` by themselves. CI and the full local check run
// `check`, so this is what runs them.
tasks.named("check") { dependsOn("testAndroidHostTest") }
