import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    id("io.github.felipekoga.hopi")
}

kotlin {
    sourceSets.commonMain.dependencies {
        implementation(project(":hopi-track"))
    }
    android {
        namespace = "dev.example.flow"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "CheckoutKit"
            isStatic = true
            freeCompilerArgs += "-Xpartial-linkage-loglevel=ERROR"
        }
    }
}

dependencies {
    debugImplementation(project(":hopi-analytics"))
}

hopi {
    redactQueryParameters("internalId", "email")
    redactHeaders("clientRef")
    analytics { enabled.set(providers.gradleProperty("probe.analytics").map(String::toBoolean).orElse(true)) }
}

val inspected = hopi.iosRuntime.get()
kotlin {
    sourceSets {
        iosMain {
            kotlin.srcDir(if (inspected) "src/iosInspected/kotlin" else "src/regular/kotlin")
        }
    }
}
