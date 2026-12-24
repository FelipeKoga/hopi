// Only Debug sees Hopi. The common client must compile unchanged for Release.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("io.github.felipekoga.hopi")
}

val ktor = providers.gradleProperty("ktor").getOrElse("3.5.2")

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.3.0")
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.3.0")
}

val useHopi = hopi.iosRuntime.get()

kotlin {
    jvm()
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            // A symbol in Hopi's klibs that this app's Ktor or stdlib cannot supply fails this link.
            // Without the flag Kotlin/Native links in a stub that throws IrLinkageError when it is
            // called, and reports the stub at a level Gradle does not print (2.4: SILENT, 2.2: INFO).
            freeCompilerArgs += "-Xpartial-linkage-loglevel=ERROR"
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("io.ktor:ktor-client-core:$ktor")
        }
        if (useHopi) {
            iosMain {
                kotlin.srcDir("src/iosDebug/kotlin")
                dependencies { implementation("io.github.felipekoga.hopi:hopi-ktor:0.3.0") }
            }
        }
    }
}
