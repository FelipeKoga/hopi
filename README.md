# Hopi

**See the HTTP requests behind a tap.** Inspect a response on macOS, mock a `500` to test retries,
or let your agent [fetch one error field](benchmark/cli/README.md) without reading the full log.

Android · iOS (Kotlin Multiplatform) · JVM (Ktor) · **Debug builds only**

![Hopi showing a request and its JSON response side by side](docs/images/viewer.png)

## Setup

In `settings.gradle.kts`, add `mavenCentral()` to the [plugin and dependency repositories](docs/GUIDE.md#from-maven-central).
Add Hopi to `build.gradle.kts` in the **Android app module** or the **shared KMP module for iOS**.

```kotlin
plugins {
    id("io.github.felipekoga.hopi") version "0.3.0"
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.3.0")
}
```

- **Android** captures OkHttp and `HttpURLConnection` automatically.
- **iOS** captures URLSession traffic. Start Hopi at launch, before the first request.
- **JVM** uses the [Ktor client plugin](docs/GUIDE.md#jvm-compose-desktop-the-ktor-plugins-requests). Include `hopi-start` only in debug builds.

```swift
#if DEBUG
Hopi.shared.start()
#endif
```

[Upgrading from 0.2.0?](docs/design/production-isolation.md) Keep every Hopi dependency and call in Debug, including the API and Ktor plugin.

## Inspect your first request

Make a request. Open the [macOS viewer](https://github.com/FelipeKoga/hopi/releases/download/v0.3.0/Hopi-0.3.0.dmg) (macOS 26+, unsigned DMG, [build from source](hopi-mac/README.md#build)) or unpack the [CLI](https://github.com/FelipeKoga/hopi/releases/download/v0.3.0/hopi-cli.tar.gz) (JDK 17+). Use `adb` for Android and Xcode for iOS.

```sh
export PATH="$PWD/hopi-cli/bin:$PATH"
hopi list --brief --limit 5
hopi get 42 --headers-only  # Use an ID from the list
hopi get 42 --body response | jq -ec '.error'  # Only this JSON field reaches the agent
```

Install the [agent skill](skills/hopi/SKILL.md) with `npx skills add FelipeKoga/hopi`. Use test accounts. Hopi masks known credentials, but personal data may reach the model provider.

[Rules and mock bodies persist by default](docs/GUIDE.md#rules-across-restarts). Toggle **Keep After Restart** or use `hopi rules persist --off`. `--on` replaces saved rules with the current set, even if empty. Disable storage per build with `persistRules = false`.

[Logs and analytics](docs/GUIDE.md#session-timeline) · [Performance](docs/GUIDE.md#performance-monitors-frames-hangs-cpu-memory) · [Full guide](docs/GUIDE.md) · [Apache 2.0](LICENSE)
