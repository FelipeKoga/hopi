rootProject.name = "hopi"

pluginManagement {
    // The `io.github.felipekoga.hopi` Gradle plugin (docs/design/android-capture.md).
    includeBuild("gradle-plugin")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

// Also a regular included build: hopi-network's host tests use its rewriter (hopi-instrument).
includeBuild("gradle-plugin")

include(":hopi-api")
include(":hopi-track")
include(":hopi-core")
include(":hopi-ktor")
include(":hopi-network")
include(":hopi-perf")
include(":hopi-analytics")
include(":hopi-logs")
include(":hopi-a11y")
include(":hopi-start")
include(":hopi-connect")
include(":hopi-cli")
include(":sample:shared")
include(":sample:fakesdk")
include(":sample:androidApp")

// Only the opt-in integration test resolves the vendor SDK. No library depends on Firebase.
if (providers.gradleProperty("hopi.firebaseProbe").orNull == "true") {
    include(":compat:firebase:androidApp", ":compat:firebase:shared")
}

if (providers.gradleProperty("hopi.dispatchProbe").orNull == "true") {
    include(":compat:dispatcher:androidApp", ":compat:dispatcher:shared")
}
