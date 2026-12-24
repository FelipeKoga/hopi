# Hopi

Hopi is a network inspector for debug builds of Android, iOS (Kotlin Multiplatform), and JVM apps.
Use the macOS viewer or CLI to inspect HTTP headers, bodies, and timings or to mock responses.

## Setup

Check the [requirements](docs/GUIDE.md#requirements) and [install Hopi 0.3.0 from source](docs/GUIDE.md#from-source) using Maven Local.

### Android and iOS

Edit `build.gradle.kts` in the module for each platform you target.

| Platform | Module | HTTP clients |
| --- | --- | --- |
| Android | Application | OkHttp, `HttpURLConnection` |
| iOS | Shared KMP module that builds the framework | `URLSession` |

```kotlin
plugins {
    id("io.github.felipekoga.hopi") version "0.3.0"
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.3.0")
}
```

On Android, Hopi starts automatically. On iOS, import your shared framework and start Hopi
before creating any `URLSession` instances.

```swift
#if DEBUG
Hopi.shared.start()
#endif
```

Keep the plugin applied. It [blocks release builds](docs/GUIDE.md#what-reaches-a-release-build) that resolve Hopi dependencies.

### JVM

Follow the [Ktor setup](docs/GUIDE.md#jvm-compose-desktop-the-ktor-plugins-requests). JVM builds have no automatic release check.

## Usage

Run the debug build and make an HTTP request.

### CLI

From the Hopi repository root, list the five most recent requests.
The CLI requires JDK 17+, plus `adb` for Android or Xcode for iOS.

```sh
./gradlew :hopi-cli:installDist
hopi-cli/build/install/hopi-cli/bin/hopi list --brief --limit 5
```

Use `--app <id>` to select an app or `--bridge-file <path>` for JVM apps.

### macOS viewer

[Build the viewer](hopi-mac/README.md#build) on macOS 26+, select your app, and open **Requests**.

![Request list with response headers and a JSON body](docs/images/viewer.png)

Hopi saves [rules and mock bodies](docs/GUIDE.md#rules-across-restarts) in plain text by default.
Uncheck **Rules → Keep After Restart** to stop saving changes. The existing file stays on disk.

[Guide](docs/GUIDE.md) · [Upgrading from 0.2.0](docs/GUIDE.md#upgrading-from-020) · [CLI](docs/GUIDE.md#log-stream-and-cli-for-ai-agents) · [Agent skill](skills/hopi/SKILL.md) · [Performance](docs/GUIDE.md#performance-monitors-frames-hangs-cpu-memory) · [Apache 2.0](LICENSE)
