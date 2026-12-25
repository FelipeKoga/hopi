# Hopi

Hopi lets you inspect HTTP traffic, analytics events, logs and performance in Android,
iOS (Kotlin Multiplatform) and JVM apps. Connect the macOS viewer or the CLI to a running debug build.

[0.4.0 release](https://github.com/FelipeKoga/hopi/releases/tag/v0.4.0) · [Setup](#setup) · [Guide](docs/GUIDE.md) · [Changelog](CHANGELOG.md)

## Features

| Feature | What you can do | CLI example |
| --- | --- | --- |
| [HTTP inspector](hopi-mac/README.md) | Compare requests and responses, copy requests as cURL, and export HAR or NDJSON. | `hopi list --brief` |
| [Network rules](docs/GUIDE.md#rules-mock-fail-delay-edit) | Mock responses, simulate timeouts, add delays, or edit requests. | `hopi rules ls` |
| [Performance](docs/GUIDE.md#performance-monitors-frames-hangs-cpu-memory) | Monitor CPU and memory. On Android and iOS, investigate UI stalls and main-thread hangs. | `hopi perf snapshot` |
| [Accessibility](docs/GUIDE.md#accessibility-audit) | Check labels, touch targets, and focus order on Android 14+ and iOS. | `hopi a11y` |
| [Logs](docs/GUIDE.md#logs) | Filter app logs by severity, tag, or message. | `hopi logs --level warn` |
| [Analytics](docs/GUIDE.md#analytics-events) | Inspect calls to `HopiAnalytics.track(name, params)` in shared Kotlin code or observe Firebase events. | `hopi events` |
| [Timeline](docs/GUIDE.md#session-timeline) | View requests, logs, and analytics events in chronological order. | `hopi timeline` |
| [Diagnostics](docs/GUIDE.md#session-diagnostics) | Summarize HTTP errors, failed and pending requests, and error logs. | `hopi diagnose --json` |

## Setup

Use **0.4.0** for the Gradle plugin and libraries.

1. Download [hopi-maven-0.4.0.zip](https://github.com/FelipeKoga/hopi/releases/download/v0.4.0/hopi-maven-0.4.0.zip) and extract it next to your app's `settings.gradle.kts`.
2. [Add the extracted repository](docs/GUIDE.md#from-github-releases) to both `pluginManagement` and `dependencyResolutionManagement`.

For [versions available on Maven Central](https://repo.maven.apache.org/maven2/io/github/felipekoga/hopi/hopi-gradle-plugin/),
use [`mavenCentral()`](docs/GUIDE.md#from-maven-central) in both blocks instead. You can also [build from source](docs/GUIDE.md#from-source).

### Android and iOS

For HTTP inspection and network rules, add the following to each target's `build.gradle.kts`.

| Platform | Module | HTTP clients |
| --- | --- | --- |
| Android | Application | OkHttp, `HttpURLConnection` |
| iOS | Shared KMP module that builds the framework | `URLSession` |

```kotlin
plugins {
    id("io.github.felipekoga.hopi") version "0.4.0"
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.4.0")
}
```

Android starts Hopi automatically. On iOS, start it once in
[Debug-only Kotlin](docs/GUIDE.md#start-ios-from-kotlin) before creating a `URLSession` or sending events.

```kotlin
dev.koga.hopi.setup.Hopi.start()
```

### Analytics in shared Kotlin

With the plugin applied, enable analytics in both modules. HTTP inspection is optional.

```kotlin
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.4.0")
}
hopi { analytics { enabled.set(true) } }

// Shared KMP module only
kotlin {
    sourceSets.commonMain.dependencies {
        implementation("io.github.felipekoga.hopi:hopi-track:0.4.0")
    }
}
```

Call Hopi in your analytics service after checking consent. Reuse the parameters you already send.

```kotlin
import dev.koga.hopi.analytics.HopiAnalytics

HopiAnalytics.track(name, params)
```

Run `hopi events` or open **Events** in the viewer. Both show the same fields, so
[mask sensitive parameters](compat/dispatcher/README.md) before sharing them.
In [Release](docs/GUIDE.md#what-reaches-a-release-build), `track` returns immediately.
Kotlin still evaluates arguments. All capture modules stay in Debug.

### JVM

Follow the [Ktor setup](docs/GUIDE.md#jvm-compose-desktop-the-ktor-plugins-requests). JVM builds have no automatic release check.

## Usage

Run the debug build and make an HTTP request.

### CLI

Download [hopi-cli.tar.gz](https://github.com/FelipeKoga/hopi/releases/download/v0.4.0/hopi-cli.tar.gz).
Use JDK 17+ and either `adb` for Android or Xcode for iOS.

```sh
tar -xzf hopi-cli.tar.gz
export PATH="$PWD/hopi-cli/bin:$PATH"
hopi list --brief --limit 5
```

Use `--app <id>` to select an app or `--bridge-file <path>` for JVM apps.

**From source only** · Get HTTP failures and their JSON error codes in one command.
The [0.4.0 CLI](benchmark/cli/agents/README.md#one-terminal-call) uses `list` and `get`.

```sh
./gradlew :hopi-cli:installDist
hopi-cli/build/install/hopi-cli/bin/hopi errors --fields method,url,status,error
```

### Coding agent benchmark

We compared the CLI built from source with filtered Ktor logs and equivalent analytics
events across five synthetic debugging tasks, with two cases per task. Both agents
diagnosed every case correctly with each source (40/40).

| Change with Hopi vs. logs | Claude Opus 5.6 | Codex GPT-6.3 Astra |
| --- | ---: | ---: |
| Mean incremental tokens | −54.3% | −50.2% |
| Mean total tokens | −40.1% | −38.1% |
| Median session time | −26.0% | −16.4% |
| Mean estimated API cost | −11.3% | −15.2% |

Incremental tokens exclude only the first model call's input. Savings were largest
when agents made fewer model calls. Matching analytics events to HTTP requests
used about the same number of tokens with either source.

[Method and raw data](benchmark/cli/agents/incremental/README.md) · [Single HTTP failure](benchmark/cli/agents/errors.md) · [Agent skill](skills/hopi/SKILL.md)

### macOS viewer

On macOS 26+, [download the DMG](https://github.com/FelipeKoga/hopi/releases/download/v0.4.0/Hopi-0.4.0.dmg)
or [build from source](hopi-mac/README.md#build). The DMG has no Developer ID signature or Apple notarization.
Select your app and open **Requests**.

![Request list with response headers and a JSON body](docs/images/viewer.png)

Hopi saves [rules and mock bodies](docs/GUIDE.md#rules-across-restarts) in plain text by default.
Uncheck **Rules → Keep After Restart** to stop saving changes. The existing file stays on disk.

[Requirements](docs/GUIDE.md#requirements) · [Modules](docs/GUIDE.md#what-an-app-adds) · [CLI reference](docs/GUIDE.md#log-stream-and-cli-for-ai-agents) · [Sample app](docs/GUIDE.md#sample-app) · [Upgrading from 0.2.0](docs/GUIDE.md#upgrading-from-020) · [Apache 2.0](LICENSE)
