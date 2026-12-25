# Add Hopi to an app

Follow these steps only when the user wants Hopi in their project. Use 0.4.0 for the plugin,
all libraries in the `io.github.felipekoga.hopi` group and the CLI. See the
[0.4.0 guide](https://github.com/FelipeKoga/hopi/blob/v0.4.0/docs/GUIDE.md).

Requirements: Kotlin 2.2.0 or newer (2.2.21 for iOS), Gradle 8.0 or newer, JDK 17, AGP 8.0 or
newer with `compileSdk` 34 or higher and `minSdk` 24 or higher.

## CLI

Use the CLI matching the app version (JDK 17+, adb for Android, Xcode for iOS). Check
`command -v hopi` first. Unpack the [CLI archive from GitHub Releases](https://github.com/FelipeKoga/hopi/releases/download/v0.4.0/hopi-cli.tar.gz)
into a private directory and add its `hopi-cli/bin` to your PATH. To build from source,
run `./gradlew :hopi-cli:installDist` in the v0.4.0 checkout and use
`hopi-cli/build/install/hopi-cli/bin/hopi`.
Check `hopi apps` with the debug app running. Exit 2 means no reachable app.

## 1. Repositories

In the app's `settings.gradle.kts`, add `mavenCentral()` for both plugins and dependencies.

```kotlin
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
```

If Maven Central cannot resolve Hopi 0.4.0, follow the
[Maven Local setup](https://github.com/FelipeKoga/hopi/blob/v0.4.0/docs/GUIDE.md#from-source).
Check out tag `v0.4.0` and run `./gradlew publishToMavenLocal` in the Hopi checkout.
Put `mavenLocal { content { includeGroup("io.github.felipekoga.hopi") } }` first in both
repository lists above. Building the iOS artifacts requires macOS and Xcode.

If the project uses a version catalog, add the entries there and follow its style.

```toml
[versions]
hopi = "0.4.0"
[libraries]
hopi-network = { module = "io.github.felipekoga.hopi:hopi-network", version.ref = "hopi" }
hopi-perf = { module = "io.github.felipekoga.hopi:hopi-perf", version.ref = "hopi" }
[plugins]
hopi = { id = "io.github.felipekoga.hopi", version.ref = "hopi" }
```

Declare the plugin in the same `plugins { }` scope as the Kotlin plugin and AGP (the root
`build.gradle.kts` with `apply false`, or the module).

## 2a. Android (application module)

Apply the plugin to the application module, never to a library (it instruments the libraries from
the app):

```kotlin
plugins {
    id("com.android.application")
    id("io.github.felipekoga.hopi") version "0.4.0"
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.4.0")   // capture and rules
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.4.0")      // optional: monitors
}
```

No code is needed. The plugin instruments every OkHttp client and `HttpURLConnection` (Retrofit,
SDKs and Ktor's OkHttp and Android engines included) in debuggable variants. A custom debuggable
build type needs its own `<buildType>Implementation` of the runtimes.

Use `debugImplementation` for all tools, including `hopi-api` and `hopi-ktor`. Put their imports
and calls in `src/debug`. Production variants must be non-debuggable. Only the optional
`hopi-track` noop may remain. Keep the plugin applied to run the guards.

## 2b. iOS (KMP shared module whose framework the app links)

The plugin adds the API, runtime and generated Kotlin entry only to enabled iOS
Debug builds. Keep the full API and runtimes out of `commonMain`. Avoid shared exports of Hopi types.
This example assumes the root `plugins` block declares Hopi 0.4.0 with `apply false`.

```kotlin
// shared/build.gradle.kts
plugins {
    kotlin("multiplatform")
    id("io.github.felipekoga.hopi")
}

// Top-level dependencies block, not inside kotlin { }.
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.4.0")
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.4.0")      // optional
}
```

For KMP, start Hopi once at the app's Kotlin entry point before the first request or event.
Select the startup file in Gradle using `hopi.iosRuntime`.

```kotlin
// shared/build.gradle.kts, after dependencies and hopi configuration
val inspected = hopi.iosRuntime.get()
kotlin {
    sourceSets {
        iosMain {
            kotlin.srcDir(if (inspected) "src/iosInspected/kotlin" else "src/regular/kotlin")
        }
    }
}
```

Keep the same Kotlin entry point in both directories. Only the inspected copy calls
`dev.koga.hopi.setup.Hopi.start()`. The existing iOS host needs no Swift changes. If the host
already calls `Hopi.shared.start()` in Swift, keep one startup path and gate it with the same
Debug condition as the framework. The plugin reads Xcode's `CONFIGURATION` from the existing
`embedAndSignAppleFrameworkForXcode` build phase. Build Release separately without
`-Phopi.enabled=true`. The network module captures URLSession, including Ktor's Darwin engine.

If the Objective-C header of the framework stops compiling after the change, look for a Kotlin
`const val` whose name is a C macro (for example `NAME_MAX`, `PATH_MAX`) and rename it. Hopi
exports more headers, which can expose a clash that was hidden before.

## 2c. JVM (Ktor)

The JVM app owns release isolation. In a Kotlin/JVM application with Ktor 3.3.3+, select
the runtime and its startup code together in `build.gradle.kts`.

```kotlin
val record = providers.gradleProperty("hopi.enabled").orNull.toBoolean()
dependencies {
    implementation("io.github.felipekoga.hopi:hopi-ktor:0.4.0")
    if (record) implementation("io.github.felipekoga.hopi:hopi-start:0.4.0")
}
kotlin {
    sourceSets["main"].kotlin.srcDir(if (record) "src/hopi/kotlin" else "src/nohopi/kotlin")
}
```

Use the app's package in both `StartHopi.kt` files. Under `src/hopi/kotlin` write
`fun startHopi() = dev.koga.hopi.start.Hopi.start()`. Under `src/nohopi/kotlin` write
`fun startHopi() {}`. Call `startHopi()` before creating any client. Import
`dev.koga.hopi.ktor.Hopi` and add `install(Hopi)` in each `HttpClient` block.

Run locally with `-Phopi.enabled=true`. For distribution, build with the flag off and check
the runtime classpath for Hopi artifacts. Only `hopi-ktor` and `hopi-api` should remain.
For desktop KMP, use [the JVM source set](https://github.com/FelipeKoga/hopi/blob/v0.4.0/docs/GUIDE.md#jvm-compose-desktop-the-ktor-plugins-requests).

## 3. Options

For the Android or KMP Gradle plugin, configure `hopi` in the module build file.

```kotlin
hopi {
    maxBodyBytes = 256L * 1024
    redactHeaders("X-Employee-Id")
    redactQueryParameters("email", "customer_id")
    persistRules.set(true)             // default, allows the app's on/off switch
    network {
        excludeClasses("com.vendor.pinned.**")
    }
    perf {
        hangThresholdMs = 250
    }
}
```

Use `network { rules.set(false) }` to disable rule application in the plugin.

For [shared KMP analytics](https://github.com/FelipeKoga/hopi/blob/v0.4.0/compat/dispatcher/README.md),
add `implementation("io.github.felipekoga.hopi:hopi-track:0.4.0")` in `commonMain.dependencies`.
In the Android app and shared framework modules add
`debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.4.0")` and set
`hopi { analytics { enabled.set(true) } }`. Call
`dev.koga.hopi.analytics.HopiAnalytics.track(name, params)` after consent in the existing service.
Pass only approved scalar values. Omit the map to capture just the name. Release uses empty
methods but Kotlin evaluates arguments. For zero Hopi classes keep all calls in Debug and omit
`hopi-track`. Never put `hopi-api` or a runtime in shared code.

For Firebase Analytics on Android and iOS, add `hopi-analytics` as a `debugImplementation`
in each target module and set `hopi { analytics { firebase.set(true) } }`. Keep the app's existing Firebase
`logEvent` calls. On iOS, start Hopi before the first event in Debug. Check
`hopi events --app <id> --provider firebase`. This captures arguments even when Firebase
collection is disabled. Avoid manually reporting the same events to Hopi.

For JVM, configure the debug version of `startHopi()` directly.

```kotlin
fun startHopi() = dev.koga.hopi.start.Hopi.start {
    redactHeaders("X-Employee-Id")
    redactQueryParameters("email", "customer_id")
    persistRules = true
}
```

On either platform, setting `persistRules` to false disables storage and the runtime switch
for that build. It leaves any previously saved file intact.

## 4. Verify

1. Build and install the debug variant, launch the app and make it send a request.
2. Use `hopi apps` and `hopi list --url /your-route --limit 1` to verify a known request.
   For a USB iPhone pass the device and bundle ID explicitly.
3. Build `bundleRelease` or the Release scheme. Check direct, transitive and local dependencies.
   Inspect the final Android package and R8 mapping or the linked iOS app and extensions for
   Hopi code. Only the two empty methods from `hopi-track` may remain. Keep both `hopi-api`
   and `hopi-ktor` out of mobile releases.
