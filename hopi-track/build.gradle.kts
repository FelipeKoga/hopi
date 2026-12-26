import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

description = "Empty HopiAnalytics.track methods for shared Kotlin code. No capture or runtime dependencies."
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    explicitApi()
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation { enabled.set(true) }

    // Android uses the same JAR. Publishing an empty AAR also adds a generated R class to apps.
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
