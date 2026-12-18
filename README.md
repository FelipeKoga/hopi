# Hopi

Debug-only network inspector and performance monitor for Android, iOS (KMP) and JVM apps, with a
native macOS viewer and a CLI built for AI agents.

[![CI](https://github.com/FelipeKoga/hopi/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/FelipeKoga/hopi/actions/workflows/ci.yml?query=branch%3Amain)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.felipekoga.hopi/hopi-core)](https://central.sonatype.com/artifact/io.github.felipekoga.hopi/hopi-core)

> [!WARNING]
> Experimental and developed entirely with AI (Claude Code). APIs may change. Debug builds only.

![The macOS viewer: the request list and a request's headers and JSON body](docs/images/viewer.png)

## What it does

- **Captures every request**: OkHttp and `HttpURLConnection` on Android, URLSession on iOS (SDKs
  included), Ktor on the JVM. No per-client code.
- **Rules**: mock, fail, delay or edit requests and responses; kept across restarts in debug builds, bodies included (they can hold tokens and personal data; turn it off with `persistRules = false`).
- **Performance**: frames, hangs (with main-thread stacks), CPU and memory, off until started.
- **Accessibility audit** (Android 14+ and iOS): missing labels, small touch targets,
  unlabeled inputs and focus order, plus the screen's accessibility tree.
- **Analytics events**: what your analytics wrapper sends, live, with every value; off by default.
- **Logs**: your app's log lines next to its requests and events, on one time line; off by default.
- **Safe by default**: credentials redacted everywhere, nothing leaves the device, no runtime in
  release builds, zero cost while idle.

## Setup

Use version `0.2.0` for the plugin and every library in `io.github.felipekoga.hopi`. Add
`mavenCentral()` to both `pluginManagement` and your dependency repositories. If this version
is still awaiting publication, follow the [source build instructions](docs/GUIDE.md#from-source).

**Android** (application module):

```kotlin
plugins { id("io.github.felipekoga.hopi") version "0.2.0" }

dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:0.2.0")
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:0.2.0")   // optional
}
```

**iOS (KMP)**: the same block in the shared module, then `Hopi.shared.start()` first thing at
launch in Swift. Release builds link nothing.

**JVM (Ktor)**: `hopi-ktor` + `hopi-start`, call `HopiStart.start()` before building clients, and
`install(Hopi)` in each `HttpClient`.

Details, options and requirements (Kotlin 2.2+, AGP 8+, Gradle 8+): [Guide](docs/GUIDE.md).

## macOS viewer

Finds debug apps on Android phones and emulators (USB or Wi-Fi), iPhones on USB, iOS simulators
and JVM processes. Requests and detail side by side, rules ("Mock This Response" from any request),
live performance charts, cURL, HAR/NDJSON export, whole bodies while attached.

| Rules | Performance |
| --- | --- |
| ![The Rules view](docs/images/rules.png) | ![The Performance view](docs/images/perf.png) |

Download the `.dmg` from [Releases](https://github.com/FelipeKoga/hopi/releases) (macOS 26; unsigned
for now: right-click, Open) or build it: `scripts/mac-dmg.sh` (Xcode 26+).

## CLI

Every command has `--json` (one object per line, a stable contract) and clear exit codes. Needs
JDK 17 or newer, plus adb (Android) or Xcode (iOS):

```bash
mkdir -p ~/.hopi && curl -fsSL https://github.com/FelipeKoga/hopi/releases/latest/download/hopi-cli.tar.gz | tar -xz -C ~/.hopi
export PATH="$HOME/.hopi/hopi-cli/bin:$PATH"   # add to your shell profile
```

Or build it: `./gradlew :hopi-cli:installDist` (`hopi-cli/build/install/hopi-cli/bin/hopi`).

```bash
hopi apps                                         # apps with Hopi; with one, --app is optional
hopi list --status 4xx,5xx,failed --url /users    # filter what was captured
N=$(hopi mark); hopi wait --since $N --url /login # after an action: the first matching request
hopi get 42 --body response | jq .                # one body, raw (get alone cuts bodies to 8 KB)
hopi tail --full-bodies --json                    # live, whole bodies
hopi mock add --from 42 --status 500              # mock that request's response
hopi export --output session.har                  # HAR or NDJSON
hopi perf start --frames --hangs && hopi hangs    # monitors
hopi a11y                                         # audit the screen in front (hopi-a11y)
hopi events tail                                  # analytics events as the app tracks them
hopi logs tail --level warn                       # the app's log lines (hopi-logs)
```

All commands: [Log stream and CLI](docs/GUIDE.md#log-stream-and-cli-for-ai-agents).

## Agent skill

A skill teaches your coding agent (Claude Code, Cursor, Codex and others) to add Hopi to an app and
to drive the CLI: prove what a tap sent, mock or fail a request, measure hangs.

```bash
npx skills add FelipeKoga/hopi
```

Source: [`skills/hopi/SKILL.md`](skills/hopi/SKILL.md).

## Docs

[Guide](docs/GUIDE.md) · [Architecture](docs/ARCHITECTURE.md) · [Roadmap](docs/ROADMAP.md) ·
[Releasing](docs/RELEASING.md) · building and the base check: [Building](docs/GUIDE.md#building)

Inspired by [Pulse](https://github.com/kean/Pulse), [Chucker](https://github.com/ChuckerTeam/chucker),
[Flipper](https://github.com/meta/flipper), [DebugSwift](https://github.com/DebugSwift/DebugSwift),
[Pluto](https://github.com/androidPluto/pluto), [netfox](https://github.com/kasketis/netfox) and
[Wormholy](https://github.com/pmusolino/Wormholy).

Apache-2.0 ([LICENSE](LICENSE)).
