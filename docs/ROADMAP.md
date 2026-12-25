# Roadmap

Hopi is a set of devtools for KMP and CMP apps. Built so far: the network inspector, rules, the
performance monitors and the accessibility audit (see `ARCHITECTURE.md`). Everything below not marked built is backlog, to be
explored and designed before it is built.

## Direction and priorities

Hopi provides local observability for Kotlin Multiplatform and Compose Multiplatform apps.
Developers in the macOS viewer and coding agents at the terminal should be able to reconstruct
what happened in the same debug session without sending data to a service.

1. **Unified Timeline.** The [viewer and CLI](GUIDE.md#session-timeline) now merge network requests,
   logs and analytics events on the host with source filters and stable ordering for ties.
   CLI search covers visible summaries only. The viewer retains its broader search.
   Keep sessions separate and show what is available when a source is off. Nearby timestamps
   establish sequence only. A causal link needs explicit evidence. Add performance signals later.
2. **Integrated State Tracker.** Bring actions, state changes and effects into that timeline.
   Start with the opt-in design below and use explicit identifiers for confirmed relationships.
3. **Structured diagnostics.** Let agents query CLI JSON for findings with references to the
   supporting events and gaps in coverage. The first local CLI slice is built in
   [diagnose --json](GUIDE.md#session-diagnostics) for HTTP, transport and log failures.
   It reads existing rings only. Broader findings remain open. Evaluate whether a local Model Context Protocol (MCP)
   adapter adds value beyond the CLI while preserving the same access boundaries.
4. **Session recording and safe export.** Make recording explicit and bounded. Let developers
   review a redacted, versioned snapshot locally before choosing what to share.

Across all four steps, measure performance on the sample, keep capture debug-only and opt-in,
minimise sensitive data and bound memory. Test compatibility with older clients and runtimes
and verify distribution through the existing package, CLI and viewer installation paths.
The [Storage design](design/storage.md) merged in #21. Implementation remains separate.
The order above leaves existing PRs, verification work and the backlog below intact.

## Rule for every new tool

Each tool is its own runtime module, **off by default**, and opt-in individually. The API an app
calls lives in the optional `hopi-api`, which does nothing alone; the runtime is linked into debug
builds only; the Gradle plugin's DSL turns the tool on. (This replaced the noop twins, removed by
2026-10-30: `docs/design/api-runtime-split-plan.md`.)
Its cost when off is zero, its cost when on is stated in its design doc and measured on the sample
app before it ships. Prefer platform-provided signals the OS already computes over sampling loops
that wake threads. Anything that has to sample states its interval and its overhead. This is the
line between Hopi and DebugSwift, which slows apps down by running every monitor at once.

Every tool exposes its data on three surfaces: the realtime log line, the bridge/CLI for AI agents,
and the macOS viewer. There is no in-app screen (decided 2026-10-28; the in-app UI was removed in
the plan's stage 5).

## Backlog

### Accessibility audit
Built for Android (API 34+) and iOS, design in `docs/design/accessibility-audit.md`: `hopi-a11y`
reads the platform accessibility tree (UIAccessibility on iOS) on demand and reports missing
labels, touch targets under 48 dp (44 pt on iOS), unlabeled inputs and focus order, through
`hopi a11y`, the log line and the macOS viewer's Accessibility view (findings beside the tree).
Verified on the API 35 emulator, an Android 14 device and the iOS 18.2 and 27.0 simulators. Left:
dialogs and popups on Android, a TalkBack/VoiceOver toggle, a physical iPhone and a VoiceOver run,
`accessibilityViewIsModal` on iOS. Contrast and font scaling are not planned for v1 (the tree has
no colours or font scale).

### Performance monitors (built)
Design: `docs/design/perf-monitors.md` (`hopi-perf`, the runtime behind `hopi-api`'s `HopiPerf`
since the runtime-split plan's stage 8; each monitor off by default, its cost stated per monitor).
Built in four stages: the core model, bridge `perf.*`, log lines,
`HopiPerf` API, Gradle `perf { }` and the release checks; the Android monitors
(FrameMetrics, the Looper printer with an input bracket or a heartbeat, one sampler); the iOS
monitors (run-loop observers and stack capture in C, stalls, display-link cadence on request,
`task_info` CPU and footprint, memory warnings); the surfaces (CLI `hopi perf …` and `hopi hangs`,
`hopi-connect`, the desktop Perf panel; the in-app HUD and Perf tab until the runtime-split plan's
stage 5 removed them); and the sample's perf lab and
bench with `benchmark/perf/`. Verified on the Android emulator (28 of 28 checks: jank, hangs
including one inside a Compose `onClick`, a dialog, CPU, heaps, trim levels) and on the iOS
simulator (21 of 21 since stage 5, which fixed a leased hang watchdog that missed hangs, CPU's
first sample after memory, a tail that lost a hang's end, the Perf tab formatting every stack, the
spin lock, rings allocated while off, and the iOS 300 ms reading; design, "As built", stage 5). Measured: off costs nothing (identical to the noop build of 2026-10-25, 0 CPU and 0 wakes
idle); the printer costs +6.2 to +6.5 µs per main-thread message and +29 µs per `Dispatchers.Main`
resume (its 3 µs gate is not met; it stays the default, the heartbeat's alternative misses hangs
near the threshold and wakes each of its two threads 8 times a second, 16 in all, since its
cadence fix (7.8 to 7.9 each on the emulator on 2026-10-27, its hangs read within the 125 ms
bound; 4 each before it); design, "As built", stage 4). Open:
- A physical Android phone and iPhone; every figure so far is from the emulator or the simulator.
- iOS overhead (observer cost per run-loop iteration, display link, sampler): `bench.py --platform ios`.
- The sampler's tick costs about 0.5 ms of CPU in a debug build (`schedstat`; budget 5 to 50 µs;
  on the emulator, all four monitors, 0.61 to 0.51 ms after the cheaper tick, 2026-12): a
  debuggable app runs it in ART's interpreter and cannot be AOT-compiled. All four monitors idle
  cost +0.10 % of a core (budget 0.1 %), at the line; that figure predates the cheaper tick and is
  not yet re-measured.
- iOS: the hang watchdog wakes once per main run-loop wake (+4.8/s on the simulator, whose main run
  loop wakes 6.6/s with nothing to do); fewer would take a timer armed on the main thread per unit.
- A cheaper busy/idle signal than the Looper printer, if one exists in the public SDK.
- iOS: the memory-pressure source is not driven; stack capture suspends 47 µs to 1.49 ms on the
  simulator, median 176 µs (budget 100 µs). Android: one capture of 11 paused 5.4 ms (budget 2 ms).
- Android: input inside a dialog's, sheet's or popup's own window is not bracketed (no public API
  reaches the window); only `hangHeartbeat` sees a block there.
- `dumpsys meminfo` does not show the lab's 64 MB of bitmap pixels as Native Heap, while
  `mallinfo` and RSS do.
- The CMP `MTLDrawable` spike; a frozen process mid-hang.

The original sketch, kept for the record:
- **Jank / frame timing.** Event-driven, not polled: Android `FrameMetrics` / `JankStats`, iOS
  `CADisplayLink` only while the monitor is on. Report janky frames with what was on screen.
- **Hangs / ANR.** Main-thread watchdog that detects stalls over a threshold (e.g. 250 ms) and
  captures the main thread's stack. One cheap heartbeat, documented cost.
- **CPU.** App process only: `/proc/self/stat` on Android, `task_info` / `thread_info` on iOS.
  Sampled, so interval and overhead stated; off by default.
- **Memory.** App process only: `Debug.MemoryInfo` / `ActivityManager` on Android,
  `task_vm_info.phys_footprint` on iOS. Sampled on demand or at a stated interval.
- **FPS overlay.** Derived from the frame-timing source above, never a separate timer.

### Analytics debugger
Built, not released. A live, readable list of the analytics events of the current app session, so a
developer sees them without a provider's console. It shows events; it does not validate them, and it
reads no traffic (the owner's decisions). Design and measurements in
`docs/design/analytics-debugger.md`.
- **Capture.** In Android and iOS Debug builds, register a [Kotlin destination](GUIDE.md#register-a-kotlin-destination)
  with the app's analytics service, opt in to Firebase's public `logEvent` or record events
  manually with `HopiAnalytics.track`. All three use the same `hopi-analytics` runtime.
- **Output.** The macOS viewer and `hopi events --json` share the same parameter values, which
  can contain personal data. Only Firebase and manual capture support summary log lines.

### Log viewer
Built, not released. The app's log lines next to its requests and analytics events, on one time
line: `hopi-logs` (off by default), `HopiLogs.log` in `hopi-api`, `hopi logs` and the macOS
viewer's Timeline (formerly Logs). Design, measurements and what is left out of V1 (`os_log` on iOS, logging
library adapters, other processes, persistence) in `docs/design/logs-viewer.md`. Open: physical
devices, the cost on iOS and the JVM, the viewer against an iOS app.

### Storage inspector
The proposal in `docs/design/storage.md` awaits owner approval for implementation. Nothing is built.
It describes on-demand, read-only access to preferences (`SharedPreferences`, `NSUserDefaults`, DataStore
Preferences) and later to SQLite databases through `hopi storage`, the log line and the macOS viewer.
Credentials are redacted by name and by shape; a database is read from a copy, never from the app's
own files.

### State tracker (UiState, actions, events)
Explore. A Redux-DevTools-style timeline for MVI/MVVM screens: every action (user intent) a
ViewModel receives, every UiState it emits, and every one-off event (navigation, toast, effect).
- **Capture.** Explicit, no reflection or bytecode tricks: `HopiState.track(scope, name, flow)`
  for a `StateFlow<UiState>`, plus `action(name, payload)` / `event(name, payload)` calls (or thin
  helpers for common patterns like `Channel`/`SharedFlow` events). The API in `hopi-api`, the
  runtime a module of its own.
- **Timeline.** Per screen/ViewModel: action, then the state transition it caused, then any
  events, linked by order and timestamp. State shown as a diff against the previous state, not a
  full dump, with the full value one tap away. HTTP transactions started during an action can be
  linked to it.
- **Rendering.** States are rendered lazily via `toString()` (data classes) or a user-supplied
  formatter / kotlinx-serialization serializer; nothing is formatted unless something is looking.
- **Agent access.** NDJSON lines (`{"hopi":1,"kind":"action|state|event","screen":…}`) and
  `hopi state tail --screen <name> --json`, so an AI agent can verify "tap X led to state Y"
  without reading the UI.
- **Cost.** Capture stores a reference plus a timestamp; diffing and formatting happen off the main
  thread, only on demand. Bounded ring buffer per tracked flow. Large or high-frequency states
  (e.g. scroll positions) are sampled or excluded by config.
- Open questions: time travel (replaying an old state into the UI) vs read-only in v1; how to
  capture states that are not data classes; privacy redaction of fields.

### macOS viewer
Built as a native SwiftUI app (`hopi-mac`, see `hopi-mac/README.md` and the architecture doc's
"macOS viewer" section) that shows the app's traffic, rules and performance on the developer's
screen instead of inside the emulator, over the existing bridge protocol, so the app pays no extra
cost. It reaches Android emulators and devices, booted iOS simulators and JVM apps, and
`hopi viewer --app <id>` opens it on an app. The Compose Desktop viewer it replaced (`hopi-desktop`
and its screens, `hopi-ui`) was removed on 2026-11-07; the host code it used stays in
`hopi-connect` for the CLI. Measured with that viewer (2026-10-23), a connected viewer costs the
app what a connected CLI `tail` does: the app's bridge threads took 0 ns CPU while it was
connected and idle, and on the API 35 emulator 500 `POST /items` took 2660 to 2781 ms connected
against 2526 to 2704 ms disconnected.
- **Distribution.** Built: a `.dmg` from CI (`scripts/mac-dmg.sh`, `.github/workflows/mac-app.yml`),
  attached to each tagged release; unsigned for now, signed and notarized once the Apple secrets
  are configured (`docs/RELEASING.md`, "The macOS viewer"). Never shipped as a dependency of the
  app.
- Done: diff two transactions (select two requests in the viewer).
- Built: open a body in an external editor (the inspector's Body section, "Open in Editor": the
  captured body as is, in a private temporary file the viewer removes when it quits).
- Later: larger bodies shown more comfortably; a faster body diff (two fully different
  20,000-line bodies take about 8 s, off the main thread); an option to open an HTML body as
  text instead of a local page with its scripts.
- Done. Body comparisons name the truncated sides and say "Compared as captured" only when the
  viewer compared the text. If only one side has a body and capture was skipped, a separate
  sentence gives the reason.
- Open: an iPhone over USB is tested against a stand-in usbmuxd only (and the framing against
  Apple's daemon with no phone attached): the run on a phone, which also settles what the
  architecture doc lists as assumed there, is the owner's, as is an Android phone over USB and
  wireless adb. (Whether the in-app screen becomes optional is settled: it was removed on
  2026-10-28, and the viewer and the CLI are the surfaces.)

### Automatic platform capture (every request, third-party SDKs included)
- **iOS, URLSession (built).** `hopi-network` (since the runtime-split plan's stage 9),
  started by `hopi-start`'s `Hopi.start { }`: records every URLSession request of the process,
  observe only, with no per-client setup (architecture doc, "URLSession capture"; design in
  `docs/design/urlsession-capture.md`). Ktor's Darwin engine is one of its URLSession clients, one
  record per request: since the runtime-split plan's stage 10 the Ktor plugin installs nothing on
  iOS, so nothing defers to capture any more (from 2026-10-27 until then, a Ktor request in flight
  when `start()` ran was recorded once or missed, never twice, and a viewer attached at that moment
  saw its start end as failed, "withdrawn: …"; the desktop still ends a row it missed while away or
  behind as gone when it resumes); a Ktor engine that does not send through URLSession (CIO) is not
  recorded on iOS. Tested on iOS 18.2 and 27.0 simulators; per-hook cost
  and a per-request A/B measured on the simulator only. Open: a physical device run, background
  sessions beyond metadata, WebSocket tasks.
- **Android, OkHttp and `HttpURLConnection` (built).** The `io.github.felipekoga.hopi` Gradle plugin
  (`gradle-plugin/`) and `hopi-network` (since the runtime-split plan's stage 9; the plugin's
  release guard fails a release variant that resolves any Hopi module since 0.3.0): the plugin and
  `debugImplementation` of `hopi-network` record every OkHttp call and every `HttpURLConnection` of the app and its dependencies, observe only,
  debuggable variants only (architecture doc, "Android capture"; design and measurements in
  `docs/design/android-capture.md`).
  Ktor's OkHttp and Android engines defer to it, except a request Ktor itself decodes
  (`ContentEncoding`), which the Ktor plugin's recorder keeps (`hopi-network`'s since the
  runtime-split plan's stage 10, registered by the network tool). OkHttp 3.14 is recorded,
  3.12/3.13 are left alone. Verified end to end and measured on the API 35 emulator only.
  Open: the per-request cost after the speed fixes (2026-10-25, debuggable emulator, small
  request, capture minus noop): calling-thread CPU +16 to +26 µs on OkHttp and +26 to +31 µs on
  `HttpURLConnection` (the 30 µs target is met on OkHttp, at its limit on `HttpURLConnection`;
  on 2026-10-27, after the bug fixes, 8 rounds: medians +24 µs on OkHttp, 2 rounds over 30, and
  +22.5 µs on `HttpURLConnection`, 1 over 30; the fixes, the store's queued-bytes budget among
  them, cost a median of +3 µs of calling-thread CPU on OkHttp, up to about 10 not ruled out, and
  0 on `HttpURLConnection` against the tree before them, android-capture.md, "Review fixes"),
  median wall still 10 to 30 µs above the noop-vs-noop noise on both (about the calling thread's
  own CPU, so the wall target needs the CPU itself lower: the two kotlinx `Channel` lanes, profile
  item 2, and the `HttpURLConnection` response-header read, item 4, are the next levers); 10
  non-matching rules add about 7 µs on `HttpURLConnection` and 7 to 19 µs of process CPU on
  URLSession against a 3 µs target; a phone run of the same `captureBench` (on the emulator a
  futex wake is a VM exit, so the ranking may differ on hardware); the provider's startup
  (5.4 ms median on a debuggable emulator, target 1 ms); OkHttp 3.12/3.13; HTTPS through the
  wrapper on a device; a physical device run; Cronet and WebView.

### Rules: mock, edit (built)
- **Built** (architecture doc, "Rules"; design in `docs/design/rules.md`): **mock**, **fail**
  (timeout, reset, unknown host, cancel, each source's own error), **delay** (before request and/or
  response) and **edit** (request method, URL parts, headers, body; response status, headers,
  body), on every source (the Ktor plugin on Android and the JVM, OkHttp, `HttpURLConnection`,
  URLSession, which also rules Ktor's Darwin engine) as far as each can
  without weakening the app's TLS, pinning or challenge handling; unsupported pieces are reported
  when a rule is added (URLSession: response edits, a before-response delay on a real request, body
  edits of file and stream uploads, background sessions, sessions created before `start()` other
  than `shared`). A rule that names no sources is checked against the platform's own sources only,
  so an Android app hears nothing of URLSession; the desktop panel (and the in-app list, until the
  runtime-split plan's stage 5) show a source
  that never applies a rule as "not applied on <source>: …" and a rule as "inactive" when every
  source it is checked against (the named ones, or the platform's when it names none) excludes it;
  a rule naming none never reads "inactive", since its line does not carry the app's platform
  (on Android and the JVM the Ktor recorder excludes nothing anyway; on iOS, URLSession alone since
  the runtime-split plan's stage 10, a response edit naming none applies nowhere, see Open). First
  match wins, one recorder applies it, every touched record is marked. Every platform mock and
  response edit carries `Cache-Control: no-store` (since stage 10), so a cache above the stack,
  such as Ktor's `HttpCache`, never serves one after its rule is gone.
  Replay was built too and then removed (see "Replay (no priority)").
- Zero cost with no rule: one volatile read and a reference comparison per request (one
  `canInitWithTask:` answer per task on a URLSession session created after `start()`). Rules are
  kept across restarts with their bodies (opt-out in the CLI, viewer and code; design,
  "Persistence"), and exist only in the runtime (`hopi-core`):
  `HopiRules` is in `hopi-api`, Debug only since 0.3.0, and does
  nothing until a debug build's start registers core's rules runtime (a rule added before it is
  dropped and counted in one notice line); the release checks cover it.
  `rules = false` on every recorder (Ktor's `install(Hopi) { }`, `Hopi.start { }` on iOS and the
  JVM, `hopi { network { } }`; the network tool's covers the Ktor recorder it registers).
- Surfaces: bridge write commands (after a verified `hello`, never pipelined), blobs for large
  bodies, `hello.rules`, rules notices on `tail`; the CLI (`mock|fail|delay|edit add`,
  `rules ls|rm|clear|enable|disable|reset`, exit code 4); `HopiRules` (Kotlin, Swift
  `HopiRules.shared`); the macOS viewer's Rules view and its mock of a request's response; the in-app rules list
  and "Mock this response" (removed with the in-app UI in the runtime-split plan's stage 5). The
  sample's rules self-test and
  host targets (`--es rulesVerify all`, `-verifyRules`) drive every action on every source.
- Open:
  - Device verification ran on the API 35 emulator and the iPhone 17 (iOS 27.0) and
    iPhone 16 (iOS 18.2) simulators (rules self-test 44/44 and 32/32), and the desktop panel was
    checked against both through a composed `ViewerContent` test (41/41, 42/42); again on the
    emulator on 2026-10-27, after the bug fixes: 36 of 36 (replay's checks gone with it), and an
    untouched list now keeps the newest row in view after a burst, which it did not on
    2026-10-25; the iOS run was not repeated. Driving the real window needs Screen Recording and
    Accessibility grants this machine lacks.
  - The performance plan: 10 non-matching rules are measured (design, "Performance"; not met on
    `HttpURLConnection` and URLSession, unresolvable at 3 µs on OkHttp) and idle with rules set is
    0 wakes on both platforms; 1 and 64 rules and mock latency are still unmeasured.
  - The review pass over the whole feature and the "As built" notes in the design.
  - Pinning on device uses a public HTTPS host (the dev server has no TLS port); a background
    URLSession check is untested.
  - The desktop's rule "edit" changes only priority, times and hits (`rules.update` supports
    nothing else); the desktop form has no field for header predicates.
  - The desktop's hits are the app's (re-listed on a ruled summary or `get` reply, 2026-10-27).
  - No Ktor-plugin rule source exists on iOS (since the runtime-split plan's stage 10 the plugin
    installs nothing there; the Darwin engine is ruled by URLSession); sessions created before
    `start()` cannot be mocked.
  - On iOS a response edit, or a before-response delay on a real request, that names no sources
    applies nowhere (URLSession, the platform's only source since stage 10, excludes both), yet
    still reads active (switch on, no "inactive"): its "not applied on urlsession" line is the only
    sign, since the rule line does not carry the app's platform and the hosts mark only a rule
    whose named sources all exclude it.
  - A rule naming only sources the platform lacks (okhttp on iOS) reads active with no line, and
    the match shorthand does not show its sources.
  - On iOS an app without URLSession capture still gets the URLSession exclusion line for a rule
    that names no sources: the platform's sources are a fixed set, whether `Hopi.start` started
    capture or not.
  - A mock copied from a record (`fromTransaction`, "Mock this response", `--from`) decodes the
    single gzip or deflate an OkHttp or `HttpURLConnection` record holds raw (up to 1 MiB) and
    refuses br, zstd and stacked codings; a Ktor client without `ContentEncoding` whose request
    names its own `Accept-Encoding` records raw bytes under `ktor` (on Android and the JVM; on iOS
    URLSession decodes, stage 10's R3), and those are still copied as held.
  - Every mock and response edit on OkHttp and `HttpURLConnection`, and every mock on URLSession,
    carries `Cache-Control: no-store` (since 2026-10-29), so an app cannot exercise its own HTTP
    cache through such a rule; an exemption for a rule's own `Cache-Control` is the owner's
    decision.
  - Later: live breakpoints (pause and edit a request in flight), matching on the request body,
    stacking rules (a `continue` flag), mid-body faults and throttling. No separate mock server.

### Gradle plugin on KMP modules
Since 0.3.0, `io.github.felipekoga.hopi` in a KMP module adds the API, startup and generated
Swift entry only for an enabled iOS Debug build (`-Phopi.enabled`, else Xcode's `CONFIGURATION`
as the Kotlin plugin reads it). The plugin checks Release links and Xcode install actions for
Hopi dependencies even when capture is disabled. Left: CocoaPods' configuration property
(`kotlin.native.cocoapods.configuration`) and JVM targets, which the plugin does not handle.

### Consumer floor: Kotlin 2.2, AGP 8.0, Gradle 8.0
Done (compat W1 and W2, 2026-11-04): Hopi is built by Kotlin 2.2.21, with Ktor 3.3.3 and
kotlinx-serialization 1.9.0, so apps on Kotlin 2.2.0 (Android and JVM) and 2.2.21 (iOS) consume
it; the AARs ask for compileSdk 34; the plugin runs on Gradle 8.0, AGP 8.0 and, in a KMP module,
the Kotlin Gradle plugin 2.2.0 (README's requirements). `:checkPublication` holds the published
artifacts to the floor, `functionalTestFloor` runs the plugin's TestKit tests on it, and
`compat/run.sh` builds an Android, a JVM and a KMP app on it and on the current toolchain. While
the floor stands, Hopi stays on dependencies built by Kotlin 2.2 (Ktor 3.4 and
kotlinx-serialization 1.10 are built by 2.3). Left:
- Kotlin/Native 2.2.0 to 2.2.20 reading Hopi's klibs (`compat/README.md` has the 2.2.0 run; it
  needs 5 GB free), which would lower the iOS floor from 2.2.21.
- An Xcode older than 27.1 (Kotlin 2.2.21 lists 26.0), which needs a CI Mac.
- The fixtures' APKs and frameworks at work on a device or simulator, and a KMP module with an
  Android target on the floor.

### License, Maven Central and CI
Done (Release R1, 2026-11-04): Hopi is Apache-2.0 (`LICENSE`). Every artifact and the Gradle plugin go to Maven Central, from the first tagged
release on, under `io.github.felipekoga.hopi`, now the group and the plugin id (the Kotlin packages
stay `dev.koga.hopi`): each POM carries the project's information, every publication a sources and
a javadoc jar of Dokka's API pages (2026-12), and the release build signs every file; `:checkPublication` checks Maven
Central's rules, and `scripts/central-release.sh` uploads a tag's bundle through the Central
Portal, for the owner to press Publish (`docs/RELEASING.md`). GitHub Actions runs the full check on
macOS on every push and pull request. `CHANGELOG.md` and `SECURITY.md` exist. Left:
- The Gradle Plugin Portal, for apps that resolve plugins from it alone.
- The CLI as a download (a CLI archive), and the macOS viewer's DMG signed and notarized.

### Tests and tooling
- `CompareSelectionUITests` (click and arrows out of a multiple selection) is written but has not
  run green on the development Mac: XCUITest does not see the viewer window (`attach(to:)` waits
  for `app-picker`); the behavior was checked by hand with `hopi-mac/scripts/viewer-ax`.
- Sample app: the giant-JSON run skips a size that cannot fit the heap by an estimate (10 MB of
  heap per MiB of body); 15 to 19 MiB, which no button asks for, can still run out of memory on
  the default heap when sent through the launch argument.
- `viewer-ax`: the message for a missing Accessibility permission has not been seen running, and
  `row` clicks 120 px into the row, which assumes the first column is wider than that.

### Replay (no priority)
Backlog, no priority. Re-sending a recorded request (optionally edited) through the app's own
client was built on every source and then removed from the product, because it is the only feature
in which Hopi itself originates a request; everything else only observes or answers requests the
app makes. A full implementation (bridge `replay`, `hopi replay [--wait]`, `HopiRules.replay`, the
desktop and in-app buttons, the per-source hooks for Ktor, OkHttp, `HttpURLConnection` and
URLSession, and their tests) exists in git commit `a5d160b`; `docs/design/rules.md`, "Replay
(removed)", says what it took. Constraints if it is ever revived:
- Explicit command only: a bridge command, a CLI command or a button press, never automatic, never
  on a schedule, never as a side effect of another action.
- Through the app's own client or session only, so its interceptors, TLS settings, pinning, proxy,
  cookies and challenge delegate apply; Hopi never opens a connection of its own.
- Debug only: absent from release builds, checked automatically like the rest of Hopi, with zero
  cost on every request while no replay runs.

### Push notifications (backlog)
Explored on 2026-12-11, parked. A live list of the push messages the app receives, and test
pushes sent from the host.
- **Receive.** An explicit `HopiPush.received(...)` in `hopi-api`, called from the app's
  `onMessageReceived` (FCM) or notification delegate (iOS), with plain types (data, title, body,
  id), no Firebase dependency. Automatic capture (the Gradle plugin rewriting
  `FirebaseMessagingService` subclasses, or wrapping the iOS delegate at start) later, if at all.
- **Device token.** A credential: never on the log line, cut to its last characters on the CLI and
  the viewer, whole only through an explicit command.
- **Test pushes, simulator.** `xcrun simctl push` from the host: no credential, no app code.
- **Test pushes, real (FCM HTTP v1).** The host calls FCM with Application Default Credentials
  (no key stored by Hopi), to device tokens only (never topics or conditions, which can reach
  every user), the token read from the attached debug app. Open: this is the first time a Hopi
  host tool calls an external service; a service account limited to Cloud Messaging; a Firebase
  test project for the sample, outside the repository and outside CI. No Android delivery without
  FCM: an in-process simulation would make Hopi originate data (see Replay).
- **Out of v1.** Notifications already shown (`getActiveNotifications`,
  `getDeliveredNotifications`), direct APNs with a `.p8` key.

### Later candidates (from DebugSwift's feature set)
- WebSocket and SSE inspection for Ktor.
- App info: build, device, environment, feature flags.
