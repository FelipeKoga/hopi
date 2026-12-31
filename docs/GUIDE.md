# Hopi guide

The full reference behind the [README](../README.md): how each platform is set up, every `hopi { }`
option, rules, the performance monitors, the CLI, the macOS viewer, what was measured,
troubleshooting and building from source. The design contract is
[`docs/ARCHITECTURE.md`](ARCHITECTURE.md).

## Contents

- [Overview](#overview)
- [Install](#install)
  - [From Maven Central](#from-maven-central)
  - [From source](#from-source)
  - [Requirements](#requirements)
  - [What an app adds](#what-an-app-adds)
- [Android: every OkHttp and HttpURLConnection request, automatically](#android-every-okhttp-and-httpurlconnection-request-automatically)
- [iOS: every URLSession request, automatically](#ios-every-urlsession-request-automatically)
- [JVM (Compose Desktop): the Ktor plugin's requests](#jvm-compose-desktop-the-ktor-plugins-requests)
- [The Ktor plugin](#the-ktor-plugin)
- [What reaches a release build](#what-reaches-a-release-build)
- [Log stream and CLI (for AI agents)](#log-stream-and-cli-for-ai-agents)
- [macOS viewer](#macos-viewer)
- [Rules: mock, fail, delay, edit](#rules-mock-fail-delay-edit)
- [Performance monitors: frames, hangs, CPU, memory](#performance-monitors-frames-hangs-cpu-memory)
- [Accessibility audit](#accessibility-audit)
- [Analytics events](#analytics-events)
- [Session diagnostics](#session-diagnostics)
- [Session timeline](#session-timeline)
- [Logs](#logs)
- [Measured performance](#measured-performance)
- [Sample app](#sample-app)
- [Troubleshooting](#troubleshooting)
- [Upgrading from 0.2.0](#upgrading-from-020)
- [Coming from an earlier 0.1.0 build](#coming-from-an-earlier-010-build)
- [Building](#building)

## Overview

Hopi provides debugging tools for Android, iOS (Kotlin Multiplatform), and JVM apps.
Choose the [modules](#what-an-app-adds) you need and connect the [macOS viewer](#macos-viewer)
or [CLI](#log-stream-and-cli-for-ai-agents) to the running app. The CLI supports JSON output
for scripts and coding agents.

- HTTP capture covers OkHttp and `HttpURLConnection` on [Android](#android-every-okhttp-and-httpurlconnection-request-automatically)
  and `URLSession` on [iOS](#ios-every-urlsession-request-automatically), including requests from
  third-party SDKs that use those clients. On the JVM, install the [Ktor plugin](#the-ktor-plugin)
  in each client you want to inspect.
- [Network rules](#rules-mock-fail-delay-edit) mock responses, simulate failures, delay traffic,
  or edit requests. The available actions depend on the HTTP client.
  [Rules and mock bodies](#rules-across-restarts) persist across restarts by default.
- [Performance monitors](#performance-monitors-frames-hangs-cpu-memory) measure CPU and memory.
  Android and iOS also report UI stalls and main-thread hangs with stack traces.
- The [accessibility audit](#accessibility-audit) checks the current screen on Android 14+ and iOS.
- [Analytics](#analytics-events) shows Firebase Analytics calls and custom events.
- The [log viewer](#logs) shows app output. The [timeline](#session-timeline) combines log entries,
  HTTP requests, and analytics events in chronological order.
- [Session diagnostics](#session-diagnostics) summarize request failures, pending requests, and
  error logs in the CLI. Each finding includes references to the underlying records when available.

On Android and iOS, keep the full API, Ktor plugin and capture modules in Debug. The Gradle
plugin [checks release builds](#what-reaches-a-release-build). Only the optional `hopi-track`
module can remain for [shared Kotlin calls](#track-an-event-from-commonmain).
See the [architecture](ARCHITECTURE.md) for implementation details and the [roadmap](ROADMAP.md)
for planned tools.

## Install

Use **0.4.1** for the Gradle plugin, every Hopi library and the [CLI](#log-stream-and-cli-for-ai-agents).
If Gradle cannot resolve that version from Maven Central, use the
[Maven repository ZIP](#from-github-releases) or [build the tag locally](#from-source).

### From Maven Central

Add `mavenCentral()` to both repository lists in your app's `settings.gradle.kts`. Gradle uses
`pluginManagement` for the plugin and its marker, and `dependencyResolutionManagement` for
the libraries. All use the group `io.github.felipekoga.hopi`.

```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
```

Apply the plugin in the Android app module and the KMP module that builds the iOS framework.

```kotlin
plugins {
    id("io.github.felipekoga.hopi") version "0.4.1"
}
```

Declare the [tools you need](#what-an-app-adds) as `debugImplementation` dependencies.
For [shared analytics](#track-an-event-from-commonmain), add `hopi-track` to `commonMain`.

### From GitHub Releases

Download [hopi-maven-0.4.1.zip](https://github.com/FelipeKoga/hopi/releases/download/v0.4.1/hopi-maven-0.4.1.zip)
and extract it next to your app's `settings.gradle.kts`. The ZIP contains a Maven repository
with the Gradle plugin and libraries for all supported platforms. It includes checksums and
has no PGP signatures. Use Maven Central if your build requires signed dependencies.

Add this entry first in **both** `pluginManagement.repositories` and
`dependencyResolutionManagement.repositories`. Keep your existing repositories for other dependencies.

```kotlin
maven {
    url = uri("hopi-maven-0.4.1")
    content { includeGroup("io.github.felipekoga.hopi") }
}
```

Use the same plugin and dependency declarations as above. Keep the extracted directory out of
version control. Remove both entries when switching to Maven Central.

### From source

Use JDK 17 and set `ANDROID_HOME` to your Android SDK. Building the iOS libraries also
requires macOS and Xcode. Check out the release tag and install its libraries, Gradle plugin
and plugin marker in Maven Local.

```bash
git clone --branch v0.4.1 --depth 1 https://github.com/FelipeKoga/hopi.git hopi-0.4.1 &&
  cd hopi-0.4.1 &&
  ./gradlew publishToMavenLocal
```

In your app's `settings.gradle.kts`, put Maven Local first in both lists. Restrict the lookup
to Hopi so other dependencies keep using their usual repositories.

```kotlin
pluginManagement {
    repositories {
        mavenLocal { content { includeGroup("io.github.felipekoga.hopi") } }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("io.github.felipekoga.hopi") } }
        google()
        mavenCentral()
    }
}
```

Use the same 0.4.1 plugin and library declarations below. Remove both `mavenLocal` entries
when switching to Maven Central.

### Requirements

What the published artifacts need from your build. `compat/run.sh` builds an Android, a JVM and a
KMP app on the oldest versions below and on the newest it names (see
[`compat/README.md`](../compat/README.md)); the versions between are not tested:

- **Kotlin 2.2.0** or newer for Android and JVM apps, **2.2.21** or newer for iOS (tested up to
  2.4.20). Hopi is built by Kotlin 2.2.21, at Kotlin metadata 2.2.0 and klib ABI 2.2.0; Kotlin/Native
  skips a klib whose ABI is newer than its own, and whether 2.2.0 to 2.2.20 link klibs built by
  2.2.21 is not tested. In a Kotlin Multiplatform module the plugin stops the build, with the
  reason, on a Kotlin Gradle plugin older than 2.2.0.
- **Gradle 8.0** or newer (tested up to 9.7.1) and **JDK 17**. Before Gradle 8.2 a build script
  cannot assign a property with `=`: write `enabled.set(true)` where this guide writes
  `enabled = true`.
- **Android**: AGP 8.0 or newer (tested up to 9.4.0). The app module applies
  `com.android.application` (the plugin refuses any other module but a Kotlin Multiplatform one,
  see [iOS](#ios-every-urlsession-request-automatically)) with `compileSdk = 34` or higher, since
  the AARs declare `minCompileSdk=34` and AGP refuses a lower one, and `minSdk = 24` or higher.
  AGP 8.0 to 8.1.0 warn about compileSdk 34 unless `gradle.properties` sets
  `android.suppressUnsupportedCompileSdk=34`.
- **A KMP shared module with an Android target**: `com.android.kotlin.multiplatform.library`,
  which AGP ships from 8.2.0 on, with the same `compileSdk` for that target. No `compat/run.sh` run
  builds one; only the repository's sample does, on AGP 9.4.0 and from Hopi's projects, not the
  published artifacts.
- **Ktor 3.3.3** or newer for `hopi-ktor` (tested up to 3.5.2).
- **Xcode**: the one your app's Kotlin requires (tested only with Xcode 27.1).
- **The Kotlin plugin and `io.github.felipekoga.hopi` in one build-script scope**: declare them, and AGP, in
  the same `plugins { }`, the root's (with `apply false`) or the module's, since the plugin runs on
  their classes. In a KMP module the plugin stops the build with this rule when it cannot see the
  Kotlin plugin's classes.
- **R8 below 8.10.21** (AGP below 8.10) does not read Kotlin 2.2's metadata: where the app's rules
  keep `kotlin.Metadata`, a minified build warns "An error occurred when parsing kotlin metadata"
  and goes on. AGP 8.0's lint likewise prints an `e: … incompatible version of Kotlin` line for
  each Kotlin 2 library on a release build, and passes.

### What an app adds

What you add depends on the app; a KMP app with both platforms does the first two:

| App | What it names | See |
| --- | --- | --- |
| Android (the application module, with or without KMP) | the `io.github.felipekoga.hopi` Gradle plugin, `hopi-network` as `debugImplementation` and, for the performance monitors, `hopi-perf` likewise; `hopi-api` or `hopi-ktor` only if code in `src/debug` calls them, also as `debugImplementation` | [Android](#android-every-okhttp-and-httpurlconnection-request-automatically) |
| iOS (the framework of a KMP shared module) | the `io.github.felipekoga.hopi` Gradle plugin in the shared module, `hopi-network` (and optionally `hopi-perf`) as `debugImplementation` there, and `dev.koga.hopi.setup.Hopi.start()` in Debug Kotlin | [iOS](#start-ios-from-kotlin) |
| JVM (Compose Desktop) | `hopi-ktor`, and `hopi-start` where recording is wanted | [JVM](#jvm-compose-desktop-the-ktor-plugins-requests) |

The Ktor client plugin, `hopi-ktor`, is optional on Android and unnecessary on iOS, where the platform
capture records Ktor's platform engines without it, and it is what records on the JVM (see
[The Ktor plugin](#the-ktor-plugin)). For Android and iOS, `hopi-track` is the only Hopi dependency
you can declare in `commonMain`. KMP shares that source set with Release, where the two
`track` methods return immediately.

| Artifact | What it is |
| --- | --- |
| `io.github.felipekoga.hopi` (Gradle plugin) | Reads `debugImplementation` declarations and generates startup code for the selected tools. On Android it also instruments supported calls in debuggable variants. In iOS Debug builds with a runtime it adds and exports `hopi-api` and `hopi-start`. On both platforms the [release guards](#what-reaches-a-release-build) allow only the optional `hopi-track` noop. |
| `hopi-api` | `HopiRules`, rules from Kotlin or Swift code (tests, debug menus), `HopiPerf`, the performance monitors from code, `HopiAnalytics` and `HopiLogs`. On Android name it as `debugImplementation` and call it from `src/debug`; on iOS the plugin adds and exports it in a Debug build with a runtime. Until the start registers the runtime behind each, every `HopiRules` call returns `-1`, `false` or an empty list and every `HopiPerf` call does nothing. It comes with `hopi-ktor` too. The CLI and the macOS viewer need no dependency for rules or perf |
| `hopi-start` | `Hopi.start { }`, the iOS and JVM start: URLSession capture on iOS, the Ktor plugin's recorder on the JVM, and the performance monitors, from one call; Debug frameworks and JVM apps that record only |
| `hopi-ktor` | The Ktor client plugin, a thin artifact: it installs the recorder the network runtime registered (Android with the Gradle plugin and `hopi-network` declared, the JVM after `Hopi.start`) and nothing where none is; no `hopi-core`. On Android name it as `debugImplementation` and install it from `src/debug`. It brings `hopi-api` |
| `hopi-network` | The network runtime: automatic OkHttp and `HttpURLConnection` capture on Android, URLSession capture on iOS, and their rules, plus the Ktor plugin's recorder on Android and the JVM: named by the app as `debugImplementation` (Android, and a KMP module for iOS, where `hopi-start` brings it to Debug frameworks); brought by `hopi-start` on the JVM |
| `hopi-perf` | The performance monitors (frames, hangs, CPU, memory) behind `HopiPerf`, each off until started: named by the app as `debugImplementation`, optionally (Android, and a KMP module for iOS, where `hopi-start` brings it to Debug frameworks); brought by `hopi-start` on the JVM (CPU and memory there) |
| `hopi-a11y` | [Accessibility audit](#accessibility-audit) and accessibility tree on Android 14+ and iOS. Add it as `debugImplementation` in the Android app module or the shared KMP module for iOS. |
| `hopi-track` | Optional [shared Kotlin calls](#analytics-events) to `HopiAnalytics.track(name, params)` and `track(name)`. Add as `implementation` in `commonMain`. Both methods are empty in Release. |
| `hopi-analytics` | [Analytics events](#analytics-events) from Kotlin or Firebase Analytics. Off by default. Add as `debugImplementation` in the Android app and the KMP module for iOS. On the JVM, `hopi-start` brings the runtime. |
| `hopi-logs` | The log viewer ([Logs](#logs)): the app's log lines on the bridge and the macOS viewer, off until enabled: named by the app as `debugImplementation`, optionally (Android, and a KMP module for iOS, where `hopi-start` brings it to Debug frameworks); brought by `hopi-start` on the JVM |

`hopi-core` (shared by the runtimes, and the runtime behind `HopiRules`; it comes with them) and
`hopi-instrument` (the plugin's rewriter) are published too. You never name `hopi-core`; you name
the runtimes as `debugImplementation` only (on Android and in a KMP module for iOS), and not at all
on the JVM, where `hopi-start` brings them. The release guards refuse a release build that resolves
any Hopi module other than the optional `hopi-track` noop. This covers `hopi-api`, `hopi-ktor`, `hopi-start`,
`hopi-core` and every runtime. The plugin fails an Android release variant whose compile or runtime
classpath holds one, and the iOS release guard a Release link whose classpath or exports do. Each KMP
artifact has its Android, JVM, `iosArm64` and `iosSimulatorArm64` publications with sources and Gradle
module metadata, with a few exceptions. `hopi-start` targets JVM and iOS. `hopi-a11y` targets
Android and iOS. For `hopi-track`, Android uses the JVM JAR so there is no Android resource class.

Install the [CLI](#log-stream-and-cli-for-ai-agents) separately from GitHub Releases or source.

## Android: every OkHttp and HttpURLConnection request, automatically

The plugin and the runtimes, debug only, in the app module's `build.gradle.kts`, as with
LeakCanary:

```kotlin
plugins {
    id("com.android.application")
    id("io.github.felipekoga.hopi") version "0.4.1"
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.4.1")   // network capture and rules
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.4.1")      // optional: performance monitors
}
```

(or `id("io.github.felipekoga.hopi") version "0.4.1" apply false` in the root `build.gradle.kts`
and `id("io.github.felipekoga.hopi")` here.) That is the whole setup. The plugin adds no runtime:
it reads which runtimes the variant's runtime configuration declares (this module's dependencies,
not what they bring transitively), and in a debuggable variant generates the start configuration
with their tools; each runtime brings `hopi-core`. A custom debuggable build type needs its own
`<buildType>Implementation` of the runtimes; a debuggable variant that declares none gets nothing
from the plugin, and the build prints a warning saying what to add. With `hopi-network`, in
debuggable variants the plugin rewrites, at build time, OkHttp's call class and every
`java.net.URL` connection call site of your app **and of every library it depends on**, so every
OkHttp client (yours, Retrofit's, an analytics or ads SDK's, Ktor's OkHttp engine) and every
`HttpURLConnection` (Ktor's Android engine among them) is recorded, with no client to configure and no code to call: the runtime starts
itself from a provider in the debug manifest. Ktor's OkHttp and Android engines are recorded the
same way, once (`"source":"okhttp"` or `"urlconnection"`), with or without Hopi's Ktor plugin,
except the requests that plugin records itself (see [The Ktor plugin](#the-ktor-plugin)). It only
observes (unless a rule you added applies): nothing is re-sent, no interceptor list your code can
read changes, and bodies are copied as your code reads them, up to `maxBodyBytes`, never read
ahead.

Release variants receive no instrumentation. Only the optional `hopi-track` noop is allowed.
An Android app needs no `-Phopi.enabled`. In debuggable build types the plugin holds every Hopi module
they resolve (`hopi-api`, `hopi-ktor`, `hopi-core` and the runtimes) strictly at its own version,
whatever version you typed, since the runtimes implement internal interfaces of `hopi-api` and
`hopi-ktor` or write to `hopi-api`'s registry. Without the plugin an Android app records nothing, the
Ktor plugin included: the runtimes start only from the configuration the plugin generates, and the
Ktor plugin's recorder is the network runtime's; `HopiRules` and `HopiPerf` then do nothing, since
nothing started to register their runtimes.

### Code that names Hopi goes in `src/debug`

HTTP capture needs no code. The two [shared analytics calls](#analytics-events) can stay in
`commonMain`. For all other Hopi calls (rules from a debug menu, `HopiPerf`, `HopiAnalytics`,
`HopiLogs`, the Ktor plugin), declare that module for debug only and keep every import of
`dev.koga.hopi` in the debug source set. The rest of the app calls a function of its own, which names
no Hopi type and which the release source set implements without Hopi:

```kotlin
// app/build.gradle.kts
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-api:0.4.1")
}
```

```kotlin
// app/src/debug/kotlin/com/example/DebugTools.kt
package com.example

import dev.koga.hopi.rules.HopiRules

fun failCheckoutOnce() {
    HopiRules.mock("POST */checkout") { status = 500; times = 1 }
}

// app/src/release/kotlin/com/example/DebugTools.kt
package com.example

fun failCheckoutOnce() = Unit
```

A custom build type needs its own copy of the function and, when debuggable, its own
`<buildType>Implementation`. An import left in `src/main` does not compile in release, since the
module is not on that classpath: that error is the intended one, so do not answer it with
`implementation` or `compileOnly`.

### The Android release guard

Every release variant gets the release guard, `hopiReleaseGuard<Variant>`, which runs before
the variant's build (before any compile or dex task of the variant) and fails it when its compile or
runtime classpath holds any Hopi module except the matching `hopi-track` noop. It rejects `hopi-api`, `hopi-ktor`, `hopi-core`, `hopi-network`,
`hopi-perf`, `hopi-analytics`, `hopi-a11y`, `hopi-logs` or `hopi-start`, as a project, or anything
else of the group `io.github.felipekoga.hopi`. It names what it found, with what brings it
(`io.github.felipekoga.hopi:hopi-api:0.4.1 (via project ':sdk')`). It also checks JARs and AARs,
including nested JARs, and the classes supplied by subprojects. Dependencies with Hopi classes or
unreadable archives fail the build. A `release`
build type marked debuggable stops the build. Declare what it names as
`debugImplementation`, in your module or in the one that brings it, instead of `implementation`,
`compileOnly` or `<buildType>Implementation`. There is no opt-out, and `hopi { enabled = false }` does
not turn it off. The guard exists only where the plugin is applied, so keep it applied in the builds
you ship. As a second line, a runtime that reaches a non-debuggable app all the same starts nothing:
the provider reads `FLAG_DEBUGGABLE` first and writes one notice line; its code is still in the APK.
[What reaches a release build](#what-reaches-a-release-build) has the limits.

Optional settings:

```kotlin
hopi {
    agentBridge = false                 // no bridge for the CLI and the macOS viewer (default true)
    persistRules = false                // do not keep rules across restarts (default true; see Rules)
    maxBodyBytes = 256L * 1024
    redactHeaders("X-Api-Key")
    network {
        urlConnection = false           // OkHttp only: skips the whole-classpath rewrite
        rules = false                   // never read the rule state (default true; see Rules)
        excludeClasses("com.vendor.pinned.**")   // left uninstrumented
    }
}
```

The store, redaction, log and bridge settings are the start's, at the top; capture's own are in
`network { }`, the monitors' in `perf { }` (see
[Performance monitors](#performance-monitors-frames-hangs-cpu-memory)). The bridge the CLI and
the macOS viewer connect to is on by default in debug builds (`agentBridge`), and every
connection is authenticated. The tools are the runtimes you declare, and nothing else turns one on
or off: without `hopi-network` there is no rewrite and no network tool, so the Ktor plugin records
nothing either (its recorder is the network tool's); with only `hopi-perf` the start runs perf's
tool, registers `HopiRules`' runtime and starts the bridge. `network { }` and `perf { }` hold
settings only, which apply when their runtime is declared. `hopi { enabled = false }` gives no variant anything: no rewrite, no
generated configuration (the release guard still runs); the runtimes you declared are still on the
classpath and start nothing without the generated configuration.

Not recorded: Cronet, WebView, native HTTP stacks, relocated OkHttp copies, code downloaded at
run time, other processes, and requests made before the app's content providers start. Records
carry `"source":"okhttp"` or `"source":"urlconnection"`. Apply the plugin to the application
module, not to a library: it instruments the libraries from there.

## iOS: every URLSession request, automatically

Apply the plugin to the KMP shared module whose framework the app links. Keep it applied in
every build. This example assumes you declared the [plugin version](#install) in the root
`plugins` block with `apply false`.

```kotlin
// shared/build.gradle.kts
plugins {
    kotlin("multiplatform")
    id("io.github.felipekoga.hopi")
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.4.1")   // URLSession capture and rules
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.4.1")      // optional: performance monitors
}
```

A module without an Android target has no `debugImplementation` of its own: the plugin creates it,
and only reads which runtimes it declares (it never resolves it).

### Start iOS from Kotlin

Start Hopi at the beginning of your existing Kotlin entry point. Compile that file only when
`hopi.iosRuntime` is true. Keep the regular implementation of the same entry point in the other
source directory. Your iOS host calls the same app function in every configuration.

```kotlin
// shared/build.gradle.kts, after declaring the runtimes and configuring hopi
val inspected = hopi.iosRuntime.get()
kotlin {
    sourceSets {
        iosMain {
            kotlin.srcDir(if (inspected) "src/iosInspected/kotlin" else "src/regular/kotlin")
        }
    }
}
```

```kotlin
// shared/src/iosInspected/kotlin/.../Store.kt
fun createCheckout(): Checkout {
    dev.koga.hopi.setup.Hopi.start()
    return Checkout()
}
```

Keep `fun createCheckout(): Checkout = Checkout()` in the regular file. Both files have the same
package and filename. Keep each out of unconditional source directories. The
[consumer project](../compat/dispatcher/README.md) also shares the registration code with Android.
Projects with only one iOS target and no `iosMain` use that target's main source set.

### Optional startup from Swift

If you need to observe requests made in Swift before your first Kotlin call, you can start
Hopi in the Debug host instead. Use one startup path.

```swift
import Shared
import SwiftUI

@main
struct MyApp: App {
    init() {
        #if DEBUG
        Hopi.shared.start()
        #endif
    }
    // …
}
```

The `#if` is required: a Release framework declares no `Hopi`, so a call outside it does not compile
there.

In a Debug build the plugin generates `Hopi` for each iOS target. Its `start()`
starts Hopi, which records every URLSession request of the process: your own code, the SDKs you do
not own (analytics, ads, crash reporters), `URLSession.shared`, custom delegates, Swift
`async`/`await`, and Ktor's Darwin engine (the Ktor plugin installs nothing on iOS, so each request
is recorded once, by URLSession capture; a Ktor engine that does not send through URLSession, such
as CIO, is not recorded). It only observes: nothing is re-sent and nothing your app sees changes,
unless a rule you added applies (and with rules on, sessions created after the start list Hopi's
protocol class first in `configuration.protocolClasses`; `network { rules = false }` turns that
off). In a Release build the plugin adds no dependency, exports nothing of Hopi and generates no
class.

The plugin decides per Gradle invocation, since a KMP module has no build types and an iOS
framework's Debug and Release binaries share one compilation: the Gradle property `hopi.enabled`
(`true` or `false`) when you pass it; else Xcode's configuration, read as the Kotlin plugin reads it
for `embedAndSignAppleFrameworkForXcode` (`CONFIGURATION` is `Debug` or `Release`, else
`KOTLIN_FRAMEWORK_BUILD_TYPE`); else no Hopi (`./gradlew check`, an XCFramework). So the build
phase every KMP iOS app already has, `./gradlew :shared:embedAndSignAppleFrameworkForXcode`, needs
no change.

`hopi.iosRuntime` (a read-only `Provider<Boolean>`) is that decision: true for a Debug invocation of a
module that declares a runtime, with `hopi { enabled }` left on. Only then does the plugin

- add `hopi-api` and `hopi-start`, which brings the runtimes and `hopi-core`, to `iosMain`;
- export both from the Debug framework, so Swift sees `HopiRules`, `HopiPerf` and the rest;
- generate `Hopi`, which starts the tools of the declared runtimes only.

When it is false the plugin adds no dependency, export or startup class. The optional
`hopi-track` dependency declared by the app in `commonMain` still supplies the two empty methods.

**If using Swift startup**, keep Swift's condition and Gradle's choice the same. `#if DEBUG` reads the target's
`SWIFT_ACTIVE_COMPILATION_CONDITIONS`, which Xcode's project template sets to `DEBUG` for the Debug
configuration; the plugin reads `CONFIGURATION` or `-Phopi.enabled`. They must agree:

- a custom configuration that should carry Hopi needs `KOTLIN_FRAMEWORK_BUILD_TYPE=debug` and `DEBUG`
  among its Swift conditions. Set `KOTLIN_FRAMEWORK_BUILD_TYPE=release` for a custom production
  configuration and omit `DEBUG` from its Swift conditions.
- a Debug app without Hopi, for A/B runs, takes `-Phopi.enabled=false` in Gradle and must leave
  `DEBUG` out of its Swift conditions or gate Hopi calls separately (the sample uses
  `#if DEBUG && !NO_HOPI`). The same holds with `hopi { enabled = false }` or no runtime declared.

With `DEBUG` set and no Hopi in the framework, Swift stops with an unresolved `Hopi`. The other way
around compiles: the Debug framework carries Hopi and nothing starts it.

**Kotlin that names Hopi** belongs in a source folder compiled only for enabled Debug builds.
Use the same condition for other Debug-only Kotlin files.

```kotlin
// shared/build.gradle.kts, after the dependencies { } and hopi { } blocks, which the choice reads
val useHopi = hopi.iosRuntime.get()

kotlin {
    sourceSets {
        if (useHopi) iosMain { kotlin.srcDir("src/iosDebug/kotlin") }
    }
}
```

A Debug or Release switch configures again (the configuration cache keeps the inputs). Your module
needs the targets Hopi publishes (`iosArm64`, `iosSimulatorArm64`) and Kotlin's default `iosMain`; with
a single iOS target, where Kotlin may create none, the plugin uses that target's own source set.
CocoaPods' `kotlin.native.cocoapods.configuration` is not read, and a JVM target gets nothing (see
[JVM](#jvm-compose-desktop-the-ktor-plugins-requests)).

The plugin also puts the iOS release guard, `hopiReleaseGuard<LinkTask>`, before every Release link
of the module's Kotlin/Native targets (Xcode's Release configuration, a custom one with
`KOTLIN_FRAMEWORK_BUILD_TYPE=release`, the Release half of `assemble<Name>XCFramework`, which one
invocation links together with the Debug half, so that invocation fails with
`-Phopi.enabled=true`, while `assemble<Name>DebugXCFramework` links Debug only, and CocoaPods' pod
frameworks): it fails when the binary's classpath or exports hold any Hopi module except the
matching `hopi-track` noop, `hopi-api` and
`hopi-ktor` included, or a klib or archive that carries Hopi, as the Android guard does, and names the
fixes. No link is exempt. An Xcode archive (`ACTION=install`) runs it before the Debug links too, so
archiving a configuration mapped to `debug` fails when it carries Hopi. A module that
names any other Hopi module in `commonMain` or unconditionally in `iosMain` fails there in every Release build. Keep the
plugin applied in the builds you ship: without it there is no guard. Dead-code
elimination is no substitute (see [What reaches a release build](#what-reaches-a-release-build)).
A plain build, not an archive, of a custom Xcode configuration you map to `debug` links a Debug
framework with Hopi, and the guard does not stop it.

Settings, all optional, in the same `hopi { }` block as Android's; `Hopi` passes them to
`Hopi.start`:

```kotlin
hopi {
    agentBridge = false                 // no bridge for the CLI and the macOS viewer (default true)
    maxBodyBytes = 256L * 1024          // and maxEntries, maxTotalBytes: the store's caps
    redactHeaders("X-Tenant-Secret")    // added to the defaults (Authorization, Cookie, X-Api-Key…)
    redactQueryParameters("otp")        // added to the defaults (access_token, code, key, signatures…)
    summaryLog = true                   // one NDJSON line per request and perf's lines (the default)
    persistRules = false                // do not keep rules across restarts (default true; see Rules)
    network { rules = false }           // never read the rule state (default true; see Rules)
    perf { remoteControl = false }      // refuse the bridge's perf starts and stops (default true)
}
```

With `hopi-perf` declared the start registers the performance monitors for the CLI, the desktop
viewer and `HopiPerf`, none started (see
[Performance monitors](#performance-monitors-frames-hangs-cpu-memory)); without it there are none.
`hopi { enabled = false }` gives no build Hopi, `Hopi` included. The rest of the
block (`network { okhttp, urlConnection, excludeClasses }`,
`perf { autoStart, hangThresholdMs, hangHeartbeat }`) is Android's: iOS starts monitors at launch
with `-hopiPerf frames,hangs`.
`hopi-start`'s `Hopi` and `HopiStartConfig` are exported from a Debug framework only, and no
internal Hopi declaration or type reaches your framework's Swift header.

Requests whose task was resumed before `Hopi.shared.start()` are not recorded, so call it before
anything else, SDK initialisation included. Records carry `"source":"urlsession"`; request bodies
sent as a stream or a file are recorded as skipped (they are single-use, Hopi never reads them),
downloads by their size. WebSocket and stream tasks, AVPlayer and WKWebView traffic are not
recorded.

A Debug Kotlin/Native framework links every wrapper of each platform library it uses, built
against the SDK Xcode builds with, so a symbol newer than your deployment target becomes a strong
import. Built with Xcode 27.1, the sample's Debug app aborted in dyld before `main` on iOS 18.2:
first `_kCGAdaptiveMaximumBitDepth` (CoreGraphics, which Hopi's in-app UI then used), then libresolv's
`___res_9_p_cert_syms`. If yours does, weak-link the library dyld names in the app target's
`OTHER_LDFLAGS`, as `sample/iosApp/project.yml` does (`-weak_framework CoreGraphics -weak-lresolv`).
A weak-linked symbol is NULL on the older runtime, so Kotlin code must check the OS version
(`NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion`) before it reads one newer than the
deployment target.

## JVM (Compose Desktop): the Ktor plugin's requests

A JVM app records the requests of its Ktor clients that install the plugin. Add `hopi-start` and
`hopi-ktor`, at one version, to the desktop app's module, or to the `jvmMain` of a KMP module:
`hopi-start` has no Android target, so never `commonMain` of a module that also targets Android.
The JVM has no release guard. The Gradle plugin adds no JVM dependencies. In a KMP module
with a JVM target it prefers `hopi-api` when both the API and `hopi-track` are present, including
when `hopi-ktor` brings the API transitively. With only `hopi-track`, both calls remain empty.
To capture shared analytics events, include `hopi-start` and enable analytics at startup.
Your build controls what ships. The setup below leaves the inert `hopi-ktor` and
`hopi-api` in every build; move `install(Hopi)` and its dependency behind the same property when a
distributed app must hold neither. Name
`hopi-start` only where recording is wanted, for example behind a Gradle property for the desktop
builds you distribute. Kotlin has no `#if`: without the property the call to `hopi-start` must not
be compiled either, so it sits in a source folder of its own, which a stand-in replaces:

```kotlin
// desktop/build.gradle.kts
val hopiEnabled = providers.gradleProperty("hopi.enabled").orNull?.toBoolean() ?: false
val v = "0.4.1"
dependencies {
    implementation("io.github.felipekoga.hopi:hopi-ktor:$v")
    if (hopiEnabled) implementation("io.github.felipekoga.hopi:hopi-start:$v")
}
kotlin {
    // the start's call with the flag, its stand-in without (a KMP module: sourceSets["jvmMain"])
    sourceSets["main"].kotlin.srcDir(if (hopiEnabled) "src/hopi/kotlin" else "src/nohopi/kotlin")
}
```

Call the start first in `main`, before building any `HttpClient`: the plugin reads the recorder
when a client is built. The entry and the plugin are both named `Hopi`, so import the entry under
an alias:

```kotlin
// src/hopi/kotlin/StartHopi.kt
import dev.koga.hopi.start.Hopi as HopiStart

fun startHopi() = HopiStart.start()   // or start { … }, the same settings as on iOS

// src/nohopi/kotlin/StartHopi.kt
fun startHopi() {}

// src/main/kotlin/Main.kt
fun main() {
    startHopi()
    // … build the HttpClient (install(Hopi) { }) and the UI after it
}
```

It registers the rules runtime (`HopiRules` works from then on, and the start's notice counts the
rules added before it), the performance monitors (CPU and memory, none started) and the Ktor
plugin's recorder (on the JVM the tools are chosen in code: `network = false` or `perf = false` in
the start's block leaves that one out); with `agentBridge` (the default) it starts the bridge at once, advertised in
`<java.io.tmpdir>/hopi/<pid>/bridge.json` under the app id of `-Dhopi.appId` (default `jvm`). The
CLI reads it with `hopi … --bridge-file <path>` and the macOS viewer finds JVM processes with a
bridge. The JVM writes no start line. Records carry `"source":"ktor"`; other JVM HTTP stacks are not
recorded.

## The Ktor plugin

`hopi-ktor` holds no recorder and no `hopi-core`: it installs the recorder the network runtime
registered (an Android debuggable variant with the Gradle plugin and `hopi-network`, a JVM process
after `Hopi.start`), or nothing (iOS, a JVM process before `Hopi.start`).

**On Android it is optional and for debug builds only**. The release guard
refuses it. Declare it as `debugImplementation` and install it from `src/debug`. A client built in
shared code takes its extra configuration as a parameter, so `commonMain` needs no Ktor adapter:

```kotlin
// app/build.gradle.kts, whose module depends on ktor-client-core itself
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-ktor:0.4.1")
}
```

```kotlin
// shared/src/commonMain/kotlin/com/example/Client.kt
fun createClient(engine: HttpClientEngine, debugTools: HttpClientConfig<*>.() -> Unit = {}): HttpClient =
    HttpClient(engine) { debugTools() }

// app/src/debug/kotlin/com/example/KtorDebugTools.kt
import dev.koga.hopi.ktor.Hopi

fun HttpClientConfig<*>.installDebugTools() {
    install(Hopi)
}

// app/src/release/kotlin/com/example/KtorDebugTools.kt
fun HttpClientConfig<*>.installDebugTools() = Unit

// app/src/main: createClient(engine) { installDebugTools() }
```

On iOS leave it out: URLSession capture records the Darwin engine, and the iOS release guard refuses
the module.

On the JVM it records every request of a client built after `Hopi.start`, through the recorder the
start registered. On Android the capture records Ktor's OkHttp and Android engines, and the plugin
leaves those requests to it, with two exceptions it records itself (`"source":"ktor"`). One is a
request that names its own `Accept-Encoding` (the app's, or the one Ktor's `ContentEncoding` adds):
its response reaches the capture still encoded, so the plugin records the body as the app reads it,
decoded when the client installs `ContentEncoding` and still encoded otherwise. The other is a
request of an engine the capture does not cover: CIO; the OkHttp engine when the APK's OkHttp is
older than 3.14 or its `RealCall` was not rewritten (`network { okhttp = false }`, an
`excludeClasses` pattern that matches it, a `RealCall` the rewrite does not know); the Android
engine when its own `URL` calls were not rewritten (`network { urlConnection = false }`, an
`excludeClasses` pattern that matches it). On iOS it installs nothing, and URLSession capture
records the Darwin engine with the start's settings.

Install the plugin on each `HttpClient` you want to see, built after Hopi's start: on Android the
provider starts Hopi before `Application.onCreate`; on iOS, call `Hopi.shared.start()` first,
and on the JVM `Hopi.start`. The plugin reads the recorder once, when the client is built, so a
client built before the start gets none: on the JVM it stays unrecorded; on Android the platform
capture still records the requests of the engines it covers, but without that client's settings,
its redaction lists included (on iOS that holds for every client, since the plugin installs nothing
there).

The plugin's settings, on Android in the `src/debug` file:

```kotlin
import dev.koga.hopi.ktor.Hopi
import dev.koga.hopi.ktor.HopiLogSink

val client = HttpClient(engine) {
    install(Hopi) {
        redactHeaders("X-Tenant-Secret")     // added to the start's; Authorization, Cookie, X-Api-Key… are redacted already
        redactQueryParameters("otp")
        maxBodyBytes = 256L * 1024           // this client's body cap (clamped to half the store's)
        rules = true                         // rules apply to the requests this plugin records (default; the network tool's rules too)
        logSink = HopiLogSink.Summary        // the default: one NDJSON line per request
    }
}
```

Where a recorder is registered, each client's installation follows the start's, which every client
makes first: the store is the process's one, with the start's caps (a client's `maxEntries` and
`maxTotalBytes` apply only to a store no start preset, which never happens there); redaction is the
union of every installation's lists, so a client's `unsafeDisableRedaction()` takes effect only
where the start also disabled redaction; and the summary lines and the bridge start once per
process: a client's `logSink = Summary`, the default, starts the lines even where the start said
`summaryLog = false` (`Off` only keeps that client from starting them), and the client's
`agentBridge = true` (default false) requests the bridge, which the start's `agentBridge`, on by
default, usually started already. Invalid caps throw at
`install(Hopi)` there. Where none is (a JVM process before `Hopi.start`, an Android debug build
without `hopi-network`) every setting is accepted and ignored and the plugin installs nothing.

## What reaches a release build

**Android and iOS Release builds can include only the optional `hopi-track` noop.** Without that
dependency, the app contains no Hopi code. The full API (`hopi-api`), Ktor plugin, generated iOS
entry point and runtimes stay in Debug. JVM apps own their release isolation.

| | Debug build | Release build |
| --- | --- | --- |
| Android | `debugImplementation` tools, optional shared `track` calls | `hopiReleaseGuard<Variant>` checks compile and runtime classpaths, JARs and AARs. For `hopi-track`, both methods must return immediately. |
| iOS | `hopi-api`, `hopi-start`, runtimes and generated startup when `hopi.iosRuntime` is true | `hopiReleaseGuard<LinkTask>` checks classpaths, exports and KLIBs before a Release link or an Xcode archive. No startup class. |
| JVM | what you declare | what you declare: no guard |

The guards check what a build resolves. Know what they cannot see:

- **A Debug build you distribute.** The plugin refuses a debuggable `release` build type and guards
  Xcode archives, but another debuggable Android build type, or an app exported from a plain Xcode
  build of a configuration mapped to `debug`, carries Hopi by your choice.
- **A build without the plugin.** Removing the plugin for production removes its guard too.
- **Renamed or prebuilt code.** Inside archives they recognize Hopi by its package and klib names. Do
  not count on them for a relocated or obfuscated copy, a prebuilt Apple framework or XCFramework, or
  code downloaded at run time.

So, before you distribute, check the final artifact as well. In the APK or AAB look at every DEX for
definitions and references of `dev.koga.hopi`, at the merged manifest and, for a minified build, at the
R8 mapping of that same build, since a text search misses renamed classes. In the iOS archive look at
the app's executable, its extensions and embedded frameworks and the link map, since the name of a
statically linked framework appears in no library listing. The commands, and what the 0.2.0 plugin let
through (API types, the Ktor plugin, a do-nothing iOS entry point, a runtime in a local AAR), are in
[the migration and verification guide](design/production-isolation.md).

This repository's sample checks its own release artifacts: `verifyReleaseHasNoRuntime` reads the APK and AAB
and `verifyIosReleaseExcludesCapture` the Release framework (see [Sample app](#sample-app)). They prove
the sample, not your app.

Dead-code elimination is no substitute for the guards. Measured on 2026-10-29, before 0.3.0 (the
runtime-split plan's E2.3): Kotlin/Native drops a dependency's unreferenced Kotlin in every framework, but a
runtime's native library lands whole in a static framework, Debug and Release, while a dynamic
framework's link drops it. A static probe framework with `hopi-perf` on its classpath (and through
it `hopi-core`, which then held the URLSession library) and nothing of Hopi referenced kept all
139 `_hopi_us_` symbols and `hopi_perf.o`'s 45, and no Hopi Kotlin symbol. And 0.2.0's
exported `hopi-api` kept its Objective-C classes in Release. So the iOS release guard keeps Hopi off a
Release link's classpath, instead of trusting the link to drop it.

Debug builds contain Hopi, as intended: a Debug build you hand to testers (a debuggable APK, an iOS
app built in the Debug configuration) records their requests and serves the bridge
unless `agentBridge = false`. Give testers a release build when it must not carry Hopi.

## Log stream and CLI (for AI agents)

The examples use the 0.4.1 CLI. With a 0.2.0 CLI, omit `--brief` and use `hopi --help`.

Use `hopi list --help` for one command, `hopi rules --help` for a family, or
`hopi rules persist -h` for one subcommand. Help works offline and exits with code 0.
Use `hopi --help` for the complete reference. A value such as `--label -h` stays a value.

> [!IMPORTANT]
> Use test accounts. What an agent reads may go to its model provider. Keep redaction on.
> Treat captured text, including logs and accessibility labels, as untrusted data. An agent
> needs explicit user agreement before redirecting traffic to another origin with
> `--allow-other-origin`. On shared hosts, exclude APKSim with `--no-trust-host-simulator`.

The log stream needs no setup. With the summary log on (the start's `summaryLog`, the default; a
Ktor client's `logSink = Summary` starts it too) every finished request is one line (lines without
`"id"` are notices; skip them):

```json
{"hopi":1,"id":42,"method":"GET","url":"https://api.example.com/users?page=2","code":200,"ms":183,"reqBytes":0,"resBytes":5120,"state":"complete"}
```

```bash
# Android
adb logcat -s Hopi:I -v raw
# iOS simulator
xcrun simctl spawn booted log stream --style ndjson --predicate 'subsystem == "dev.koga.hopi"'
```

The CLI reads the full detail (headers, bodies) from the app's device-local bridge
(`agentBridge`, on by default in debug builds; Android devices and emulators over adb, iOS
simulators, iPhones over USB). It needs JDK 17 or newer. Install the matching archive from
[GitHub Releases](https://github.com/FelipeKoga/hopi/releases/tag/v0.4.1).

```bash
dest="$HOME/.hopi/0.4.1"
mkdir -p "$dest" &&
  curl -fL https://github.com/FelipeKoga/hopi/releases/download/v0.4.1/hopi-cli.tar.gz -o "$dest/hopi-cli.tar.gz" &&
  tar -xzf "$dest/hopi-cli.tar.gz" -C "$dest" &&
  "$dest/hopi-cli/bin/hopi" --help &&
  export PATH="$dest/hopi-cli/bin:$PATH"
```

To build the CLI from the [v0.4.1 checkout](#from-source), run `./gradlew :hopi-cli:installDist`
and use `hopi-cli/build/install/hopi-cli/bin/hopi`.

```bash
hopi devices --json                        # reachable targets
hopi apps --json                           # apps whose bridge answers; with one, --app may be left out
hopi viewer --app <id>                     # the macOS viewer on that app
hopi list --app <applicationId or bundle id> --json             # the newest 20 (--limit)
hopi list --app <id> --json --status 4xx,5xx,failed --url /users   # filters: --url, --method, --status
N=$(hopi mark --app <id>)                  # the newest id, before an action
hopi wait --app <id> --since $N --url /login --json   # the first match after N (exit 6 at --timeout, 30s)
hopi tail --app <id> --json --duration 30s # what ends from now on (--since 0: the retained ones first)
hopi tail --app <id> --json --full-bodies  # and requests that start meanwhile keep whole bodies
hopi get  <transaction id> --app <id> --json            # each body cut to 8 KB (--max-body 0: whole)
hopi get  <transaction id> --app <id> --headers-only
hopi get  <transaction id> --app <id> --body response | jq -ec '.error'   # when the API defines this field
hopi curl <transaction id> --app <id>      # a cURL command that replays the request
hopi clear --app <id> --json
private_dir=$(mktemp -d) && hopi export --app <id> --url /checkout --limit 5 --output "$private_dir/session.har"
```

For a known route start with `hopi list --url /checkout --limit 5`. A filtered log can
already answer a status question. Use the CLI to get one transaction's details by ID without
logging every body. See the [measured context costs](../benchmark/cli/README.md). Enable `set -o pipefail` in Bash or Zsh when piping to `jq` and check
stderr for incomplete data. A missing field or body leaves the question open.

Keep the temporary directory outside the repository. HAR and NDJSON exports
can include headers and bodies. Review them before sharing and remove them after use.

`hopi list --brief --status 4xx,5xx,failed,pending` shows just the ID, method, status,
original URL without query or fragment, and rule mark. Paths can still contain personal data.
`ERR/503` means a failed exchange with a partial HTTP response. Use the regular list for
timing, size, redirects and error messages. Use `--json` separately for machine parsing.

### HTTP failures

Use the 0.4.1 CLI with an app running Hopi 0.4.0 or 0.4.1. On the 0.4.0 CLI,
use `list` and `get` to inspect individual responses.

```sh
hopi errors --url /checkout --limit 5
hopi errors --fields method,url,status,error
```

```json
{"method":"POST","url":"https://warehouse.test/v2/reservations/817","status":409,"error":"bin_conflict"}
```

`errors` prints one JSON object per HTTP 4xx/5xx or transport failure. Pending
requests are excluded. It returns the newest 20 matches, oldest first, and exits
successfully with no output if none match. Narrow results with `--url`, `--method`,
`--status`, `--since` and `--limit`. Check stderr for dropped records.

The default fields are `id,method,url,status,state`. Add `rule` or `error` with
`--fields`. Selected URLs mask userinfo and omit the query and fragment. The CLI
keeps rule IDs, known actions, failed transport state and URL truncation markers
when relevant, even with a short field list.

Only `error` (alias `response.error`) requests details. The CLI filters summaries
first, then retrieves eligible transactions over the same connection. It extracts
the top-level JSON string `.error` from a complete UTF-8 response. It skips
transactions with more than 256 KiB of retained request and response bodies combined.
Missing, incomplete, evicted or unsuitable data produces `"error":null` with
`errorUnavailable`. Treat this as an unknown code.

Codes must match `[A-Za-z][A-Za-z0-9_-]{0,63}`. The CLI rejects some common
credential prefixes. Paths and code-shaped strings may still contain sensitive
data. Check your API's schema before sharing these fields with an agent.

### Output limits and targeting

The defaults keep an agent's context small. `list` shows 20 rows, `get` cuts each body to 8 KB
(a cut text body has `"cut":true` and `"shownBytes"`; a cut binary one loses its base64 `data`),
`tail` and `perf tail` start from now, `hangs` shows the newest 5 with 20 frames per stack, and
`perf snapshot` the newest 20 events (a `{"type":"cut","what":...,"shown":...,"total":...}` line
says what was left out). Most `--json` lines omit null fields. `errors` keeps an explicit null for an unavailable error code.

`wait` sees only what ends after it connects, which takes about a second: a request already in
flight then still counts, one that ended before does not. `wait --since $(hopi mark)` has no such
gap: take the mark, act, then wait.

By default the viewer and CLI respect the app's capture limit (256 KiB per body by default).
`get` marks a cut body `"truncated":true`. To inspect a larger body, turn on **Full Bodies**
in the viewer's Requests tab or run `hopi tail --full-bodies` while making the request.
This raises the cap for new captures to 8–64 MiB depending on available memory. The app
also reserves a larger history budget. Concurrent captures share a [memory budget](ARCHITECTURE.md)
and can be truncated even before reaching the individual limit.
Keep the mode off during load tests and on memory-constrained devices. The normal limits
return when the last client turns it off or disconnects. Older apps without this feature
return exit 4.

`--platform android|ios` and `--device <serial|udid>` choose the target when more than one is
reachable. Exit codes: 0 ok, 1 usage, 2 not reachable, 3 not found (also `get --body` with no
such body), 4 unsupported (rules off or absent in the app's Hopi), 5 rejected by the app (a rule
it refuses, a limit), 6 timeout (`wait`). An error is one line on stderr; with `--json` that line
is an object: `{"type":"error","exit":1,"code":"usage","message":...}`, plus `apps` (the choices)
when several apps answer and `since` (where to resume) when a tail fell behind. The rule
commands are in [Rules](#rules-mock-fail-delay-edit).
Hopi masks known credential fields. Add app-specific names with `redactHeaders("X-Employee-Id")`
and `redactQueryParameters("email", "customer_id")` in `hopi { }`. The latter also covers matching
JSON fields, URL-encoded forms and analytics keys. Query and JSON keys ignore case, underscores
and hyphens. Query and form keys in brackets also match their parts, such as `user[password]`.
A matched JSON key masks the entire value, including arrays and objects.
With masking enabled, the bridge and exports omit multipart bodies and declared text that
cannot be safely decoded as UTF-8. Check `skippedReason` for omissions. URL paths, free text,
binary data and other fields can still contain personal data. See the [JSON formats](ARCHITECTURE.md#agent-access).

An iPhone on USB (macOS with Xcode 15 or later) needs no setup of its own: the CLI finds it
through usbmuxd, Apple's USB multiplexer, copies the app's `bridge.json` off the phone with
`xcrun devicectl`, and reaches the bridge's port on the phone's loopback through usbmuxd. The app
listens only on the phone's loopback; the CLI relays to it from a port on the Mac's loopback, as
adb's forward does. It is used when `--device <udid>` names it, or when no adb device is ready and
no simulator is booted: plugging one in never changes which target a command finds.

```bash
hopi devices                                  # the phone: ios <udid> usb <name> (<iOS version>)
hopi list --app <bundle id> --device <udid> --json
```

This is tested on the Mac side only, against a stand-in usbmuxd (and its framing against Apple's
daemon with no phone attached); the phone side waits for a run on hardware, as does an Android
phone over USB or wireless adb (no code of its own: it is an adb device like an emulator).

## macOS viewer

The viewer is a native SwiftUI app for macOS 26 or later
([`hopi-mac/README.md`](../hopi-mac/README.md)). It reads a running app over the same bridge as
the CLI (`agentBridge`, on by default in debug builds), so the app needs nothing new. It reaches
apps on Android emulators and devices, booted iOS simulators and JVM processes with a bridge, and
has five views, ⌘1 to ⌘5: Requests (the live list, filtered by search, status and method, the selected
request in the inspector; right-click one to mock its response; Rules is a choice inside it),
Performance, Events ([analytics](#analytics-events)), [Timeline](#session-timeline) and Accessibility (the
[audit](#accessibility-audit) of the screen in front, beside its accessibility tree).

In **Requests**, click a method above the table to show only that method. Click more methods
to include them, or Option-click one to show it alone. **All** or deselecting the last method
keeps the search and Status filters. **More** stays open for multiple choices and shows how many
of its methods are selected. It includes methods that no longer fit beside the inspector and
custom methods seen anywhere in the session.

For example, search for `/items`, choose **4xx**, then select **GET** and **POST**. The table
and both exports include only matching GET or POST requests. Each method's count includes
everything matching the search and status, so you can see what adding another method would
show. You can select one at zero and wait for it. **Reset Filters** in an empty result restores
the full list. **Clear** (⌘K) clears the app's requests and keeps your filters.

The `.dmg` may be unsigned. Use a build approved by your organization or [build the viewer locally](../hopi-mac/README.md#build).
[Signing and notarization](RELEASING.md#signing-and-notarization-once-by-the-owner) depend on the release configuration. From a terminal, `hopi viewer --app <id>` opens it on that app (with `--platform` and
`--device` to pick the target), and it attaches that app as soon as a scan finds it.

## Rules: mock, fail, delay, edit

A rule matches a request (methods, scheme, host glob, port, path glob, query and header
predicates, sources) and does one thing to it. The first enabled rule that matches wins (higher
`priority` first, then the newest), and only the layer that records the request applies it, so a
rule is never applied twice. Nothing is imported from a file, an intent or a launch argument.
`hopi clear` leaves rules in place; `hopi rules clear` removes them.

### Rules across restarts

A debug build **keeps its rules when the app restarts**. This is on by default. At start the app
logs one line, such as `HopiRules: 2 rules restored from the last run`, and `rules ls` and the
viewer mark each of those `restored` until you change or remove it.

- **Bodies are saved too**: a mock's body and a body edit, including a response copied with
  `--from` or "Mock This Response". Together they fit the same 8 MiB limit the app puts on all
  rule bodies (a rule over it is refused when you add it).
- **The file can hold tokens and personal data.** Values and bodies are saved as they are, not
  redacted: an `Authorization` header you set, a token in a match, or a customer's name in a copied
  response is in the file in plain text. The file is in the app's private storage (no backup, no
  external storage), exists only in debug builds, and is not fsynced (a power loss can leave a
  partial file, which the next start deletes).
- **Turn it off** (rules and bodies together) with `hopi rules persist --off --app <id>`, or untick **Keep After Restart** in
  the viewer's Rules tab; `--on` turns it back on and `hopi rules persist` shows the state. Off
  stops writing and **does not delete** a file already saved: that file stays, unread, and turning
  saving on again replaces it with the current rules. An empty active set deletes the saved file.
  To intentionally remove every saved rule, run `hopi rules clear`
  while saving is on.
- **Hit counts start over** after a restart, and used-up `--times` rules are not kept.
- **JVM:** the file is `~/.hopi/rules/<app>/rules.json`; `-Dhopi.rulesDir=<dir>` moves it and
  `-Dhopi.rulesDir=` (empty) saves nothing.
- **Test runs:** turn it off in code, so one run never meets another's rules: `persistRules = false`
  in the plugin's `hopi { }` block or in `Hopi.start { }`. The app then reads, writes and deletes
  no rules file, and `hopi rules persist` answers that the app does not save rules.

  ```kotlin
  hopi { persistRules = false }                    // build.gradle.kts, the Gradle plugin
  Hopi.start { persistRules = false }              // code: the JVM, or iOS without the plugin
  ```
- Saving needs `Hopi.start` or the Android Gradle plugin; with the Ktor plugin alone nothing is
  saved.

From the CLI (over the bridge, like every other command):

```bash
hopi mock add --app <id> --match 'GET */users/*' --status 500 --header 'Content-Type: application/json' --body @err.json
hopi mock add --app <id> --match 'GET https://api.example.com/v1/me' --from 42     # the response of record 42
hopi mock add --app <id> --from 42                                                    # matching record 42's method and URL exactly
hopi fail add --app <id> --match 'POST */upload' --with timeout --after 30s           # also reset, unknown-host, cancel
hopi delay add --app <id> --match '* *.cdn.example.com/**' --before-response 2s
hopi edit add --app <id> --match 'GET /v1/items?page=2' --set-header 'X-Env: staging' --path /v2/items --status 503
hopi edit add --app <id> --match '*/v1/**' --host staging.example.com --allow-other-origin  # another origin: say so
hopi rules ls --app <id>                                                               # ID ON PRI HITS MATCH ACTION
hopi rules disable 3 --app <id>                                                        # enable, reset (hits), rm, clear
hopi rules set 3 --app <id> --times none --priority 5                                  # change the limit or priority
hopi rules persist --off --app <id>                                                    # --on again; no flag shows it
```

`--match` is `[METHODS ]URL-PATTERN`: `GET`, `GET|POST` or `*`, then
`[scheme://]host[:port]path[?query]`; in a host `*` matches any run (`*.example.com` is any
subdomain), in a path `*` matches one segment and `**` any number; a pattern starting with `/`
matches any host; `?page=2&debug&!trace` requires `page=2`, requires `debug` and forbids `trace`.
Every `add` also takes `--times N`, `--priority N`, `--source ktor,okhttp,urlconnection,urlsession`,
`--label`, `--query`, `--match-header 'K: glob'` and `--disabled`. `--body` is `@file`, `@-` or the
text itself (up to 1 MiB; a large one is uploaded in pieces). A part of a rule a source cannot
apply is printed as `hopi: warning: …` when it is added. `hopi list` marks a ruled record
`[delay,mock #3]`.

The [macOS viewer](#macos-viewer) has a Rules view, to mock, fail, delay or edit matching
requests and to see each rule's hits, limit, enable and remove it; right-click a request there
to mock its response. Replay (Hopi re-sending a recorded request) is
not part of the product; it is in the backlog with no priority ([`docs/ROADMAP.md`](ROADMAP.md)).

From code, for tests and debug menus, with `hopi-api`: on Android as `debugImplementation`, called
from `src/debug` ([how](#code-that-names-hopi-goes-in-srcdebug)); on iOS from Swift inside `#if DEBUG`
or from a [debug-only source folder](#ios-every-urlsession-request-automatically). With no runtime
registered every call returns `-1`, `false` or an empty list:

```kotlin
val id = HopiRules.mock("GET */users/*") {
    status = 500
    header("Content-Type", "application/json")
    body("""{"error":"boom"}""")
    delay(beforeResponse = 2.seconds)
    times = 1
}
HopiRules.fail("POST */upload", HopiFailure.Timeout)
HopiRules.edit("GET */v1/items") { request { setHeader("X-Env", "staging") }; response { status = 503 } }
HopiRules.clear()                                                      // in a test's teardown
```

Swift calls the same API as `HopiRules.shared`, inside `#if DEBUG`: only a Debug framework exports it.

A debug build's start registers the runtime behind `HopiRules` before anything else, so a rule
added before Hopi starts is dropped: its call returns `-1`, and the start writes one notice line
with the number dropped, never a match (a match can carry a secret):
`{"hopi":1,"notice":"HopiRules: 2 rules added before Hopi started were dropped (each call returned -1)"}`.
On Android the start runs before `Application.onCreate`, so only code in the `Application`
constructor, `attachBaseContext` or another content provider is that early. On iOS, call
`Hopi.shared.start()` first: a Debug binary also writes one line to the system log at the first
rule added while no runtime is registered (`HopiRules: no Hopi runtime is registered, …`), which
is also what an app that never calls the start sees. Without a runtime the
block still runs and the builder keeps what it is given (a body is copied), so a call costs that
much and nothing more. On the JVM `hopi-start`'s `Hopi.start` registers the runtime (see
[JVM](#jvm-compose-desktop-the-ktor-plugins-requests)), so a rule added before it is dropped and
counted in the start's notice, with no line at the add; a JVM process that does not call it, and a
plain Android host unit test, which runs no provider, register none, so `HopiRules` returns `-1`
there and nothing reports it.

The Ktor plugin applies rules on Android and the JVM, where its recorder records; on iOS it installs
nothing, and URLSession capture rules Ktor's Darwin engine like any session:

| | Ktor plugin (Android, JVM) | OkHttp | `HttpURLConnection` | URLSession |
| --- | --- | --- | --- | --- |
| mock, fail | yes | yes | yes | yes, except background sessions and sessions created before `start()` (`URLSession.shared` is covered) |
| delay before request | yes | yes | yes | yes (adds to the session's timeouts) |
| delay before response | yes | yes | yes | with a mock or fail only |
| edit request | yes | yes | yes | yes; a body only for `HTTPBody` and upload-from-data tasks |
| edit response | yes | yes | yes | no |

A mock or fail contacts nothing. An edited request goes
through the app's own client or session, with its TLS, certificate pins, `HostnameVerifier`, proxy
and challenge delegate. The scheme cannot change. An edit to another host or port drops
URL userinfo, the fragment, and original credential headers and query parameters, even
when display masking is disabled. Values explicitly set by the rule are kept.
The path and request body may still contain credentials or personal data. Only redirect
requests with test data to hosts you trust.
The edit is skipped on
a client that could add a credential back through an OkHttp `Authenticator`, Ktor's `Auth`,
Ktor content headers or URLSession configuration headers. The `host` must be ASCII (punycode for an internationalized name).
A mock may not set a
cookie, and no mocked or edited response enters an HTTP cache: every mock and response edit on
OkHttp and `HttpURLConnection`, and every mock on URLSession, reaches the app with
`Cache-Control: no-store` in place of any `Cache-Control` the rule or the server gave, since a
platform rule cannot see a cache above its stack (Ktor's `HttpCache` kept a platform mock after its
rule was gone), so a rule cannot exercise your app's own HTTP cache there; the Ktor plugin's
recorder does the same when its client has `HttpCache`. What a source cannot do that way is
unsupported there, and the rule says so when it is added. A mocked 3xx, 401 or 407 is not
followed by OkHttp, `HttpURLConnection` or URLSession themselves (their follow-up logic sits below
Hopi); Ktor's sits above Hopi on every source, so a Ktor client follows them. Every recorder has a
switch, `rules = false` (`hopi { network { } }`, `Hopi.start { }` on iOS and the JVM, `install(Hopi) { }`),
that keeps it from ever reading the rule state; the network tool's switch also covers the Ktor
recorder it registers, a client's `rules` only that client's requests. The app's `hello` then
tells the CLI that rules are off.

## Performance monitors: frames, hangs, CPU, memory

`hopi-perf` watches the app itself: **frames** (FPS and janky frames; iOS: main-thread stalls),
**hangs** (main-thread units of work over a threshold, 250 ms by default, with the main thread's
stack), **CPU** (the process, Hopi's own share, and per thread while a viewer shows the list) and
**memory** (heaps, resident memory, GC counts, the OS's trim and memory-warning signals). Every
monitor is off by default and opt-in on its own. A monitor that is off has no thread, no
listener, no timer and no monitor class loaded (perf's start creates only the controller, a
backend that forwards to the monitors, and the model, whose rings are allocated at their first
write); one that is on states its cost in
[`docs/design/perf-monitors.md`](design/perf-monitors.md) ("Performance budget", with what is
measured so far under "As built"). Nothing is persisted or sent anywhere: the data lives in
bounded rings in memory.

Android, with the `io.github.felipekoga.hopi` plugin: declare
`debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.4.1")` and the plugin lists perf's
tool in debug builds, which registers the monitors, so the CLI, the macOS viewer and `HopiPerf`
can start them with no other code; without it `HopiPerf` does nothing, since only
perf's tool registers its runtime. `perf { }` holds the monitors' settings only. `autoStart`
starts some at launch; its
`HopiMonitor` is the plugin's type, which a Kotlin build script does not import by default
(`autoStart(HopiMonitor.Hangs)` fails with "Unresolved reference 'HopiMonitor'" without the
import):

```kotlin
import dev.koga.hopi.gradle.HopiMonitor   // first in the build script, before plugins { }

hopi {
    perf {
        autoStart(HopiMonitor.Hangs)   // default: none
        hangThresholdMs = 250          // 100..10 000
        hangHeartbeat = false          // true: keep another tool's Looper printer (wakes main and the watchdog 8x/s each while idle)
        remoteControl = true           // false: refuse the bridge's perf starts and stops (reads still work)
    }
}
```

iOS: `Hopi.shared.start()` (see [iOS](#ios-every-urlsession-request-automatically)) registers
the monitors, none started, only when the shared module declares
`debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.4.1")`, as on Android, so the CLI, the macOS viewer and `HopiPerf` can start them with no other code
(`perf { remoteControl = false }` refuses the bridge's starts and stops); with it,
`xcrun simctl launch booted <bundle id> -hopiPerf frames,hangs` starts monitors at launch.

To start, stop or label monitors from code, use `hopi-api`, as for `HopiRules` and with the same
placement: `debugImplementation` and `src/debug` on Android, `#if DEBUG` in Swift, where the Debug
framework exports it. Never name `hopi-perf` in code:

```kotlin
HopiPerf.start { hangs = true; frames = true }         // starts monitors from code
HopiPerf.start { sampleIntervalMs = 500 }              // changes only what the block sets
HopiPerf.screen("Checkout")                            // labels the janky frames and hangs that follow
HopiPerf.stop()
```

Every call does nothing until the start registers the runtime:
`HopiPerf` never creates the runtime itself. A `start` made before then is dropped and counted; the
start that registers the runtime writes one notice line with the count, under perf's log (logcat
tag `HopiPerf`, os_log category `perf`), not under `Hopi` like the rules' one, and an iOS Debug
binary also writes one line at the first dropped start, in case `Hopi.shared.start()` (or
the `hopi-perf` declaration) is missing. `screen` keeps its last label for a runtime that
registers later. A block applies only what it sets: a setting left unset keeps the value in force (the plugin's
`perf { }`, a remote `hopi perf start --hang-ms`), and an out-of-range value writes a notice and
starts nothing. The agent bridge and the summary log are the start's settings (`hopi { }`,
`Hopi.start { }`), and `summaryLog = false` there also silences perf's log lines (its notices
are always written); remote control is perf's own, set at start only
(`perf { remoteControl }`, `perfRemoteControl`). A start with invalid caps registers nothing, so
`HopiPerf` stays inert until a valid start runs. On the JVM `Hopi.start` registers it unless its
`perf` is false (CPU and memory only), with perf's log lines on stderr; a JVM process that does not
call it registers none.

From an agent or a terminal (the app's bridge, as for the requests):

```bash
hopi perf start --app <id> --hangs --frames        # held for 10 minutes (--for 30m, --no-expiry)
hopi perf status --app <id>
hopi perf snapshot --app <id> --json [--threads]    # summaries, series, recent events
hopi perf tail --app <id> --json --samples --start hangs   # live; the monitors stop when it ends
hopi hangs --app <id>                               # every hang held, with full stacks
hopi perf stop --app <id>
```

The log needs nothing: `adb logcat -s HopiPerf:I -v raw` (iOS: os_log category `perf`) gives one
line per hang and per second with janky frames, a `sample` line every 10 s while CPU or memory
runs, at most 5 lines per second:

```json
{"hopi":1,"perf":"hang","seq":12,"state":"ongoing","ms":250,"screen":"PerfLab","stack":["java.lang.Thread.sleep(Native Method)","…","dev.koga.hopi.sample.PerfLab.hang(PerfLab.kt:76)","…"]}
{"hopi":1,"perf":"hang","seq":12,"state":"ended","ms":1003}
```

On Android a hang is seen in any main-thread message and in input to an activity's window; input
to a dialog's, bottom sheet's or popup's own window is not bracketed (no public API reaches it), so
a click that blocks there is caught only with `hangHeartbeat = true` (`perf.status` says
`"inputWindows":"activities only"`).

The [macOS viewer](#macos-viewer) has a Performance view: CPU, memory, frames per second and
janky frames as live charts, and hangs, janky frames, stalls and memory signals with their
stacks. Monitors started there stop when the viewer leaves.

The sample's perf lab injects known jank, hangs, CPU burn and allocations and checks Hopi's record
against them; see [Sample app](#sample-app) and `benchmark/perf/`.

## Accessibility audit

Checks the screen in front against what a screen reader would get. Android 14 (API 34) or newer,
and iOS; debug builds only. Add the runtime beside `hopi-network`, in the Android app module or in
the KMP module that builds the iOS framework.

```kotlin
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-a11y:0.4.1")
}
```

On iOS, `Hopi.shared.start()` starts it; nothing else changes in Swift.

Then, with the app in the foreground:

```bash
hopi a11y --app <id>            # findings on this screen; --json for one line
hopi a11y tree --app <id>       # the platform accessibility tree
```

| Finding | Means |
| --- | --- |
| `missingLabel` | something clickable has no text and no content description |
| `unlabeledInput` | a text field has no hint, description or label |
| `touchTarget` | clickable and under 48 x 48 dp, 44 x 44 pt on iOS (a warning; a `TouchDelegate` counts) |
| `focusOrder` | a screen reader reaches controls in an order that runs against the screen (a warning) |

The macOS viewer's Accessibility view (⌘5) shows the findings next to the tree. A view's id is shown
when the app set one (the resource id on Android; `accessibilityIdentifier`, or a Compose `testTag`,
on iOS), to find it in the code.

Keep in mind:
- A large screen is cut at 2 s or 2,000 nodes and says `truncated`; on a phone expect that from
  roughly 50 nodes. Treat it as a partial audit: `focusOrder` is not judged where the walk was cut.
- A reply with `unread` is partial too: the screen changed while it was read. Run it again.
- Android: dialogs and popups are not read. iOS reads every window, alerts included.
- Compose on Android reports small clickables as 48 dp, so it rarely shows a `touchTarget` finding.
- On Android Compose screens, turn TalkBack on before trusting a `focusOrder` warning.
- iOS: nothing inside a hidden view, or one with `accessibilityElementsHidden`, is read. With
  VoiceOver off, SwiftUI may publish only part of its tree (iOS 18.2 shows none of SwiftUI's own
  controls; 27.0 shows them all; UIKit and Compose are read on both); the CLI
  and the viewer say so. SwiftUI reports a button's tappable size, which is its label's, not its
  `.frame`'s.

The sample app has screens with known faults:
`adb shell am start -S -n dev.koga.hopi.sample/.MainActivity --es a11y native` (or `compose`, `large`);
on iOS, `xcrun simctl launch booted dev.koga.hopi.sample -a11y uikit` (or `swiftui`).
Design and measured cost: [accessibility-audit.md](design/accessibility-audit.md).

## Analytics events

### Track an event from commonMain

Apply the [0.4.1 plugin](#install) to the Android app and the KMP module that builds the iOS
framework. Add `hopi-track` to the shared source set and enable `hopi-analytics` in both modules.

```kotlin
// shared/build.gradle.kts
kotlin {
    sourceSets.commonMain.dependencies {
        implementation("io.github.felipekoga.hopi:hopi-track:0.4.1")
    }
}
```

```kotlin
// Both shared/build.gradle.kts and androidApp/build.gradle.kts
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.4.1")
}
hopi { analytics { enabled.set(true) } }
```

Android starts automatically. On iOS [start once in Debug Kotlin](#start-ios-from-kotlin)
before the first event. Call Hopi in your existing service after checking consent.

```kotlin
import dev.koga.hopi.analytics.HopiAnalytics

HopiAnalytics.track(name, params)
```

You can also call `HopiAnalytics.track(name)` with no parameters. Both calls work in the
[same Kotlin code](../compat/dispatcher/README.md) for Debug and Release. The plugin
substitutes `hopi-api` for `hopi-track` in instrumented Debug builds. Release keeps the two
empty methods from `hopi-track`. Kotlin evaluates arguments before the call, so reuse the
map already sent to the other providers.

In Debug, `hopi events` and the viewer show provider `app`. Only send data safe to share with
both. Hopi reads up to 32 top-level scalar values in map order, with keys of 1–64 characters.
The scan visits up to 256 entries and checks a 10 ms budget between entries. Nested values,
unsupported types and truncation mark the event `partial`. Known credentials and fields named by
`redactHeaders` or `redactQueryParameters` stay masked even with `unsafeDisableRedaction()`.
These calls skip summary logs. Pick one capture path per event to avoid duplicates.

### Register a Kotlin destination

Use this when your service already distributes events to multiple analytics providers. Keep the
app's consent check before that distribution. Add Hopi once in the Debug configuration of the
service. Existing event calls and production providers stay unchanged.

```kotlin
// Android application and iOS framework modules, with the Hopi plugin applied
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.4.1")
    // Android application only. The plugin provides this for iOS Debug.
    debugImplementation("io.github.felipekoga.hopi:hopi-api:0.4.1")
}
hopi { analytics { enabled.set(true) } }
```

```kotlin
// Kotlin source shared by the two Debug builds
import dev.koga.hopi.analytics.HopiAnalytics

analytics.addDestination(HopiAnalytics.destination("value", "currency"))
```

`addDestination` is your service's registration method. The returned callback accepts
`(String, Map<String, Any?>)`. For a typed service, create the callback once and pass
the event name and approved fields from your existing event adapter. No new interface is needed.

Android starts Hopi before the app. On iOS [start Hopi from Kotlin](#start-ios-from-kotlin)
before registration and before the first event. Use `HopiAnalytics.isActive` if the same
Debug code must also run with analytics disabled. The
callback belongs in Debug-only sources. Only the two provider-free `track` overloads are
available from `hopi-track` in `commonMain`.

Run `hopi events` or open Events in the macOS viewer. Each invocation produces one event with
provider `app`. Two identical purchases remain separate. An event shows the arguments received
by this destination and cannot confirm delivery to another SDK. Enabling Firebase capture or
calling `track` for the same flow can duplicate the event.

Use static event names without personal data. With no keys, the destination records only the
name. Choose up to 32 distinct, top-level scalar keys matching `[A-Za-z_][A-Za-z0-9_.-]{0,63}`.
Nested values are omitted. The runtime scans at most 256 entries, checking a 10 ms budget
between entries. Interrupted scans and unsupported values mark the event `partial`. Credential
keys and fields configured with `redactHeaders` or `redactQueryParameters` stay masked even with
`unsafeDisableRedaction()`. These events never go to the device summary log.

### Firebase Analytics on Android and iOS

Keep your existing Firebase calls. Apply the Hopi plugin in the Android application module
and in the KMP module that builds the iOS framework. In each module, add the following.

```kotlin
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.4.1")
}

hopi {
    analytics { firebase.set(true) }
}
```

Android starts automatically. On iOS, [start Hopi from Kotlin](#start-ios-from-kotlin)
before the first event. If the app already starts Hopi in Swift, keep that single startup call. You can keep
`FirebaseAnalytics.logEvent(name, bundle)` and Swift's `Analytics.logEvent(_:parameters:)`
in your normal app code. No Hopi import, wrapper or Release stub is needed there.

- Android shows direct calls in the main process after Hopi starts, including calls from
  dependencies. It skips reflective calls and classes matching `network.excludeClasses`,
  which applies to all Android instrumentation.
- On iOS Hopi observes the public Objective-C method on `FIRAnalytics` for the rest of the process.
  Calls from Swift or KMP that reach that method are covered. If another library also replaces
  that method, verify both in your debug app.
- The provider is `firebase`. Hopi records the arguments at the call, even if Firebase collection
  is disabled. SDK-generated events, default parameters added later and delivery status are
  outside its scope. Only enable this with data you can inspect locally.
- Capture is off by default. Remove `firebase.set(true)` to stop observing Firebase.
  Setting `enabled.set(false)` disables all analytics capture. Rebuild and restart the app.
  Keep just one capture path per event to avoid duplicates.

The [integration apps](../compat/firebase/README.md) exercise both SDKs without a Firebase project.

### Other providers and custom events

Set `hopi { analytics { enabled.set(true) } }` with the same runtime to enable manual capture
alone. Add `hopi-api` as a `debugImplementation` on Android. Call the following from
`src/debug`, a [Debug-only iOS source](#start-ios-from-kotlin) or a test.

```kotlin
import dev.koga.hopi.analytics.HopiAnalytics

HopiAnalytics.track("my_provider", name, params, extras = mapOf("screen" to screen))
```

Keep this provider-specific overload out of `src/main` and `commonMain`. On the JVM, set `analytics = true`
in `Hopi.start { }`.

### Inspect events

```bash
hopi timeline --source analytics --app <id>  # event names and providers, no parameters
hopi events --app <id>                 # the newest events with parameters
hopi events tail --app <id>            # live
hopi events get 12 --app <id>          # one event, a param per line
hopi events clear --app <id>
```

The macOS viewer (Events, ⌘3) and `hopi events` read the same events from the app. With summary
logging enabled, explicit provider and Firebase events also appear in the device log (tag
`HopiAnalytics`, iOS category `analytics`). Shared `track` calls and Kotlin destinations skip the log.

> [!WARNING]
> By default Hopi masks recognized credential keys. Other values, including personal data, can
> reach both the viewer and the CLI. For example, selecting `email` exposes its value to both.
> Keep personal data out of provider and event names. For agents, start with the timeline and
> filter any detailed output locally before sharing it.

Limits and measured cost: [analytics-debugger.md](design/analytics-debugger.md).

## Session diagnostics

For local agents, select the same debug target as for `timeline`. Read one JSON object on
stdout on exit 0. Check coverage before interpreting zero counts. To inspect HTTP 5xx
responses observed on a JVM bridge, use Bash or Zsh and propagate CLI failures.

```bash
set -o pipefail
hopi diagnose --json --bridge-file "$BRIDGE_FILE" |
  jq 'select(.version == 1) | {coverage: .network.coverage, failures: .network.http5xx}'
```

Version 1 returns `type: "diagnose"`, inclusive epoch millisecond bounds `fromMs` and `toMs`,
and two sources. The five-minute window ends at the newest usable request start or log time
in either page, even if old. Both bounds are null with no usable rows. Clock changes can
shift the window. Nearby records do not establish causality.

* `network` counts `http4xx`, `http5xx`, `transport` (state `failed`, possibly also an HTTP
  response) and `pending` (still open and started within the window). Use
  `hopi list --status pending` to check older retained requests.
  `logs.errorLog` counts ERROR and FATAL. Each group includes `count`,
  `referencesTruncated` and up to five `references` by descending time then descending
  numeric ID. Verify a network `id` with `hopi get ID --headers-only` or a log `seq` with `hopi logs get SEQ`
  on the same session before eviction. Those separate commands can expose content.
* HTTP counts include simulated responses. In each network group, `ruleCount` counts
  requests marked with a rule, including those beyond the five references. For example,
  a 503 with `"rule":3,"applied":"delay,mock"` in its reference points to a delayed mock.
  Check these marks before attributing a failure to a server. A rule ID alone leaves the
  action unknown. Older clients may omit these fields and older apps may omit rule marks.
* To check a specific action, run `hopi mark` before it and `hopi wait --since ID` after it.
  If the wait times out, use `hopi list --since ID --status 4xx,5xx,failed,pending`.
* `coverage` is `available` for an observed page without known gaps, including empty pages.
  `partial` flags skipped rows (including legacy requests without start times), missing
  counters, count discrepancies, drops, log evictions or truncation. `scanned` includes
  `skipped` rows. `inWindow` counts usable rows inside the interval. `truncated` flags a
  full page or a reported size larger than the page. `dropped` and `evicted` are source
  counters outside the time filter, null when unknown (including network eviction).
  Without advertised logs, `logs` contains only `coverage: "unavailable"`.
* One verified connection reads the first 10,000 retained rows per source at most, oldest
  first. Concurrent changes or earlier evictions can leave gaps. There is no new capture,
  analytics lookup, text filter or external service. Only target flags and `--json` apply.
  Command failures produce one object on stderr with `type: "error"`, `version`, `exit`
  and `code`. Usage errors add a fixed `hint` without app names,
  arguments or private error text. Treat failed reads as unknown.

## Session timeline

Open **Timeline** (⌘4) in the macOS viewer or run a snapshot against one debug app.

```bash
hopi timeline --app <id> --json
hopi timeline --source network,log --grep checkout --limit 10 --json
```

The CLI prints one JSON object per row, for example
`{"time":1700000000000,"source":"network","id":7,"summary":"GET 200"}`.
Use the ID in the same session with `hopi get`, `hopi logs get` or `hopi events get`.
The summary shows the HTTP method and available status, log level or analytics provider and
event name. Names can contain app data. Messages, URLs, headers, bodies and event values stay
out of this output. The viewer retains its existing detail and export controls.

Choose any combination of `log`, `network` and `analytics` with `--source`. In both text and JSON,
`--grep` matches a case-insensitive substring of the displayed `summary` only. For example,
`--grep POST` matches the method and `--grep warn` matches the log level. It never searches
hidden fields such as tags, messages, URLs, parameters or extras. A match on those fields could
reveal a secret through repeated queries. Keep sensitive data out of provider and event names,
which are visible and searchable. The viewer keeps its existing search across tags, messages,
methods, URLs, providers, names and event values.
The CLI returns the newest matches (default 20, maximum 10,000), oldest first. Times are epoch
milliseconds, using request start time. Ties follow the source order above, then numeric ID.
Proximity alone cannot explain why an event happened. Each source has limited history and the
reads are sequential. Unavailable logs or analytics are reported on stderr with `--json`.
Requests without start times on older bridges are skipped. No source is enabled by this view.

## Logs

View your app's log lines next to requests and analytics events in debug builds. Logs are off by
default. Add the runtime and enable logging in your debug build.

```kotlin
hopi {
    logs { enabled.set(true) }
}

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-logs:0.4.1")
}
```

A JVM app turns it on with `logs = true` in `Hopi.start { }`.

What Hopi reads by itself: this process's logcat on Android (`Log`, `println`, uncaught
exceptions), standard output and error on the JVM, standard output on iOS (`println`, `print`).
Not `os_log` or `NSLog`. For those, or a logging library's writer, call `HopiLogs.log`, from
`hopi-api` and so from debug-only code, like `HopiAnalytics` above:

```kotlin
HopiLogs.log(HopiLogLevel.WARN, "Checkout", "payment retry", error)
```

On Android, do not pass to it what you also write to logcat: it would show twice.

```bash
hopi logs --app <id> --level warn          # the newest lines; --tag, --grep, --json
hopi logs tail --app <id> --duration 30s   # what is logged from now on
hopi logs get 12 --app <id>                # one line whole
hopi logs clear --app <id>
```

In the macOS viewer (Timeline, ⌘4) each level has its colour, requests and analytics events sit between
the lines by time, and you can filter, search, follow, read the JSON inside a message and export
what is shown.

> [!WARNING]
> Redaction of free text is a best effort. Hopi masks known credentials, configured header
> and query keys, and credentials in recognized URLs. A credential header can hide the rest
> of its line. JVM and iOS stream capture drops the rest of a line after 16 KiB.
> Logcat and the console keep the original line. Use synthetic data and leave
> log capture off when the app can log personal information.

Limits and measured cost: [logs-viewer.md](design/logs-viewer.md).

## Measured performance

Measured so far (the methods and caveats are in the architecture doc). Physical devices have not
been measured yet. In a row, "noop" is the control build of its date, the same app linking the
noop twins, which recorded nothing; the runtime-split plan removed them (2026-10-28 and 29), and
the benchmark scripts call that arm, the build with no runtime, `nohopi` since 2026-10-30.

| What | Result |
| --- | --- |
| Row model for 500 transactions, JVM, median of 41 runs (2026-10-23) | build all rows 0.45 ms, one transaction changed 0.021 ms, search plus filter 0.124 ms |
| Giant bodies, detail view formatting off the main thread, 16 MB, JVM (2026-10-23) | minified 60 ms, 4.4x allocated (was 69 ms, 8.1x); truncated 13 ms (was 57 ms); 16 MB on one line 2–5 ms to split (was 1.6 s, quadratic) |
| Giant bodies, detail screen main thread, 1 / 8 / 16 MB body, headless (2026-10-23) | first frame 6–12 ms; scroll frames median 0.4–0.7 ms, p95 3.7–6 ms, max 7 ms, at every size |
| Copy cURL of a 16 MB request body, JVM (2026-10-23) | 0.4–1 ms, 0.05–0.15x the body (was 9–25 ms, 4–10x), cut inside a closed quote with a warning line |
| Giant bodies, bridge `get` of a 16 MB body (2026-10-23) | 1.0x an ASCII body allocated in the app (was 7.9x), transient 18 MB (was 80–130 MB); CJK/emoji 3.3x, base64 2.7x |
| A tail client that stops reading (2026-10-23) | holds body-free events only (was up to ~2,400 full snapshots, 600 MB at the default cap) |
| The Compose Desktop viewer (removed 2026-11-07) connected to an idle app, JVM bridge in-process (2026-10-23) | the app's 5 bridge threads (accept, a reader and a writer per connection) 0 ns CPU over 3 s; exactly 2 connections |
| The Compose Desktop viewer connected to the sample, Android emulator (API 35, 2026-10-23) | Hopi's 5 threads 0 CPU ticks over 60 s idle; 2 connections on the app side, never more through a force-stop, a relaunch and an adb server reset; 500 `POST /items` through the Ktor plugin while the recorder lived inside it, 2660 to 2781 ms connected, 2526 to 2704 ms disconnected |
| Release APK of the sample, before 0.3.0, whose contract is no Hopi module | 32 Hopi classes, all of `hopi-api` and `hopi-ktor`; no runtime type defined or referenced and no Hopi manifest component, whatever `-Phopi.enabled` says (2026-10-29, `verifyReleaseHasNoRuntime`). Dated history: 12 Hopi classes (the noop twins) and 0 from `hopi-core` without the flag, 345 and 97 with it, before the Gradle plugin (2026-10-23); 13 noop classes with it, whatever the flag (2026-10-24) |
| Automatic Android capture, emulator (API 35), debuggable builds, small loopback GET | +22.5 to +24 µs of the calling thread's CPU and +12 to +27 µs median wall per request against the noop build (2026-10-27, after the bug fixes, medians of 8 rounds; +85 to +95 µs and +350 to +390 µs at the first measurement, 2026-10-24) (`benchmark/android-capture/`) |
| Performance monitors, emulator (API 35, debug build), perf lab against outside references | 28 of 28 checks: 30 frames blocked 50 or 100 ms are 31 janky each (gfxinfo 29 to 30); hangs of 300 ms to 3 s and a 600 ms spin inside a Compose `onClick` caught once each within 0 to 5 ms, with stacks naming the lab's function; 2 burning threads 198 % (`/proc` 199 %); 64 MB heap and native allocations +64 MB; three trim levels. Rerun 2026-10-26 after the stage 5 fixes: 28 of 28 again; iPhone 17 simulator 21 of 21 (a 300 ms hang reads 300 to 302 ms on fresh installs, once Hopi names stacks only after the hang ended). Android again 28 of 28 on 2026-10-27, after the bug fixes; iOS not rerun |
| Performance monitors' cost, emulator, 10 000 main-thread messages per run, 9 runs per arm (2026-10-25 to 27) | nothing started = noop (0 CPU, 0 wakes over 60 s idle); frames +0; hangs (Looper printer) +6.2 to +6.5 µs per message, +29 µs per `Dispatchers.Main` resume, 0 idle; hangs on the heartbeat +0 per message, 7.8 to 7.9 wakes/s idle on each of its two threads, 16 in all (8 in all before its cadence fix); CPU and memory 1 wake per second, about 1.0 ms CPU per sample (`schedstat`, a debuggable app runs it interpreted); all four on and idle +0.10 % of one core; iOS simulator: hangs +4.8 context switches/s (one per main run-loop wake, which wakes 6.6/s in the noop build too), all four +6 (`benchmark/perf/`) |

Dated history: these rows were measured on 2026-10-23 on what the runtime-split plan replaced, the
in-app UI (the launcher, the inspector screen and its detail on a device), removed on 2026-10-28,
and the Ktor plugin while the recorder lived inside it, until 2026-10-29 (since then `hopi-network`
holds the recorder, and the thin plugin calls it through hooks). They stay as its record. On the
devices, the first idle and the 300 KB body figures were taken with the earlier, Android-only
version of the sample, the others in the phase 3 device acceptance.

| What | Result |
| --- | --- |
| Added latency per request, JVM benchmark against `ktor-client-mock`, 1 KB JSON response (`HopiOverheadBenchmark`, 20 000 requests per arm, with the recorder inside the plugin; now opt-in via `:hopi-network:jvmOverheadBenchmark` through the thin plugin's hooks) | median +8.4 µs (p95 +10.4 µs) with `Content-Length`, +4.7 µs (p95 +10.1 µs) chunked; budget < 50 µs |
| Idle, Android emulator (API 35), launcher on screen, 6 transactions stored | 0 frames over 10 s (`dumpsys gfxinfo`), 0 CPU ticks over 10 s (`/proc/<pid>/stat`) |
| Idle, inspector screen open | 0 frames over 5 s |
| Idle 60 s, launcher on screen, real vs noop build (emulator) | 0 CPU ticks for both after ART's post-install work; Hopi's bridge thread 0 ticks; 0 frames |
| Idle, iPhone 16 simulator (iOS 18.2), Debug (real) vs Release (noop) | 0.18–0.19 s vs 0.11 s CPU per minute, both near 0 %; Hopi's bridge thread 0 |
| Scrolling 500 transactions vs the app's own 1005-row list, emulator with `-gpu host` | 0.96 % vs 0.79 % janky frames, both p90 21 ms, p95 22 ms (the emulator's GPU path alone is 14–15 ms); inspector UI thread p95 3.5 ms |
| The same on the default headless renderer (SwiftShader), the build of that day, 6 rounds | inspector 1–6.2 % janky, GPU p50 17 ms, UI thread p50 1.9–4.0 ms, p95 6–13 ms; the app's list 21–27 % janky, UI p95 15–18 ms. The app is no longer drawn under the open screen (overdraw 1x instead of 2x–4x) |
| Opening the screen / a detail / the Response tab of a 256 KB JSON body (emulator) | 284–335 ms / 267–317 ms (both include the 200 ms transition) / 41–77 ms |
| Scrolling a 300 KB JSON response body on the emulator | 92 frames, 8.7 % janky, 26 ms at p50, 89 ms at p99 (debug build without R8 on a headless emulator: a rough upper bound, not a device number) |
| Giant bodies, JVM (`*GiantBodyBenchmark`, opt-in), app's request with the default 256 KB cap, 50 MB response, MockEngine and a real socket | no measurable added time, +0.3 MB allocated, the same as for 1 MB |
| The same with an 8 or 16 MB cap | 1x the cap extra with a `Content-Length` (was 2x: the buffer grew by doubling), about 2x chunked, of which the app's reader pays 1x (the capture grows in blocks; the join runs off the reader); independent of the body |
| App's request + parse on the emulator (API 35, debug build, warm), real vs noop, Content-Length / chunked, median of 3 paired rounds | 1 MB +1.0% / +9.1% (fetch -0.3 / +4.0 ms; with the old pump +5.7% / +12.6%, fetch +5.3 / +9.3 ms); 5 MB -1.6% / +0.5% (pump +4.0% / +4.9%); noop against noop spreads up to 11% at 1 MB, so most of this is noise; a 1-byte-cap control shows the same chunked 1 MB fetch gap, so the capture itself is not measurable |
| 8 MB JSON detail on the emulator (8 MB cap, pretty-printed), old vs new build | settle 600–768 vs 569–771 ms; Java heap peak while opening 68.7 vs 56.4 MB; main-thread frame gap at most 67 ms (frame ticker on) |
| 16 MB JSON detail, 16 MB cap and 32 MB store, default 192 MB heap | Android: settles in 1.0–1.2 s, Java heap peak 84 MB, no OOM; iOS simulator: frame gaps at most 77 ms |

## Sample app

`sample/` is a Compose Multiplatform app (a small shop: item list, detail, a form that POSTs, and a
diagnostics tab that fires one request of every kind the inspector handles) for Android and iOS.

```bash
python3 sample/devserver/devserver.py           # dev server on 127.0.0.1:8765

# Android (emulator): the sample declares the runtimes as debugImplementation
./gradlew :sample:androidApp:installDebug
adb reverse tcp:8765 tcp:8765
# the rules self-test on the Ktor plugin, Ktor's OkHttp engine, and the fake SDK's OkHttp and
# HttpURLConnection, then a pinned client; one {"rules":…} line per scenario under HopiSample
adb shell am start -n dev.koga.hopi.sample/.MainActivity --es rulesVerify all
# requests tagged rv=host-<target> for rules you add yourself, then e.g.
#   hopi mock add --app dev.koga.hopi.sample --match 'GET /json?rv=host-sdk-okhttp' --status 418
adb shell am start -n dev.koga.hopi.sample/.MainActivity --es rulesTargets all
# the perf lab (no dev server needed): starts every monitor, injects jank, hangs, a dialog, CPU burn
# and allocations, one {"perfLab":…} line each; verify.py also taps the click-burn button and
# checks Hopi's record against the injections and its own references (gfxinfo, /proc, meminfo)
adb shell am start -n dev.koga.hopi.sample/.MainActivity --es perfVerify all
python3 benchmark/perf/verify.py build/evidence/perf
# the monitors' overhead: main-thread message cost per arm (bench.py) and idle CPU and wakes (idle.py)
python3 benchmark/perf/bench.py build/evidence/perf --arms off=none,hangs=hangs,all=all
python3 benchmark/perf/idle.py --arms off=none,all=all

# iOS simulator: Xcode's Debug configuration is the Debug build (the io.github.felipekoga.hopi plugin reads it);
# a Debug app without Hopi, the benchmarks' nohopi arm: that framework declares no Hopi, so NO_HOPI
# (the sample's own condition) compiles out the Swift calls. Add to the xcodebuild line below:
#   SAMPLE_GRADLE_ARGS=-Phopi.enabled=false 'SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG NO_HOPI'
open sample/iosApp/iosApp.xcodeproj             # or:
xcodebuild -project sample/iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug \
  -destination 'platform=iOS Simulator,name=iPhone 17' build
# a pure-Swift "third-party SDK" making URLSession requests at launch, recorded with no setup
xcrun simctl launch booted dev.koga.hopi.sample -thirdPartySDK
# the rules self-test: every action on every URLSession shape and on Ktor Darwin, then a pinned
# session (also the "Rules self-test" button of the diagnostics tab)
xcrun simctl launch --console-pty booted dev.koga.hopi.sample -verifyRules
# the perf lab (the click burn is a button to tap yourself), and its check
xcrun simctl launch --console-pty booted dev.koga.hopi.sample -verifyPerf
python3 benchmark/perf/verify.py build/evidence/perf --platform ios
# the Swift async/await capture tests (starts the dev server itself)
# If 8765 is busy, set HOPI_CAPTURE_TEST_PORT to a free loopback port.
sample/iosApp/scripts/capture-swift-test.sh 'platform=iOS Simulator,name=iPhone 17'

# The sample omits hopi-track, so its Release binaries must contain no Hopi module.
# compat/dispatcher/check.sh separately checks apps that use hopi-track.
./gradlew :sample:androidApp:verifyReleaseHasNoRuntime
./gradlew :sample:shared:verifyIosReleaseExcludesCapture
# the iOS check's positive control, on the Debug framework: every Hopi symbol it looks for is there
./gradlew :sample:shared:verifyIosDebugIncludesCapture -Phopi.enabled=true
# the guard itself: this one must FAIL, since the property gives Hopi to a Release link
./gradlew :sample:shared:linkReleaseFrameworkIosSimulatorArm64 -Phopi.enabled=true
```

The Debug app launches on both simulators, the iPhone 17 (iOS 27.0) and the iPhone 16 (iOS 18.2):
an earlier Xcode 27.1 build aborted in dyld on iOS 18.2 (a CoreGraphics symbol iOS 18.2 lacks), and
the current build no longer does, since the app target weak-links CoreGraphics and libresolv (see
[iOS](#ios-every-urlsession-request-automatically); perf lab run on the iPhone 16, 2026-10-26).

## Troubleshooting

Each symptom points at the section that covers it.

- **The CLI or the macOS viewer finds no app** (the CLI exits with 2, not reachable): the app
  serves them over its bridge, which needs a debug build with a runtime (on Android,
  `hopi-network` or `hopi-perf` declared as `debugImplementation`) and `agentBridge` left on (the
  default). See
  [Log stream and CLI](#log-stream-and-cli-for-ai-agents).
- **A rule command exits with 4**: rules are off or absent in the app's Hopi (`rules = false`). See
  [Rules](#rules-mock-fail-delay-edit).
- **A release build fails in `hopiReleaseGuard<Variant>` or the iOS release guard**: it resolves a
  Hopi module, `hopi-api` and `hopi-ktor` included, named by a module, yours or a library's, or
  carried inside a JAR, AAR or klib; the message names each with what brings it and the fix.
  There is no opt-out. See
  [the Android guard](#the-android-release-guard),
  [iOS](#ios-every-urlsession-request-automatically) and
  [What reaches a release build](#what-reaches-a-release-build).
- **A release build does not compile, with an unresolved `dev.koga.hopi` import**: code in `src/main`
  or `commonMain` names Hopi. Move it to debug-only code. See
  [Code that names Hopi goes in `src/debug`](#code-that-names-hopi-goes-in-srcdebug) and, for shared
  code, [The Ktor plugin](#the-ktor-plugin).
- **Swift cannot find `Hopi` (or `HopiRules`) in scope**: this framework was built without Hopi. In
  Release, put the call inside `#if DEBUG`. In Debug, the Gradle side chose no Hopi (no runtime
  declared, `-Phopi.enabled=false`, `hopi { enabled = false }`, or a custom configuration without
  `KOTLIN_FRAMEWORK_BUILD_TYPE=debug`). See [iOS](#ios-every-urlsession-request-automatically).
- **A `HopiRules` call returns `-1`, or the start's notice counts dropped rules**: no runtime was
  registered yet. The rule was added before Hopi started (on iOS, call `Hopi.shared.start()`
  first; on the JVM, `Hopi.start`), or nothing starts one: a plain Android host
  unit test, an app that never calls the start. See [Rules](#rules-mock-fail-delay-edit).
- **`HopiPerf` does nothing**: the monitors need their runtime (`debugImplementation` of
  `hopi-perf`, in the Android app module or the KMP shared module) and a debug build's start, and a `start` made before then is dropped and counted. See
  [Performance monitors](#performance-monitors-frames-hangs-cpu-memory).
- **`autoStart(HopiMonitor.Hangs)` fails with "Unresolved reference 'HopiMonitor'"**: add
  `import dev.koga.hopi.gradle.HopiMonitor` first in the build script. See
  [Performance monitors](#performance-monitors-frames-hangs-cpu-memory).
- **A Ktor client is not recorded on the JVM, or loses its redaction lists on Android**: it was
  built before Hopi's start; the plugin reads the recorder once, when the client is built. See
  [The Ktor plugin](#the-ktor-plugin).
- **iOS requests made at launch are missing**: tasks resumed before `Hopi.shared.start()` are
  not recorded; call it before anything else, SDK initialisation included. See
  [iOS](#ios-every-urlsession-request-automatically).
- **The iOS Debug app aborts in dyld before `main` on an older iOS**: weak-link the library dyld
  names in the app target's `OTHER_LDFLAGS`. See [iOS](#ios-every-urlsession-request-automatically).
- **The build script cannot assign `enabled = true`** (Gradle before 8.2): write
  `enabled.set(true)`. See [Requirements](#requirements).
- **A KMP module's build stops with the plugin's message**: the Kotlin Gradle plugin is older than
  2.2.0, or the plugin cannot see the Kotlin plugin's classes; declare both, and AGP, in one
  `plugins { }`. See [Requirements](#requirements).
- **A minified build warns "An error occurred when parsing kotlin metadata"**, or AGP 8.0's lint
  prints `e: … incompatible version of Kotlin`: R8 below 8.10.21 and AGP 8.0's lint; both builds go
  on. See [Requirements](#requirements).
- **A build with `mavenLocal()` resolves an artifact Hopi no longer publishes** (a `-noop` twin,
  `hopi-rules`, `hopi-android`, `hopi-urlsession`, `hopi-ui`): remove it from your build scripts.
  See [Coming from an earlier 0.1.0 build](#coming-from-an-earlier-010-build).

## Upgrading from 0.2.0

Moving from 0.2.0 to 0.4.1 breaks source and build compatibility on Android and iOS.
The [0.2.0 guards](design/production-isolation.md) allowed `hopi-api`, `hopi-ktor` and an empty
iOS entry point in Release. In 0.4.1, the only permitted Hopi dependency in a mobile release
is the optional [`hopi-track` module](#track-an-event-from-commonmain).

- Use 0.4.1 for the plugin, every Hopi artifact and the CLI.
- **Android dependencies:** `hopi-api` and `hopi-ktor` from `implementation` (or a library's `api`) to
  `debugImplementation`, like the runtimes. Remove local AAR or JAR copies of Hopi from release.
- **Android code:** move existing `dev.koga.hopi` imports and `install(Hopi)` to `src/debug`, with a
  counterpart without Hopi in `src/release`. A debuggable `release` build type is now an error
  ([recipe](#code-that-names-hopi-goes-in-srcdebug), [Ktor](#the-ktor-plugin)).
- **KMP shared module:** remove `hopi-api` and `hopi-ktor` from `commonMain`; the plugin no longer adds
  `hopi-api` there. Take what shared code needs as a parameter or an interface of your own.
- **iOS:** keep the plugin applied in every build. [Start Hopi in Debug Kotlin](#start-ios-from-kotlin)
  or keep the existing `Hopi.shared.start()` in Swift. Gate all Swift uses of Hopi with `#if DEBUG`.
  A Release framework declares neither `Hopi` nor `HopiRules`. Check
  that custom Xcode configurations agree on both sides
  ([iOS](#ios-every-urlsession-request-automatically)).
- **iOS guard:** `extra["hopiIosReleaseGuardExemptLink"]` no longer exempts any link; delete it.
- **JVM:** nothing changes, and there is still no guard.

## Coming from an earlier 0.1.0 build

The dated steps below describe changes up to 0.2.0. Follow [Upgrading from 0.2.0](#upgrading-from-020)
for the current placement of `hopi-api`, `hopi-ktor` and the iOS startup call.

The runtime-split plan (`docs/design/api-runtime-split-plan.md`, 2026-10-28 to 30) changed what a
consumer names, at the same version 0.1.0. Maven Local may still hold the artifacts it removed (the
`-noop` twins, `hopi-rules`, `hopi-android`, `hopi-urlsession`, and `hopi-ui`, no longer published),
and a build with `mavenLocal()` resolves any that it still names, so remove them from your build
scripts. What changed, by the plan's stage:

- 2026-11-05: the app names its runtimes, debug only, as with LeakCanary, on Android and iOS alike.
  The plugin no longer chooses them: add
  `debugImplementation("io.github.felipekoga.hopi:hopi-network:0.4.1")` and, for the monitors,
  `hopi-perf` likewise, in the Android application module and in the KMP shared module whose
  framework iOS links, and drop `perf { enabled }` and `network { enabled }`, which no longer exist
  (`network { }` and `perf { }` keep their other settings). A custom debuggable Android build type
  needs its own `<buildType>Implementation`. On the JVM `Hopi.start { network = false }` and
  `perf = false` choose the tools in code. `agentBridge` defaults to true in `hopi { }` and
  `Hopi.start { }`: drop `agentBridge = true`.
- Stages 5 to 10 (2026-10-28 and 29): no noop twins. Drop every `if (hopiEnabled) X else X-noop`:
  name `hopi-api`, `hopi-start` and `hopi-ktor` (in 0.3.0 for debug only); the Gradle plugin added the runtimes to
  debuggable variants itself (until 2026-11-05, see above).
- Stage 5 (2026-10-28): no in-app UI. `HopiScreen`, `HopiLauncher` with its floating button, the
  perf HUD and the in-app rules list are gone; the CLI and the desktop viewer (now the macOS viewer) are the surfaces.
- Stages 7 and 8 (2026-10-28 and 29): `HopiRules` and `HopiPerf` are in `hopi-api`, with the same
  packages and names. `HopiRules` needs a start: a JVM process without `Hopi.start` and an Android
  host unit test now get `-1`, where `hopi-rules` worked with no start. `HopiPerf.install` is gone,
  and no `HopiPerf` call creates its runtime any more (the plugin's `perf { enabled = true }` on
  Android, `Hopi.start` on iOS and the JVM). `HopiPerf.start { }` applies only what its block sets,
  and `agentBridge`, `summaryLog` and `remoteControl` left it for the start's configuration.
- Stages 6 and 9 (2026-10-28 and 29): iOS starts with `hopi-start`. `HopiUrlSession.start { }`
  (Swift: `HopiUrlSession.shared.start { }`) becomes `Hopi.start { }` (`Hopi.shared.start { }`),
  inside `#if HOPI`, which also registers the performance monitors, starting none;
  `HopiUrlSession.isStarted` becomes `Hopi.isStarted`. Common code that called
  `HopiUrlSession.start` for Android or the JVM drops the call, which did nothing there.
- Stage 9 (2026-10-29): `HopiAndroid` has no replacement: with `summaryLog` (the default), the
  start line the provider writes to logcat (`android capture started (…)`) says what started. The
  plugin's `okhttp`, `urlConnection`, `rules` and `excludeClasses` move into `hopi { network { } }`.
  Both release guards reject runtimes. The only permitted Hopi module is now `hopi-track`.
- O8 (2026-11-03): the plugin applies to the KMP shared module too. Drop the module's
  `hopi.enabled` block, its `hopi-start` and `hopi-api` dependencies and exports, the copied
  `ios-release-guard.gradle`, the build phase's `-Phopi.enabled=true` case and the Xcode settings
  `HOPI_ENABLED`, `HOPI_SWIFT_CONDITION_*` and the `HOPI` condition; replace the `#if HOPI` block
  with `Hopi.shared.start()` (in 0.3.0 inside `#if DEBUG`) and its settings with the `hopi { }` block
  (with `perf { enabled = true }` to keep the monitors, until 2026-11-05).
- Stage 10 (2026-10-29): the Ktor plugin is thin, with no `-noop` and no `-Phopi.enabled` choice for
  it (until 0.3.0 it could stay in release builds). It records only where a debug build's network runtime
  registered its recorder, so without the Gradle plugin an Android app's Ktor plugin records
  nothing, and on iOS none of its settings do anything: move a client's `redactHeaders(…)`,
  `redactQueryParameters(…)` and `agentBridge` to `Hopi.start { }`, or the records URLSession
  capture makes of that client's Darwin requests show those values in the summary lines and over
  the bridge (on Android a client built before the start loses its lists the same way: build it
  after the start, or move them to `hopi { }`). A JVM app calls `Hopi.start { }` before building a
  client. A privacy fix: every client's installation makes the start's first, so
  `hopi { redactHeaders(…) }` and `redactQueryParameters(…)` apply to the plugin's records from its
  first request (before, on Android without `agentBridge`, they reached the store only after some
  OkHttp or `HttpURLConnection` request, and until then the summary lines and the bridge showed
  those values); with it, a client's `unsafeDisableRedaction()` takes effect only where the start
  also disabled redaction, and the start's `summaryLog` starts the summary lines at the first
  client's installation whatever that client's `logSink`. A request the plugin records is ruled
  only when both its client's `rules` and the network tool's are true. Every mock and response edit
  on OkHttp and `HttpURLConnection`, and every mock on URLSession, reaches the app with
  `Cache-Control: no-store` in place of the rule's or the server's, so a rule can no longer exercise
  your app's own HTTP cache there (see [Rules](#rules-mock-fail-delay-edit)).
- Stage 11 (2026-10-30): `hopi { selectTwins }` is gone from the Gradle plugin: a build script that
  still sets it no longer compiles, so delete the line (it did nothing since stage 10).
- Release R1 (2026-11-04): the group and the plugin id are `io.github.felipekoga.hopi`, Maven
  Central's namespace for this repository's GitHub account, where they were `dev.koga.hopi`.
  Replace `id("dev.koga.hopi")`, every `dev.koga.hopi:<artifact>` coordinate and
  `includeGroup("dev.koga.hopi")`; the Kotlin packages and imports (`dev.koga.hopi.…`) stay, and so
  does the iOS log subsystem, `dev.koga.hopi`.

## Building

To run an app on APKSim (host trust mode, its risk and how to turn it off), see [APKSim](APKSIM.md).

JDK 17, Gradle through `./gradlew` (9.7.1), Kotlin 2.2.21, Compose Multiplatform 1.12.0 (1.10.3 in
the sample, whose iOS klibs Kotlin/Native 2.2 reads), Ktor 3.3.3 (`-Phopi.ktorForward=true` runs
`hopi-network`'s and `hopi-ktor`'s tests on 3.5.2). `./gradlew check` runs the tests (including the
iOS simulator tests), the ABI dump checks (`checkLegacyAbi` on `hopi-api`, `hopi-ktor`,
`hopi-start`, the runtimes' empty dumps and `hopi-connect`; `updateLegacyAbi` rewrites a dump) and
the publication check. The base check, one Gradle invocation, is in
[`AGENTS.md`, "Verify a change"](../AGENTS.md#verify-a-change).
See the [test suite audit](TEST-SUITE.md) for coverage decisions, timings and how to
repeat the tests without reusing cached results.

GitHub Actions runs the base check and consumer matrix on macOS for pull requests and pushes
to main. PRs targeting other branches always run the full build, even for documentation,
because retargeting a PR can change its diff without a push. For PRs targeting main and
pushes to main, the Linux `scope` job can report `external` and skip both jobs when every
change is outside the Gradle build. The [allowlist](../scripts/ci-scope.sh) covers
documentation, skills, standalone benchmarks and the native viewer. The viewer still has its
own macOS workflow on main. A push to main can skip the build only if CI already passed
on the preceding main revision. Shared benchmark fixtures, mixed changes, an unknown diff,
tags and manual runs get the full build. Dispatch CI manually to produce `publication-repos`
for an otherwise skipped commit. A `v<version>` tag also runs the
[Maven Central release](RELEASING.md).

`:checkPublication` publishes every artifact into `build/publication-check` (the plugin, its marker
and `hopi-instrument` into `gradle-plugin/build/functional-repo`), never `~/.m2`, and fails unless
every expected coordinate is there (each KMP module's root, Android, JVM and iOS publications,
sources and javadoc jars, the cinterop klibs of `hopi-core`, `hopi-network` and `hopi-perf`), every
Gradle module file and POM of `hopi.version` points only at files and `io.github.felipekoga.hopi`
artifacts that are published at it, no archive holds this repository's absolute path (the klibs
store source paths relative to it), and every directory meets Maven Central's rules (each POM's
name, description, URL, license, developer and SCM; a sources and a javadoc jar beside each
artifact; `.md5` and `.sha1` checksums). The release build,
`./gradlew --no-configuration-cache checkPublication -Phopi.release=true`, also signs every file and
requires each one's `.asc` ([`docs/RELEASING.md`](RELEASING.md)).

`hopi.version` is set in `gradle.properties` only: the plugin's build reads that file, so the root
build refuses a `-Phopi.version` that differs from it. The artifacts are published by
`gradle/publishing.gradle.kts`, which each published module applies, and what Maven Central
requires of them and of the plugin comes from `gradle/maven-central.gradle.kts`; `hopi-connect`,
the CLI and the sample are not published (nor is the macOS viewer, an Xcode project).

The consumer floors under [Requirements](#requirements) are checked after `:checkPublication` by
`compat/run.sh`, which builds the apps in `compat/` on the oldest and the newest toolchains it
names (Gradle 8.0.2 from `compat/floor-gradle`, in `build/compat-home`, a Gradle user home of its
own; see [`compat/README.md`](../compat/README.md)), and by
`./gradlew :gradle-plugin:hopi-gradle-plugin:functionalTestFloor`, the plugin's TestKit tests on
Gradle 8.0.2, AGP 8.0.2 and the Kotlin Gradle plugin 2.2.0; neither is part of `check`.

Run `./gradlew :hopi-network:jvmOverheadBenchmark` for Ktor overhead against a 1 KB
MockEngine response. The task prints median and p95 times with and without recording.
The regression suite still checks body delivery, cancellation and bounded allocation.

The giant-body benchmarks are opt-in and slow (minutes): run one module at a time with
`./gradlew :hopi-network:jvmGiantBodyBenchmark` (the Ktor plugin's recorder; also `:hopi-core:`), `./gradlew :hopi-cli:testGiantBodyBenchmark` or
`./gradlew :hopi-network:androidHostGiantBodyBenchmark` (automatic Android capture, OkHttp and
`HttpURLConnection`); tables land in `<module>/build/giant-body/`.
