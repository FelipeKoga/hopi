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

dependencies {
    implementation(project(":compat:dispatcher:shared"))
    debugImplementation(project(":hopi-analytics"))
}

hopi {
    redactQueryParameters("internalId", "email")
    redactHeaders("clientRef")
    analytics { enabled.set(providers.gradleProperty("probe.analytics").map(String::toBoolean).orElse(true)) }
}
