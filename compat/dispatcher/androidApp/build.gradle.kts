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
    redactQueryParameters("internalId")
    analytics {
        observe(providers.gradleProperty("probe.target").getOrElse("dev.example.flow.Checkout.dispatch"), "value", "currency", "token", "internalId")
        if (providers.gradleProperty("probe.observe").orNull == "false") enabled.set(false)
    }
}
