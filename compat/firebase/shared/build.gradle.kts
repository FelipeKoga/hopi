plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("io.github.felipekoga.hopi")
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "ProbeShared"
            isStatic = true
        }
    }
}

hopi {
    analytics { firebase.set(providers.gradleProperty("probe.observe").map(String::toBoolean).orElse(true)) }
}

dependencies {
    debugImplementation(project(":hopi-analytics"))
}
