plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation(project(":"))
    implementation("io.ktor:ktor-client-logging:3.3.3")
}

application {
    mainClass.set("PlainKt")
}
