plugins {
    alias(libs.plugins.android.application)
    id("io.github.felipekoga.hopi")
}

android {
    namespace = "dev.example.dispatch"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        versionCode = 1
        versionName = "1.0"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
    }
}

androidComponents.onVariants { variant ->
    val folder = if (variant.buildType == "debug") "inspected" else "regular"
    variant.sources.kotlin?.addStaticSourceDirectory("../shared/src/$folder/kotlin")
}

dependencies {
    implementation(project(":compat:dispatcher:shared"))
    debugImplementation(project(":hopi-api"))
    debugImplementation(project(":hopi-analytics"))
}

hopi {
    redactQueryParameters("internalId")
    redactHeaders("clientRef")
    analytics { enabled.set(providers.gradleProperty("probe.analytics").map(String::toBoolean).orElse(true)) }
}
