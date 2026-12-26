plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation(project(":"))
    implementation("io.github.felipekoga.hopi:hopi-start:0.4.0")
    implementation("io.github.felipekoga.hopi:hopi-ktor:0.4.0")
}

application {
    mainClass.set("CaptureKt")
}
