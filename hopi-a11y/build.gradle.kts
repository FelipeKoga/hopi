import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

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

    // The dump stays empty: everything public is in the internal package, for the generated configuration.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled.set(true)
        filters {
            excluded {
                byNames.add("dev.koga.hopi.a11y.internal.**")
            }
        }
    }

    compilerOptions {
        optIn.add("dev.koga.hopi.api.HopiInternalApi")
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

    sourceSets {
        androidMain.dependencies {
            // An app names this runtime itself (debugImplementation): core comes with it.
            api(project(":hopi-core"))
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

// Neither KGP's ABI check nor the Android host tests are part of `check` by themselves. CI and the
// full local check run `check`, so this is what runs them.
tasks.named("check") { dependsOn("checkLegacyAbi", "testAndroidHostTest") }
