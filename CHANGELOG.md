# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.4.1] - 2026-12-25

### Added
- [`hopi errors`](docs/GUIDE.md#http-failures) lists HTTP and transport failures as NDJSON. Select `--fields method,url,status,error` to extract a short JSON error code in the same command. Works with the 0.4.0 app runtime.

### Changed
- Full Bodies in the macOS viewer is opt-in per session. Ordinary connections keep the app's capture limits. Android and Ktor grow large streaming captures in blocks instead of reserving the entire declared length up front. Concurrent captures share a byte budget and may truncate earlier.
- The GitHub Maven repository can be [packaged and checked locally](docs/RELEASING.md#the-unsigned-maven-repository-for-github-releases).

### Fixed
- Credential masking recognizes more aliases in query strings, forms, logs and analytics events. Sensitive JSON keys hide the whole value. The bridge and exports withhold unreadable declared text and multipart bodies when masking is on.
- Edits to a different origin strip original URL credentials and sensitive query parameters on Android, iOS and JVM. Ktor skips such edits when the request content supplies a credential header. Update the app runtimes to receive these fixes.
- In KMP projects with a JVM target, the Gradle plugin resolves conflicts between `hopi-track` and `hopi-api` when a recording dependency brings both onto one classpath.

## [0.4.0] - 2026-12-25

This release includes the [0.3.0 changes](#030---2026-12-24). That version was merged into `main` without a release tag. If you use 0.2.0 or earlier, review the [mobile migration guide](docs/GUIDE.md#upgrading-from-020).

### Added
- The [Maven repository ZIP](docs/GUIDE.md#from-github-releases) contains the plugin and libraries for local Gradle builds.
- [Shared Kotlin analytics](compat/dispatcher/README.md). `HopiAnalytics.track(name, params)` and `track(name)` work in `commonMain`. The new `hopi-track` module contains two empty methods for Release. Debug builds use the matching methods in `hopi-api`.
- [`HopiAnalytics.destination(...)`](docs/GUIDE.md#analytics-events) registers with a Kotlin analytics service in Debug. The app chooses which fields to share. Android and iOS can use the same Kotlin registration, with [iOS startup in Kotlin](docs/GUIDE.md#start-ios-from-kotlin).
- Opt in to [Firebase Analytics capture](docs/GUIDE.md#analytics-events) in Android and iOS debug builds with `hopi { analytics { firebase.set(true) } }` and `hopi-analytics`. Existing `logEvent` calls appear in the CLI and macOS viewer.

### Changed
- The [release guards](docs/design/production-isolation.md) allow the optional `hopi-track` noop. They continue to reject the full API, Ktor adapter, startup code and capture runtimes.
- Kotlin references to the overloaded `HopiAnalytics::track` may require an explicit function type.

### Fixed
- Incremental builds of the Gradle plugin now resolve libraries at the current Hopi version after a version bump.

The macOS viewer DMG is unsigned and has no Apple notarization. See the [source build](hopi-mac/README.md#build) or use the CLI.

## [0.3.0] - 2026-12-24

### Changed
- **BREAKING:** [move all Hopi calls to Debug](docs/design/production-isolation.md). Android and iOS release guards now reject the API, Ktor plugin and capture modules, including transitive dependencies. They also inspect local binaries.
- **BREAKING:** the KMP plugin no longer adds `hopi-api` to `commonMain` or generates a no-op Swift entry point for Release. Wrap `Hopi.shared.start()` in `#if DEBUG` and align the Swift condition with the framework build.
- The macOS viewer can filter requests by HTTP method. The list and exports use the same filter.

### Added
- `hopi list --brief` shows IDs, methods, statuses, routes and rule marks without query strings, fragments or error messages.
- `hopi diagnose --json` includes pending requests, rule counts and rule marks. Usage errors return fixed recovery hints.
- Use `hopi list --help` or `hopi rules --help` for focused help. `hopi --help` still lists every command.

### Fixed
- The CLI and macOS viewer replace exports atomically, reject symlink destinations and create files with POSIX mode `0600` where supported.
- The agent instructions now preserve existing rules, explain persistence controls and show how to inspect one response field locally.

## [0.2.0] - 2026-12-18

### Added
- The CLI and macOS viewer automatically detect [APKSim debug bridges](docs/APKSIM.md). Processes running as your macOS user can read the app's key. Use synthetic data on a trusted host or pass `--no-trust-host-simulator` to refuse these connections.
- The session timeline combines requests, logs and analytics events. Use `hopi diagnose --json` to inspect findings from a session.
- Debug rules persist across restarts by default. Set `persistRules = false` to keep rule bodies in memory only.
- The macOS viewer can compare two transactions and open bodies in an external editor.
- Log viewer, in the new `hopi-logs` runtime (debug builds only, off by default): the app's log lines (logcat on Android, standard output and error on the JVM, standard output on iOS, and `HopiLogs.log` from `hopi-api`) with `hopi logs` (NDJSON with `--json`), the `logs.*` bridge commands and a Logs view in the macOS viewer (⌘4), where they sit on one time line with requests and analytics events. Credential keys are redacted, as a best effort over free text.
- Transaction summaries on the bridge carry `startedAt` (epoch milliseconds).
- Analytics debugger, in the new `hopi-analytics` runtime (debug builds only, off by default): `HopiAnalytics.track` in `hopi-api` for the app's own analytics wrapper, with `hopi events` (NDJSON with `--json`), the `events.*` bridge commands, a log line and an Events view in the macOS viewer (⌘3). Values are shown in full; credential keys are redacted. It reads no traffic.
- Accessibility audit for Android 14 (API 34) and newer, in the new `hopi-a11y` runtime (`debugImplementation`, debug builds only): missing labels, touch targets under 48 dp, unlabeled inputs and focus order, with `hopi a11y`, `hopi a11y tree`, the `a11y.audit` and `a11y.tree` bridge commands, a log line, and an Accessibility view in the macOS viewer (⌘5) with the findings beside the tree. The same checks run on iOS, started by `Hopi.shared.start()` when the KMP module declares `hopi-a11y`: every window is read, the touch target is 44 pt, and nothing inside a hidden view or one with `accessibilityElementsHidden` is judged (iOS 18.2 and 27.0 simulators; where iOS has not loaded its accessibility runtime, as 18.2 without VoiceOver, frames come from the views and enabled controls still count as focusable); when VoiceOver is off, the CLI and the viewer say the SwiftUI tree may be partial. A title centred beside a taller control now counts as on its row for `focusOrder`. On iOS a node also carries its `accessibilityIdentifier` (a Compose `testTag` too) as its id.
- An agent skill (`skills/hopi`), installable with `npx skills add FelipeKoga/hopi`.
- The CLI as a release download: `hopi-cli.tar.gz`, always available at `releases/latest/download/hopi-cli.tar.gz`.
- API docs in the `-javadoc.jar` of every artifact and of the Gradle plugin: Dokka's pages for the public API, with links to the sources at the release's tag. They were empty placeholders.

### Changed
- Recompile clients that use the changed `hopi-connect` constructors for `BridgeEndpoint`, `HostEnvironment` or `Targets`.
- **BREAKING:** the `hopi` CLI bounds its output by default. `get` cuts each body to 8 KB (`--max-body N`, `0` for whole), `list` shows 20 rows, `tail` and `perf tail` start from now (`--since 0` replays), and `perf snapshot` keeps the newest 20 events and 5 hangs.
- **BREAKING:** with `--json`, an error is one JSON object on stderr. New exit codes: 5 (rejected by the app) and 6 (`wait` timed out); `apps` with nothing found exits 2 and `get --body` with no body exits 3.
- Added `hopi mark` and `hopi wait --since`, so a wait started after an action no longer races it, and `export --output FILE`.
- `hopi-cli`, `hopi-connect` and the `jvm()` targets of the Kotlin Multiplatform modules emit JDK 17 bytecode whatever JDK builds them. The published 0.1.0 jars are unaffected.

### Fixed
- The viewer preserves multiline rule bodies and refreshes accessibility findings alongside the tree.
- Ktor releases staged response bodies after capture.
- The macOS viewer's Reconnect no longer attaches to another app or device when the chosen one is not found: it stays disconnected, and attaches when a later Reconnect, Find Apps or return to the window finds that app again. An app reinstalled on the same simulator counts as the same one; a restarted JVM app is a new process, to choose again in the toolbar. Another Android emulator that took the port of the chosen one is told apart by its AVD, which the app list now shows.
- The macOS viewer's window no longer freezes while it looks for apps, and Reconnect pressed during that search looks again instead of using an old address.

### Security
- The app now refuses an edit rule that sends a request to another host or port unless the rule carries `allowOtherOrigin`, and it drops every redacted query parameter on the way to another origin, as it already dropped credential headers. The CLI sends the field with `--allow-other-origin`; the macOS rule form has a "Send to another origin" switch.
- cURL export no longer lets a line break from an untrusted app end a comment line and start a command, and the macOS "Copy as cURL" quotes a method that is not a plain token.
- The CLI and the macOS viewer read bridge files only if they belong to the user (not links, not writable by others) and cap what they read. The app refuses a default bridge root that is a link, another user's or writable by others.

## [0.1.0] - 2026-11-11

### Added
- Automatic capture of every HTTP request, third-party SDKs included: OkHttp and `HttpURLConnection` on Android (instrumented by the Gradle plugin in debuggable variants), URLSession on iOS, and a Ktor plugin.
- Rules matched by method, host, path, query and headers: mock, fail, delay and edit. An edit to another host never carries the app's credentials.
- Performance monitors: frames, hangs, CPU and memory.
- A native macOS viewer (`hopi-mac`, SwiftUI) with the request list, JSON bodies, rules and performance views, Android and USB iPhone connections, and export as HAR or NDJSON.
- The `hopi` CLI, built for agents: apps, filters, `wait`, `export` and whole bodies.
- The `io.github.felipekoga.hopi` Gradle plugin, which declares the runtimes as `debugImplementation` only, so they never reach a release build, and generates the iOS entry `Hopi`. Release builds are guarded against the runtimes on Android and iOS.
- An agent bridge, on by default in debug builds, local to the machine.
- Full request and response bodies while a viewer is attached.
- Redaction of tokens and credentials by default, in every URL and in the secret fields of request and response bodies.
- Publication to Maven Central under `io.github.felipekoga.hopi`, with an Apache-2.0 license and CI.

### Changed
- Hopi is split into `hopi-api`, the only module a release build may link, and debug-only runtimes.
- The CLI needs `--allow-other-origin` for an edit to another origin.

### Removed
- The in-app inspector UI.
- The Compose Desktop viewer; the macOS app is the viewer.

[Unreleased]: https://github.com/FelipeKoga/hopi/compare/v0.4.1...HEAD
[0.4.1]: https://github.com/FelipeKoga/hopi/compare/v0.4.0...v0.4.1
[0.4.0]: https://github.com/FelipeKoga/hopi/compare/v0.2.0...v0.4.0
[0.3.0]: https://github.com/FelipeKoga/hopi/compare/v0.2.0...a986b290f1c7dcc73d386e2a7214fd30e5937eb9
[0.2.0]: https://github.com/FelipeKoga/hopi/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/FelipeKoga/hopi/releases/tag/v0.1.0
