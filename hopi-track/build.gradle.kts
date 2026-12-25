import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

description = "Empty HopiAnalytics.track methods for shared Kotlin code. No capture or runtime dependencies."
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    explicitApi()
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation { enabled.set(true) }

    android {
        namespace = "dev.koga.hopi.track"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            // The two empty methods should compile to RETURN, even before shrinking.
            freeCompilerArgs.add("-Xno-param-assertions")
        }
        aarMetadata { minCompileSdk = libs.versions.android.minCompileSdk.get().toInt() }
        withHostTest {}
    }
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xno-param-assertions")
        }
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonTest.dependencies { implementation(libs.kotlin.test) }
    }
}

tasks.named("check") { dependsOn("checkLegacyAbi") }
