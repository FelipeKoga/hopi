import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    id("io.github.felipekoga.hopi")
}

kotlin {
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
    redactQueryParameters("internalId")
    analytics {
        if (providers.gradleProperty("probe.swift").orNull == "true") {
            observeSwift("../iosApp/NativeCheckout.swift", "CheckoutKit", "NativeCheckout.dispatch", "value", "currency", "token", "internalId")
        } else {
            observe(providers.gradleProperty("probe.target").getOrElse("dev.example.flow.Checkout.dispatch"), "value", "currency", "token", "internalId")
        }
        if (providers.gradleProperty("probe.observe").orNull == "false") enabled.set(false)
    }
}
