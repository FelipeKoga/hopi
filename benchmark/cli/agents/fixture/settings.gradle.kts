pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "traffic"
include("plain", "capture")

dependencyResolutionManagement {
    val hopiRepo = providers.gradleProperty("hopiRepo").orNull
        ?: error("Pass -PhopiRepo=<unpacked Hopi Maven repository>")
    repositories {
        exclusiveContent {
            forRepository { maven(file(hopiRepo)) }
            filter { includeGroup("io.github.felipekoga.hopi") }
        }
        mavenCentral()
    }
}
