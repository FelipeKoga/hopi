plugins {
    alias(libs.plugins.android.application)
    id("io.github.felipekoga.hopi")
}

val observe = providers.gradleProperty("probe.observe").map(String::toBoolean).orElse(true)

android {
    namespace = "dev.example.analytics"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all { it.systemProperty("probe.observe", observe.get()) }
    defaultConfig {
        versionCode = 1
        versionName = "1.0"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
    }
}

hopi {
    analytics { firebase.set(observe) }
}

dependencies {
    implementation("com.google.firebase:firebase-analytics:23.0.0")
    debugImplementation(project(":hopi-analytics"))
    testDebugImplementation("junit:junit:4.13.2")
    testDebugImplementation("org.robolectric:robolectric:4.16.1")
}
