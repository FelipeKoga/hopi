# Hopi

Hopi is a set of debugging tools for Android, iOS (Kotlin Multiplatform), and JVM apps.
Connect the macOS viewer or the `hopi` CLI to a running debug build.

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

Check the [requirements](docs/GUIDE.md#requirements) and [install Hopi 0.3.0 from source](docs/GUIDE.md#from-source) using Maven Local.

### Android and iOS

The example below enables HTTP inspection and network rules. Edit `build.gradle.kts` for each target.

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

Android starts Hopi automatically. On iOS, call this before creating any `URLSession` instances
from [Kotlin compiled only in Debug](docs/GUIDE.md#start-ios-from-kotlin).

```kotlin
dev.koga.hopi.setup.Hopi.start()
```

Add [optional modules](docs/GUIDE.md#what-an-app-adds) with `debugImplementation`.
For [KMP analytics](compat/dispatcher/README.md), add `hopi-track` to `commonMain` and call
`HopiAnalytics.track(name, params)` in your service. The current source build supports it.
The [release guards](docs/GUIDE.md#what-reaches-a-release-build) allow only the optional empty
`hopi-track` methods in production. All capture modules stay in Debug.

### JVM

Follow the [Ktor setup](docs/GUIDE.md#jvm-compose-desktop-the-ktor-plugins-requests). JVM builds have no automatic release check.

## Usage

Run the debug build and make an HTTP request.

### CLI

From the Hopi repository root, list the five most recent requests.
The CLI requires JDK 17+, plus `adb` for Android or Xcode for iOS.

```sh
./gradlew :hopi-cli:installDist
export PATH="$PWD/hopi-cli/build/install/hopi-cli/bin:$PATH"
hopi list --brief --limit 5
```

Use `--app <id>` to select an app or `--bridge-file <path>` for JVM apps.
The [agent skill](skills/hopi/SKILL.md) shows how to retrieve one response field by transaction ID.
See the [token usage comparison](benchmark/cli/README.md) with filtered and unfiltered logs.

### macOS viewer

[Build the viewer](hopi-mac/README.md#build) on macOS 26+, select your app, and open **Requests**.

![Request list with response headers and a JSON body](docs/images/viewer.png)

Hopi saves [rules and mock bodies](docs/GUIDE.md#rules-across-restarts) in plain text by default.
Uncheck **Rules → Keep After Restart** to stop saving changes. The existing file stays on disk.

[Guide](docs/GUIDE.md) · [CLI reference](docs/GUIDE.md#log-stream-and-cli-for-ai-agents) · [Sample app](docs/GUIDE.md#sample-app) · [Upgrading from 0.2.0](docs/GUIDE.md#upgrading-from-020) · [Apache 2.0](LICENSE)
