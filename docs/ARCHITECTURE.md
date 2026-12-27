# Hopi architecture

Hopi is a set of real-time devtools for Kotlin Multiplatform / Compose Multiplatform apps on
Android and iOS, inspired by DebugSwift. Each tool is a module of its own, off until opted in. The
tools built so far: the network inspector (automatic capture of every URLSession request of an iOS
process and of every OkHttp and `HttpURLConnection` request of an Android app, third-party SDKs
included, see "URLSession capture" and "Android capture", and the thin Ktor client plugin, which
records the Ktor clients of a JVM app, see "Ktor plugin"), rules that mock, fail, delay or edit
those requests (see "Rules"), and the performance monitors (see "Performance monitors"). It is
built for two audiences at once: a developer looking at the macOS viewer, and an AI coding agent
reading the same data from a terminal.

This document is the contract every module is built against. Change it before changing code.

## Non-negotiable principles

1. **No capture code in an Android or iOS release build.** The only permitted dependency is
   the optional `hopi-track` noop. It contains two empty methods for calls in shared Kotlin.
   Keep the full API (`hopi-api`), Ktor plugin, startup code and runtimes in Debug. The Gradle
   plugin checks both platforms (see "Release guards"). The Android runtime also refuses
   to start in a non-debuggable app. Check the distributed file separately. Guard limits and what
   0.2.0 let through are in `docs/design/production-isolation.md`. The JVM has no guard: a JVM app
   names `hopi-start`, which brings the runtimes, only where it records, and owns that choice.
2. **The caller's request path stays fast.** On the app's request thread (or a Ktor client's
   request coroutine) Hopi only copies headers and a bounded slice of body bytes, then hands off.
   It never suspends the caller on its own work, never applies backpressure, never consumes a body
   the app needs, and never buffers an unbounded stream. Formatting (JSON pretty-print, cURL,
   NDJSON) happens lazily, off the request path, and only when something is actually looking.
3. **Bounded memory.** The store is a ring buffer bounded by both entry count and total captured
   bytes. Bodies are capped per transaction and marked truncated. While a host viewer holds
   *full bodies* (`capture.set`, below), the caps are higher, still bounded: a body up to an
   eighth of the heap (8 to 64 MiB; on iOS a sixteenth of the device's memory, read as a heap),
   with room in the store for a request and a response at the higher cap. The macOS viewer
   starts with the app's limits and fetches details on demand. Full Bodies requires an explicit
   choice on each connection. The last client to release the mode restores the app's limits.
   In-flight captures have a separate budget. Android and Ktor share one eighth of the heap
   (up to 64 MiB) for the portion above each body’s first 256 KiB. URLSession shares the
   larger of 16 MiB and one body cap across native upload snapshots and response chunks.
   A short grant cuts the prefix and counting continues. These limits exclude the app’s own
   buffers, the temporary join of blocks, and the bytes already handed to the store.
4. **No network exposure.** Nothing listens on a routable interface. The agent channel uses
   device-local transports only (details below) and authenticates every connection.
5. **Secrets are redacted by default** in every outward channel (UI copy, cURL, logs, agent
   channel): the credential headers of `Redactor.DEFAULT_HEADERS` (`Authorization`,
   `Proxy-Authorization`, `Cookie`, `Set-Cookie`, `X-Api-Key`, `X-Auth-Token`,
   `X-Amz-Security-Token`, `X-CSRF-Token`…), the token parameters of
   `Redactor.DEFAULT_QUERY_PARAMETERS` (`access_token`, `refresh_token`, `id_token`, `token`,
   `code`, `api_key`, `key`, `client_secret`, `password`, `sig`, `X-Amz-Signature`,
   `X-Amz-Credential`…) in the query and in the fragment (`#access_token=…`, `#/route?token=…`),
   the userinfo of a URL (`https://user:password@host` becomes `https://<redacted>@host`), the
   URLs in `Location`, `Content-Location` and `Referer`, every `scheme://…` quoted in an error's
   text, the values of a body's secret fields (`Redactor.DEFAULT_BODY_FIELDS` in JSON, matched
   ignoring case, `_` and `-`, so `accessToken`, `password`, `client_secret`…; a form body's fields
   as a query's) in the bridge's `get` and in cURL, plus user-configured headers and query
   parameters (a configured parameter is a body field too). The query mask includes the body
   keys and matches the same aliases. Sensitive JSON keys mask entire subtrees. With masking
   enabled the bridge and exports omit multipart forms and undecodable declared text.
   `unsafeDisableRedaction()` logs a notice. Shared analytics calls still mask credentials.
   Cross-origin edits always remove the original URL credentials and default secret fields.
6. English everywhere: code, comments, docs, commits.

## Modules

The modules a consumer names come first: `hopi-api`, `hopi-ktor` and `hopi-start`, and the Gradle
plugin. On Android and iOS all of them are for debug builds only (principle 1). Then the runtimes, then the host tools. (Dated history: this
set is the runtime-split plan's, built from 2026-10-28 to 30, which replaced thirteen published
modules, six of them noop twins; `docs/design/api-runtime-split-plan.md`, section 10, records what
each of its stages changed.)

| Module                | Depends on                           | Purpose                                                    |
| --------------------- | ------------------------------------ | ---------------------------------------------------------- |
| `hopi-api`       | nothing                              | `@HopiInternalApi`, the runtime registry `HopiRuntimes` (one write-once slot per runtime kind: the Ktor hooks, which `hopi-network`'s network tool registers on Android and the JVM, the rules runtime and the perf runtime, with the perf starts dropped before it and the last `screen` label, and the network status the network tool writes once capture runs), and the API an app's debug code calls: `HopiRules` (mock, fail, delay, edit; docs/design/rules.md) and `HopiPerf` (start, stop, running, screen; docs/design/perf-monitors.md), each over its runtime once one registered; does nothing alone. `debugImplementation` on Android; on iOS the plugin adds and exports it in a Debug build with a runtime; `hopi-ktor` brings it |
| `hopi-ktor`      | hopi-api, ktor-client-core (`api`)   | The Ktor client plugin, thin: it installs the recorder the network runtime registered in `hopi-api`'s Ktor slot, and nothing without one; no core |
| `hopi-start`     | core, network, perf (`implementation`) | `Hopi.start { }`, the iOS and JVM entry: one call runs the start sequence with the network tool and perf's; exported by Debug frameworks only, named by JVM apps that record only; its API (`Hopi`, `HopiStartConfig`) names no core or runtime type. `jvm`, `iosArm64` and `iosSimulatorArm64` |
| `gradle-plugin/` (included build) | AGP API and ASM at build time only | `hopi-instrument` (the bytecode rewriter and `DexReader`) and `hopi-gradle-plugin` (`io.github.felipekoga.hopi`: the runtimes of debuggable variants, their generated start configuration, the iOS debug setup, and the release guards); never a runtime dependency |
| `hopi-core`      | hopi-api, kotlinx-coroutines         | Models, store, redaction, cURL, JSON writer, event stream, log sink, agent bridge server; the rule engine and the rules runtime behind `HopiRules` (`ApiRules`), which the start sequence registers first; the start sequence (`HopiStart`) and, on Android, the provider that runs it; on iOS the rules' hit counter library (`hopi_hits`), which `hopi-network`'s URLSession library claims through |
| `hopi-network`   | core; ktor-client-core and hopi-ktor `compileOnly` (Android and the JVM) | The network runtime: automatic OkHttp and `HttpURLConnection` capture on Android and URLSession capture on iOS, with their rules and the network tool of each platform, plus the Ktor plugin's recorder on Android and the JVM (`androidAndJvmMain`), which the network tool registers when the app has `hopi-ktor`. The app names it as `debugImplementation`, in an Android app module (it brings core as `api` there) or a KMP shared module, where `hopi-start` brings it to Debug frameworks; `hopi-start` brings it to JVM apps. `android`, `jvm`, `iosArm64` and `iosSimulatorArm64` |
| `hopi-perf`      | core                                 | The performance monitors (frames, hangs, CPU, memory; docs/design/perf-monitors.md), each off by default, and the runtime behind `hopi-api`'s `HopiPerf` (`ApiPerf`), which perf's tool registers; Android and iOS monitors, CPU and memory on the JVM. The app names it as `debugImplementation`, optionally, in an Android app module (it brings core as `api` there) or a KMP shared module, where `hopi-start` brings it to Debug frameworks; `hopi-start` brings it to JVM apps |
| `hopi-a11y`      | core                                 | The accessibility audit (docs/design/accessibility-audit.md): walks the platform accessibility tree of the focused Activity (Android, API 34+) or of the app's windows (iOS, UIAccessibility) when the bridge asks. The app names it as `debugImplementation`, optionally, in an Android app module or a KMP module for iOS, where `hopi-start` starts it (`HopiStartConfig.a11y`). `android`, `iosArm64`, `iosSimulatorArm64` |
| `hopi-track`     | Kotlin stdlib                        | Two empty `HopiAnalytics.track` overloads for shared Kotlin calls. The plugin substitutes `hopi-api` on the Debug classpaths. |
| `hopi-analytics` | core                                 | [Analytics debugger](design/analytics-debugger.md) behind `HopiAnalytics.destination`, `HopiAnalytics.track` and optional Firebase capture. Off by default. Destination events and shared calls skip the summary log. The app declares `debugImplementation` in the Android app or KMP shared module. `hopi-start` brings it to Debug frameworks and JVM apps. `android`, `jvm`, `iosArm64` and `iosSimulatorArm64` |
| `hopi-logs`      | core                                 | The log viewer (docs/design/logs-viewer.md): the platforms' log sources (logcat, the standard streams) and the runtime behind `hopi-api`'s `HopiLogs`, off by default. Named and brought as `hopi-analytics` is. `android`, `jvm`, `iosArm64` and `iosSimulatorArm64` |
| `hopi-connect`   | core (JVM), kotlinx-serialization    | Host side of the bridge: targets (adb, simulators, iPhones over USB), `bridge.json`, bridge client, `BridgeDecoder`, `SessionExport` (HAR and NDJSON) (all `@HopiInternalApi`) |
| `hopi-cli`       | connect, core (JVM)                  | Host CLI for developers and AI agents                      |
| `hopi-mac`       | nothing of Hopi's (SwiftUI; an Xcode project, not a Gradle module) | The macOS viewer (`.dmg`), over the bridge protocol; unpublished, never a dependency of an app |
| `sample/*`            | everything                           | CMP demo app (Android + iOS) making real requests; `sample/fakesdk` is a Java library that stands in for a third-party SDK and knows nothing of Hopi |

Targets for every KMP library module: `android`, `iosArm64`, `iosSimulatorArm64`, and `jvm` (the JVM
target exists so logic tests run on the host in seconds; it is also a desktop target: a JVM app
records its Ktor clients after `hopi-start`'s `Hopi.start`, see "Consumer API").
`hopi-start` has `jvm`, `iosArm64` and
`iosSimulatorArm64` (no `android`: on Android the provider starts Hopi); `hopi-network`'s `jvm`
target holds only the Ktor plugin's recorder and the JVM network tool.

`hopi-core` is public so the other Hopi modules can use it, but every declaration that is
not part of the consumer API is annotated `@HopiInternalApi` (`dev.koga.hopi.api.HopiInternalApi`,
a `RequiresOptIn` annotation declared in `hopi-api`, which every module that uses core sees).
Since the runtime-split plan's stage 6 it is also meta-annotated with Kotlin/Native's
`HidesFromObjC` (an optional expectation, which the JVM and Android ignore): no declaration it
marks, in any module, reaches the Objective-C header of a framework that exports a Hopi module,
and so neither do the core types such a declaration names, which would otherwise follow it into
the header with all their members, module-prefixed (`Hopi_core…`). `HidesFromObjC` accepts only
annotations on classes, functions and properties, so those are its only targets.
The exceptions are the iOS cinterop bindings, which cinterop cannot annotate: core's os_log shim
(see Agent access) lives in `dev.koga.hopi.core.internal.oslog` and binds only `hopi_os_log_line`
(no os/log.h declarations are re-exported); core's hit counter library lives in
`dev.koga.hopi.core.internal.hits` and binds only its own `hopi_hits_*` C functions and constants;
and `hopi-network`'s URLSession capture library (see URLSession capture) lives in
`dev.koga.hopi.network.internal.urlsession` and binds only its own `hopi_us_*` C functions and
constants (no Objective-C class).
Consumers only ever touch the API of `hopi-ktor` (`Hopi`, `HopiConfig`, `HopiLogSink`), which
installs nothing until a runtime registers its recorder, of `hopi-api` (`HopiRules`, `HopiPerf`),
which does nothing until a runtime registers, of the iOS and JVM entry `hopi-start`, which only a
Debug framework or a JVM app that records links, and the Gradle plugin's DSL (`hopi { }`). The os_log shim also binds
`hopi_os_log_perf_line` (category `perf`, see "Performance monitors"). `hopi-perf` has another
binding of the same kind: its iOS monitors' native library in `dev.koga.hopi.perf.internal.native`
(only its own `hopi_perf_*` C functions, constants and one struct; no Objective-C class).

## Consumer API

`hopi-ktor`:

```kotlin
val client = HttpClient(engine) {
    install(Hopi) {
        enabled = true                       // runtime kill switch, default true
        maxEntries = 500                     // ring buffer entry cap
        maxTotalBytes = 16L * 1024 * 1024    // ring buffer byte cap across all bodies
        maxBodyBytes = 256L * 1024           // per-body capture cap; bodies beyond it are truncated; at most maxTotalBytes / 2
        redactHeaders("X-Api-Key")           // added to the default redaction list
        redactQueryParameters("token")
        unsafeDisableRedaction()             // explicit opt-out, logged once at install
        logSink = HopiLogSink.Summary   // Off | Summary (default) — one NDJSON line per transaction
        agentBridge = true                   // request the device-local agent bridge, default false (the start's is on by default)
        rules = true                         // apply Hopi rules to the requests this plugin records (default true)
    }
}
```

`Hopi` is a `ClientPlugin<HopiConfig>`, the thin plugin; an Android app installs it from `src/debug`
(see "Selecting the runtimes in a KMP project"). At install it
reads `hopi-api`'s Ktor slot once (`HopiRuntimes.ktorHooks`): where a debug build's network runtime
registered its recorder (`hopi-network`'s, on Android the provider's network tool, on the JVM
`hopi-start`'s `Hopi.start`), it hands the recorder its builder and the recorder makes the client's
installation; with nothing registered (iOS, a JVM process before `Hopi.start`, a
client built before the start) it installs nothing, so the client is exactly as without it, and
every setting is accepted and ignored. Build clients after the start: the slot is read once.
Installing it in several clients is supported: all clients share one process-wide store
(`HopiStore.default`), so the CLI and the macOS viewer see one timeline. Each client's
installation makes the start's first (the start's caps, redaction lists, `summaryLog` and
`agentBridge`), then its own. The store's caps are taken from the first installation that runs
unless the start sequence preset them, which every start that registers a recorder did, so a
client's `maxEntries` and `maxTotalBytes` apply nowhere in practice; `maxBodyBytes` and `rules`
are the client's own. With `enabled` and a recorder registered, invalid caps (`maxEntries` or
`maxTotalBytes` not positive, `maxBodyBytes` outside `0..Int.MAX_VALUE`) throw
`IllegalArgumentException` at install; with none they are accepted and ignored. `Hopi.start` writes
a notice instead (see below).

Redaction belongs to the store, because every outward channel reads the shared timeline: the store's
`redactor` is the union of every installation's lists (`includeRedaction`), the start's among them,
and it is disabled only when every installation called `unsafeDisableRedaction()`: a client's call
takes effect only where the start also disabled redaction (`hopi { unsafeDisableRedaction() }`,
`Hopi.start { unsafeDisableRedaction() }`). When an installation with `logSink = Summary` leaves
the store's redaction disabled, one notice line,
`{"hopi":1,"notice":"redaction disabled by unsafeDisableRedaction()"}`, is written to the
platform log, once per process; `logSink = Off` writes nothing. The summary log sink starts once
per process, for the default store only, at the first installation with `logSink = Summary` or the
start's `summaryLog` (so at the first client's installation whatever that client's `logSink`, and a
client's default `Summary` starts it even where the start said `summaryLog = false`); it reads the
store's `redactor` per line.

`agentBridge = true` calls `AgentBridgeHook.requestStart(store)` in `hopi-core` (default store
only; an installation with an injected store starts nothing), as the start's `agentBridge` does,
which usually started it already. The hook's starter is core's own platform bridge; `register`
replaces it (tests do, to observe the request without binding a socket). The first request starts
it, once per process, on a background thread: the install path only spawns that thread.
`agentBridge = false` never touches the hook.

`hopi-start`, the iOS start since the runtime-split plan's stage 6 and the JVM start since its
stage 10 (call once at startup, on iOS through the `dev.koga.hopi.setup.Hopi.start()` the
`io.github.felipekoga.hopi` plugin generates in a Debug build only, which calls it with the `hopi { }` block, see
"Selecting the runtimes in a KMP project"; on the JVM first in `main`, before building any `HttpClient`, from the desktop
app's module or a KMP module's `jvmMain`, since `hopi-start` has no Android target):

```kotlin
Hopi.start()                                 // idempotent; the first valid call's configuration wins
Hopi.start {
    enabled = true                           // false: start() starts nothing and writes nothing
    maxEntries = 500                         // the store's caps, preset for the process-wide store
    maxTotalBytes = 16L * 1024 * 1024
    maxBodyBytes = 256L * 1024               // per-body cap; at most maxTotalBytes / 2
    redactHeaders("X-Api-Key")
    redactQueryParameters("token")
    unsafeDisableRedaction()
    summaryLog = true                        // the NDJSON line per transaction, and perf's rate-limited lines
    agentBridge = true                       // the default: the bridge starts at start, before any request
    network = true                           // the network tool (URLSession capture, the JVM's Ktor recorder); Hopi sets it from debugImplementation
    rules = true                             // the network tool's: false installs no rule hook at all
    perf = true                              // registers the perf monitors for remote control and HopiPerf, starts none
    perfRemoteControl = true                 // perf's tool's: false refuses the bridge's perf starts and stops
}
Hopi.isStarted                               // true once a call started the start sequence
```

`Hopi.start` maps its configuration to the start sequence's (`StartConfig`, see "Start sequence")
and starts up to two tools, in order. First, unless `network = false`, the network tool, `NetworkTool`: on iOS `hopi-network`'s
iosMain one, beside `UrlSessionCapture`, whose `start` it calls with these settings and its
`rules`, so that start's order holds (the installation, the store as the callbacks' target, the
hooks, then the rules' hooks; it registers no Ktor recorder); its note is `urlsession bytes` or
`urlsession metadata`. On the JVM `hopi-network`'s jvmMain one, which makes no installation: it
registers the Ktor plugin's recorder in `hopi-api`'s Ktor slot with the start's configuration and
its `rules` (each client's install then makes the start's installation first, see "Ktor plugin"),
then the network status (`okHttpInstrumented` false); its note is `ktor`, or none without
`hopi-ktor`. Then, unless `perf = false`, perf's, `PerfEntry(remoteControl = perfRemoteControl)`
(`hopi-perf`'s iosMain, or its jvmMain with CPU and memory only): it creates the controller with
the default threshold and interval and the start's `summaryLog`, registers it for remote control
and as `HopiPerf`'s runtime (with the notice of the starts dropped before, see "Start sequence"),
and on iOS reads the `-hopiPerf` launch argument once, with no bridge of perf's own (the start's
`agentBridge` starts it). Nothing
throws, since Swift cannot catch; the start sequence's rules give the notices: `enabled = false`
writes nothing, invalid caps write `not started, invalid configuration: <problem>` on every call
without using up the first one, and a later call with a different configuration writes `already
started; this call's configuration is ignored`. On iOS and the JVM no start line is written. `HopiStartConfig`
is the module's own class with primitive members only, and core, network and perf are
`implementation` dependencies: a type of another module named in an exported signature would reach
Swift's header with all its members, module-prefixed (`Hopi_core…`), and pull in the types they
name. So the header has `Hopi` and `HopiStartConfig` and nothing else of Hopi's start, and
`hopi-start`'s ABI dumps (the klib's and the JVM's) hold exactly those two. Its `Hopi` does not
collide with the Ktor plugin's in the Objective-C export: a framework exports `hopi-start` and
never `hopi-ktor`, whose `Hopi` is a top-level property. In Kotlin on the JVM both are named
`Hopi`, so a file that names both imports one under an alias
(`import dev.koga.hopi.start.Hopi as HopiStart`).

Android capture (the app module's `build.gradle.kts`; nothing to call):

```kotlin
plugins { id("io.github.felipekoga.hopi") }
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-network:$v")   // automatic capture and rules
    debugImplementation("io.github.felipekoga.hopi:hopi-perf:$v")      // optional: the monitors
}
hopi {                                       // optional; the store settings of HopiStartConfig
    enabled = true                           // false: no variant gets a transform or a generated class
    agentBridge = true                       // the default; plus maxEntries, maxTotalBytes, maxBodyBytes, redact…, summaryLog
    network {                                // capture's settings (applied with hopi-network declared)
        okhttp = true                        // rewrite OkHttp's RealCall
        urlConnection = true                 // rewrite java.net.URL connection call sites
        rules = true                         // false: the interceptor, the wrappers and the Ktor recorder never read the rule state
        excludeClasses("com.vendor.pinned.**")  // left uninstrumented
    }
    perf { autoStart(HopiMonitor.Hangs) }    // the monitors' settings (applied with hopi-perf declared)
}
```

The app names the runtimes, here and in a KMP shared module for iOS (see "Selecting the runtimes
in a KMP project"); the plugin adds none on Android. The store, redaction, log and bridge settings
at the top are the start's, shared by every tool; `network { }` holds capture's settings
(`okhttp`, `urlConnection`, `rules`, `excludeClasses`), `perf { }` the monitors' (`autoStart`,
`hangThresholdMs`, `hangHeartbeat`, `remoteControl`); neither turns its tool on or off, which only
the declaration does. With `enabled = false` no variant gets anything from the plugin; every
release variant still gets the release guard (see "Release guards"), which no setting turns off.
A debuggable variant that declares only `hopi-perf` gets a generated configuration whose tool list
names perf's tool only, and nothing records, the Ktor plugin included, whose recorder the network
tool registers; one that declares no runtime gets nothing (see "Android capture").

`hopi-api` (tests and debug menus; Swift: `HopiRules.shared`; see "Rules" below), called from
debug-only code on Android and iOS:

```kotlin
object HopiRules {
    fun mock(match: String, block: HopiMock.() -> Unit = {}): Long          // the rule's id
    fun fail(match: String, failure: HopiFailure, block: HopiRuleOptions.() -> Unit = {}): Long
    fun delay(match: String, block: HopiDelay.() -> Unit): Long
    fun edit(match: String, block: HopiEdit.() -> Unit): Long
    fun list(): List<HopiRuleInfo>
    fun setEnabled(id: Long, enabled: Boolean): Boolean
    fun remove(id: Long): Boolean
    fun clear()
}
```

`match` is the shorthand of the CLI's `--match`. The builders (`HopiMock`, `HopiDelay`, `HopiEdit`
with `request { }`/`response { }`, `HopiRequestEdit`, `HopiResponseEdit`, `HopiRuleOptions` for
label, priority, times, enabled, `sources(…)`, query and header predicates and `delay(…)`) and the
enums `HopiFailure` (`Timeout`, `Reset`, `UnknownHost`, `Cancel`) and `HopiSource` are plain
classes with internal constructors. The builders keep every value they are given, as given (a body
is copied, `sources(…)` replaces, predicates, headers and `request { }`/`response { }` add up), and
validate nothing. Since the runtime-split plan's stage 7, `HopiRules` builds the builder, runs the
block, reads the registry's rules slot once and hands the builder to the runtime registered there,
core's `ApiRules`, whose calls (`ApiRuleCalls`) read it through `@HopiInternalApi` members
(hidden from Swift and kept out of the ABI dump) and validate it. A validation error throws `IllegalArgumentException` with the bridge's
message, a limit `IllegalStateException`. With no runtime registered, in a
debug build before its start, or in a JVM process before or without `Hopi.start` (see "Start
sequence"), the
block still runs (so a call is not free: the builder keeps and copies what it is given), every
call returns `-1`, `false` or an empty list, nothing is stored, and
each add (`mock`, `fail`, `delay`, `edit`) is counted for the start's notice (see "Start
sequence"); on iOS a Debug binary also writes one line to the system log at the first such add
(`NSLog`, `HopiRules: no Hopi runtime is registered, …`), the mark of a missing `Hopi.shared.start`.
`hopi-api`'s ABI dump is the consumer API alone, the same declarations `hopi-rules` had. The Ktor
plugin's `rules` switch is accepted and ignored where no recorder is registered; its default is a
literal checked against core's (`HopiConfigDefaultsTest` in `hopi-network`).

`hopi-api` also holds `HopiPerf` (code that starts, stops or labels the performance monitors;
Swift: `HopiPerf.shared`; see "Performance monitors" below), with the same placement as `HopiRules`,
since the runtime-split plan's stage 8 (before, `hopi-perf` held it):

```kotlin
object HopiPerf {
    fun start(block: HopiPerfConfig.() -> Unit)        // starts the monitors set true; applies only the settings set
    fun stop(vararg monitors: HopiMonitor)             // none named: all; removes every owner
    val running: Set<HopiMonitor>
    fun screen(name: String?)                          // labels the janky frames and hangs that follow
}
enum class HopiMonitor { Frames, Hangs, Cpu, Memory }
class HopiPerfConfig internal constructor() {          // frames, hangs, cpu, memory: false
    var hangThresholdMs: Long                          // 250, 100..10 000
    var hangHeartbeat: Boolean                         // false; Android only, at the next start of hangs
    var sampleIntervalMs: Long                         // 1 000, 250..10 000
}
```

`HopiPerf.start` builds the configuration, runs the block, reads the registry's perf slot once and
hands the runtime registered there, `hopi-perf`'s `ApiPerf` (which only forwards, to
`ApiPerfCalls`, for the reason `ApiRules` does), the monitors set true and each setting the block
set, null for one it left alone: the builder records what was set, so a setting left unset keeps
the value in force (the plugin's `perf { }`, a remote `perf.start`'s) instead of being reset to its
default, and the defaults are literals checked against the runtime's (`PerfDefaultsTest` in
`hopi-perf`). The runtime validates (an out-of-range value: a notice line, nothing applied,
nothing started), merges the settings under its lock and starts the monitors as owner `code`;
nothing throws to the caller. `agentBridge` and `summaryLog` left the block for the start's
configuration (`hopi { }`, `Hopi.start { }`), and `remoteControl` for perf's own part of it
(`perf { remoteControl }`, `perfRemoteControl`), set at start only: before stage 8 every
`install` or `start` reset all three to its block's values. With no runtime registered (a
debug build before its start, Android without `hopi-perf` declared, iOS or the JVM
with `perf = false`, a JVM process before or without `Hopi.start`), the block still runs, `stop`
does nothing,
`running` is empty, `screen` keeps its label in the registry for a runtime that registers later,
and each `start` is counted for perf's tool's notice (see "Start sequence"); an iOS Debug binary
also writes one line to the system log at the first such start (`NSLog`, `HopiPerf: no Hopi
runtime is registered, …`). `HopiPerf` no longer creates the runtime itself, which its first call
did before stage 8, so perf works only where a start lists perf's tool. Its ABI dump is
`hopi-perf`'s before stage 8 less `install` (both variants) and `HopiPerfConfig`'s
`agentBridge`, `remoteControl` and `summaryLog`; the runtime's interface `HopiPerfRuntime` and the
registry's perf members are `@HopiInternalApi`, out of the dump and hidden from Swift.

The thin `hopi-ktor` is the plugin, its `HopiConfig` (every setter accepted, reading back what was
set) and `HopiLogSink`, plus the `@HopiInternalApi` hooks interface the network runtime implements
(`HopiKtorHooks`). It depends on ktor-client-core and `hopi-api` only (the API names
`ClientPlugin`; the slot and the marker are `hopi-api`'s), not on `hopi-core`. Its JVM tests
(`ThinPluginTest`) assert that with nothing registered every setter is accepted, the client's
bodies are byte-identical and no `Hopi…` pipeline phase exists; that registered hooks get each
client's builder once, never with `enabled = false`, and never a client built before them; that
hooks of another version leave the client unrecorded instead of failing it, while hooks whose
initializer threw fail it; and that its test runtime classpath holds no `hopi-core` or
`hopi-network` and core's classes cannot be loaded. `hopi-api`'s JVM tests assert the same of
`hopi-api`. The recorder's tests moved with it to `hopi-network`'s JVM tests.

**The consumer API is checked mechanically.** The modules below enable the Kotlin Gradle plugin's
built-in ABI validation (`kotlin { abiValidation { enabled.set(true); filters { … } } }`, KGP
2.2.21, `@ExperimentalAbiValidation`), which writes JVM and klib (iOS) dumps to each module's
`api/` directory (`updateLegacyAbi`) and fails `check` when the code no longer matches them
(`checkLegacyAbi`, which each module adds to its `check`: KGP 2.2 does not). KGP 2.2 dumps no
target of AGP's KMP Android library plugin, so Android-only API has no dump (the Android dumps
were identical to the JVM ones when they went, with the Kotlin 2.2 floor). The dumps are checked
in, and a change to a consumer API changes them in the same commit
(`./gradlew :hopi-ktor:updateLegacyAbi`). Which modules have them (the runtime-split plan's O7):
- The modules a consumer compiles against, `hopi-api`, `hopi-ktor` and `hopi-start`: their dumps
  hold the consumer API alone. `hopi-api`'s and `hopi-ktor`'s filter out `@HopiInternalApi`
  declarations (`excluded { annotatedWith }`): the registry, the rules and perf runtimes' interfaces and
  the builders' members that show the runtime what was set; `hopi-ktor`'s hooks interface and the
  configuration's three members that show the recorder what was set. `hopi-ktor`'s hold `Hopi`,
  `HopiConfig` and `HopiLogSink` (unchanged by the plan's stage 10), `hopi-start`'s `Hopi` and
  `HopiStartConfig`.
- The runtimes keep theirs, empty: `hopi-network` excludes `dev.koga.hopi.android.internal`
  (Android) and `dev.koga.hopi.network.internal` (iOS and the JVM, the Ktor recorder included),
  whose hooks the rewritten bytecode calls, interceptor, wrappers, URLSession capture and network
  tools are public in the binary (`@HopiInternalApi`) but no consumer API, so a public declaration
  outside them shows up there (the manifest's provider is `hopi-core`'s since the runtime-split
  plan's stage 4, in the Android package); `hopi-perf` excludes `dev.koga.hopi.perf.internal` the
  same way.
- `hopi-connect` has one with no filter: every public declaration is `@HopiInternalApi`, and the
  dump keeps that surface reviewed.
- `hopi-core` has none, as it never had: no consumer names it, and what compiles against it (the
  runtimes, `hopi-start`, the configuration the Gradle plugin generates into an app) comes at the
  same Hopi version.

The dumps hold signatures, not initializers, so they cannot see a default that changed. The thin
plugin cannot take core's constants (it has no core), so its defaults are literals, and
`HopiConfigDefaultsTest` in `hopi-network`'s JVM tests, which sees both, compares a fresh
`HopiConfig`'s caps, body cap, bridge default, log sink and `rules` with core's (`HopiStore`'s
defaults and `StartConfig`'s).

### Selecting the runtimes in a KMP project

A KMP shared module has no build types, and an iOS target's Debug and Release binaries share one
compilation, so a resolved `debugImplementation` cannot select what an iOS framework links. The app
still declares the runtimes the way an Android app does, `debugImplementation` of `hopi-network`
and, optionally, the others in the shared module; the plugin reads that configuration's
declarations (creating it in a module without an Android target, where it is only read, never
resolved) and does the selection below.

**Only `hopi-track` can be declared in `commonMain`.** The plugin substitutes the real API
on Android debuggable compile and runtime classpaths and in iOS compilations with
`hopi.iosRuntime` enabled. Android shared code compiles once against the empty methods.
The app selects the matching implementation when packaging it. No runtime switch or
registration is present in the noop. For other debug tools, such as a Ktor client, use an
interface of the app's own:

```kotlin
// shared/src/commonMain
fun createClient(engine: HttpClientEngine, debugTools: HttpClientConfig<*>.() -> Unit = {}) =
    HttpClient(engine) { debugTools() }

// app/src/debug, with debugImplementation("io.github.felipekoga.hopi:hopi-ktor:$v")
fun HttpClientConfig<*>.installDebugTools() { install(Hopi) }

// app/src/release
fun HttpClientConfig<*>.installDebugTools() = Unit
```

*iOS.* The selection is the `io.github.felipekoga.hopi` plugin's, which stays applied in every build
(`HopiKmp`, the runtime-split plan's O8; since 0.3.0 with nothing outside a Debug build), per Gradle
invocation, since one compilation serves both build types:
the Gradle property `hopi.enabled` (`true` or `false`) when it is set; else Xcode's environment as
the Kotlin plugin reads it for `embedAndSignAppleFrameworkForXcode` (`CONFIGURATION` matched
exactly, ignoring case, to `debug` or `release`; for another name `KOTLIN_FRAMEWORK_BUILD_TYPE`
the same way; nothing without `CONFIGURATION`); else no Hopi. It reads them through providers,
so the configuration cache keeps them as inputs and a switch from Debug to Release configures
again. `hopi.iosRuntime`, a read-only `Provider<Boolean>`, is the result: true only for a Debug
invocation, with `hopi { enabled }` (the default), of a module that declares a runtime. It is also the
choice for the module's own build logic, such as a source folder for Kotlin that names Hopi.

| | `hopi.iosRuntime` true | false |
| --- | --- | --- |
| `iosMain` (with a single iOS target and no `iosMain`, that target's own source set) | `hopi-api` and `hopi-start` as `api` | nothing |
| Debug frameworks' exports | both | nothing |
| `generateHopiSetup` | generates `dev.koga.hopi.setup.Hopi` in `iosMain` or the single iOS target's main source set | writes nothing and clears a previous Debug build's output |
| `commonMain`, Android and JVM targets | nothing | nothing |

`hopi-start` brings the runtimes (with `hopi-core`), whatever was
declared, and names their tools, so Kotlin/Native keeps them in a Debug framework; the declarations
decide which tools `Hopi` starts. The generated `start()` calls `Hopi.start`
with the module's `hopi { }` block (the store's caps, redaction, `summaryLog`, `agentBridge`,
`persistRules`, `network { rules }` and `perf { remoteControl }`; the other settings are Android's) and
one flag per tool set from the declared runtimes.

For [Kotlin startup](GUIDE.md#start-ios-from-kotlin), the app calls `dev.koga.hopi.setup.Hopi.start()`
once from Kotlin sources selected by `hopi.iosRuntime`. The iOS host calls its existing app entry
point in both configurations. If the host needs an earlier Swift startup, put its call inside
the matching condition instead:

```swift
#if DEBUG
Hopi.shared.start()
#endif
```

There is no stub, so a framework built without Hopi has no `Hopi` and a call outside the condition
does not compile. The condition and the plugin's selection are two switches that must agree:
`DEBUG` comes from the target's `SWIFT_ACTIVE_COMPILATION_CONDITIONS`, the selection from
`CONFIGURATION` or `-Phopi.enabled`. A custom configuration that carries Hopi needs
`KOTLIN_FRAMEWORK_BUILD_TYPE=debug` and `DEBUG`; a Debug app built with `-Phopi.enabled=false`, with
`hopi { enabled = false }` or with no runtime declared must leave `DEBUG` out. A disagreement stops the
Swift compile or leaves the start out. Release frameworks never include Hopi startup code.
CocoaPods' `kotlin.native.cocoapods.configuration` is not
read (a pod's Xcode build still sets `CONFIGURATION`). The plugin adds no JVM dependencies.
In KMP projects with a JVM target the plugin resolves a conflict between `hopi-api` and
`hopi-track` in favor of the API. The noop remains when the API is absent.

*Android.* Declare the runtimes, `hopi-api` and `hopi-ktor` only for debuggable build types
(`debugImplementation` or `<buildType>Implementation` for a custom build type). Keep calls to those
modules in the corresponding source sets. Only `hopi-track` can be used from shared code. An app
without the plugin records nothing, the Ktor plugin included
(its recorder is `hopi-network`'s network tool's), and has no perf at all: the runtimes start only
from the configuration the plugin generates.

**An Android application with the `io.github.felipekoga.hopi` plugin needs no property.** The plugin adds no
runtime. In debuggable variants it substitutes `hopi-api` for `hopi-track` on the compile and
runtime classpaths. It reads which runtimes the variant's
runtime configuration declares (`variant.runtimeConfiguration.allDependencies`: this module's
dependencies and the configurations it extends, not what they bring transitively; the published
coordinates, or this repository's project of that name), and generates the start configuration
naming the tools enabled for the declared runtimes. A variant
that declares no runtime gets no generated configuration, no transform, and a build warning naming
the dependency to add. On Android `hopi-network` and `hopi-perf`
take `hopi-core` as `api`, so javac compiles the generated configuration against core's types with
nothing more from the plugin, and core's provider starts it; the `HopiRules` and `HopiPerf` the
app's debug code calls are `hopi-api`'s. Every Hopi module a debuggable build type resolves
(`hopi-api`, `hopi-ktor`, `hopi-core`, `hopi-network`, `hopi-perf`) it holds at its own version (a
`strictly` constraint on each `io.github.felipekoga.hopi` module in `<buildType>Implementation`,
for the published coordinates; this repository's projects are all one version): core's rules
runtime and `hopi-perf`'s runtime implement internal interfaces of `hopi-api`, the network tool
writes its registry's network status, and its Ktor recorder implements `hopi-ktor`'s hooks
interface, so they come from one Hopi version or fail at run time (a constraint adds nothing to an
app that never names the module, and the thin plugin catches a `LinkageError` from a recorder of
another version, leaving that client unrecorded). `-Phopi.enabled` changes nothing in an Android
variant. A module that names Hopi for a release build, by hand (`implementation`, `compileOnly`) or
through a library, is not removed: the release guard (below) fails the release variant that resolves it.
Without the plugin there is no guard: a release that names Hopi ships it, and only the
provider's `FLAG_DEBUGGABLE` check (Android capture, "Start") keeps a runtime from starting. An Android
app without the plugin gets no core through
`hopi-ktor`, so its debug build merges `hopi-core`'s provider only when a module names core, where
it starts nothing and writes one notice line (see Android capture, "Start").

#### Release guards

The guards reject all Hopi modules except `hopi-track` on both platforms. They run on
Android before any compile or dex task of the variant, on iOS
before the Release link (the compilation, which Debug and Release binaries share, may run first;
nothing Release is linked). Until 0.2.0 the guards refused the runtimes alone (owner decision D9 of the
runtime-split plan) and let `hopi-api` and `hopi-ktor` pass. Both now run the same two checks:

1. **The resolved graph.** Apart from that exception, they refuse every module of the group `io.github.felipekoga.hopi`, whatever
   its name (a KMP root's platform module, an old `-noop` twin), and the projects named as Hopi's
   modules: `hopi-api`, `hopi-ktor`, `hopi-start`, `hopi-core`, the runtimes and the host tools, with or
   without a platform suffix. The failure lists each component as Gradle displays it with
   the components that depend on it, the module itself left out (`project ':hopi-core' (via project
   ':hopi-network')`, `io.github.felipekoga.hopi:hopi-api:0.3.0 (via project ':sdk')`), so a module a
   library brings names the library.
2. **The archives.** A file dependency has no module identity, so they open the JARs, AARs and klibs of
   the same classpaths, local files and third-party libraries alike (`HopiReleaseArtifacts`), and refuse
   one that holds classes of `dev.koga.hopi` (in an AAR's nested JARs too), a klib package of it, or a
   klib manifest of Hopi's. An archive that cannot be read fails the build. For project dependencies, the guards also
   inspect the Android classes or Kotlin/Native libraries. A subproject can supply a prebuilt archive
   with no Hopi module in its graph.

The `hopi-track` exception requires the matching coordinates, plugin version and a dependency
graph limited to the platform publication and Kotlin stdlib. The guard checks this module's
artifacts separately. Android consumes the JVM JAR, so the Android build does not generate a
resource class for `hopi-track`. Both `track` methods must contain just a return instruction.
On iOS the check covers the KLIB manifest and package structure. It does not verify arbitrary
Kotlin/Native IR. A local archive with the same class name receives no exception.

They recognize Hopi by those names. A relocated or obfuscated copy, a prebuilt Apple framework or
XCFramework, code downloaded at run time and a build without the plugin are outside their reach, which
is why principle 1 asks for a check of the final artifact too.

*Android.* The plugin registers `hopiReleaseGuard<Variant>` (`HopiReleaseGuard`) for every variant
that is not debuggable, whatever `hopi { enabled }` says, and AGP runs it before the variant's
`pre<Variant>Build` (`variant.lifecycleTasks.registerPreBuild`), so before any of the variant's
compile or dex tasks, and an APK is never packaged. A `release` build type marked debuggable stops the
build instead; another debuggable build type gets the debug behavior, whatever it is used for. The
guard's input is the variant's runtime and compile classpaths (`compileOnly` packages nothing, but the
code that names it would fail at run time),
through their resolution results, mapped to the Hopi modules they hold
when the task's inputs are read (or when the configuration cache stores the task), never while
projects are configured; it has no outputs, so it runs in every build of the variant. Its
failure then says which to declare as `debugImplementation`, not as `implementation`,
`<buildType>Implementation` or `compileOnly` (in the module or the one that brings it): each module
something other than Hopi brings (the app itself, a library), not one only other Hopi modules bring (the
`hopi-core` under `hopi-network`, a KMP root's platform module). A runtime
that reaches a non-debuggable app all the same, where the guard is not applied, starts nothing: the
provider reads `FLAG_DEBUGGABLE` first and writes one notice line (Android capture, "Start").

*iOS.* The `io.github.felipekoga.hopi` plugin in a KMP module (`HopiIosReleaseGuard`, whatever
`hopi { enabled }` says) puts `hopiReleaseGuard<LinkTask>`
(`hopiReleaseGuardLinkReleaseFrameworkIosSimulatorArm64`) before the link of every RELEASE binary
of a Kotlin/Native target (a JS or Wasm target has none), which covers every way a Release framework is linked:
Xcode's Release configuration, a custom configuration with `KOTLIN_FRAMEWORK_BUILD_TYPE=release`
(the variable is a fallback for a configuration name Kotlin does not recognise, never an override
of `Debug` or `Release`; an unrecognised name without it fails in the embed task, before any
link), the Release half of `assemble<Name>XCFramework` (`assemble<Name>ReleaseXCFramework`, every
slice; one invocation of `assemble<Name>XCFramework` links both build types from one compilation,
so that invocation fails, while `assemble<Name>DebugXCFramework` links Debug only), CocoaPods' pod
frameworks and `link…Release…` itself. In an Xcode archive (`ACTION=install`) it also runs before the
Debug links of the iOS targets, since an archive can use a configuration mapped to `debug`. Its input is the binary's
compile classpath (its compilation's `<target>CompileKlibraries`, which the Debug and the Release
binary of a target share, so it holds every Hopi module the build adds; a Kotlin/Native compile
classpath is transitive, which is how `hopi-perf` and `hopi-network` reach it through
`hopi-start`) and, for a framework, its export configuration, through their resolution results,
resolved when the configuration cache stores the task or when it runs, never while projects are
configured (resolving there broke Kotlin's own configurations in the stage 9 experiments). It
fails with `Hopi's iOS release guard: <path>:<link task> has Hopi on its classpath: <components>`, and
names the fixes: build Release on its own, in an invocation that is not a Debug
one (Xcode's Release configuration, or `-Phopi.enabled=false`), and remove Hopi from shared sources and
exports, since a module that names one fails here in every Release build. It does not stop a plain
build, not an archive, of a custom Xcode configuration a consumer maps to `debug`: that links a Debug
binary, by the consumer's choice. No link is exempt: 0.2.0's `extra["hopiIosReleaseGuardExemptLink"]`,
which let the sample's positive control link a Release framework with every runtime, is gone, and
`-Phopi.enabled=true` with any Release link fails.

The guard, not dead-code elimination, keeps Hopi out of a Release framework (the stage 9
experiments, E2.3, on 0.2.0's code): Kotlin/Native drops a dependency's unreferenced Kotlin in every framework kind,
but a cinterop archive member lands whole in every static framework, Debug and Release
(`hopi_urlsession.o` with its 139 `_hopi_us_` symbols, `hopi_perf.o`, with no Hopi Kotlin symbol at
all), and a dynamic framework drops both. So `nm` on a static framework sees a runtime that is only
on the classpath through its native part only (never its Kotlin, and, inferred, nothing of
`hopi-start`, which has no native library), and an exported module (0.2.0's `hopi-api`) stays whole. The
release check below is a second, partial line.

#### The sample's release checks

The guards refuse Hopi before the build; the sample also reads what was built. A passing check proves
the sample's artifact, not a consumer's.

`:sample:androidApp:verifyReleaseHasNoRuntime` (part of the
app's `check`; its name predates 0.3.0, which forbids more than runtimes) reads the release APK and AAB dex files with the plugin's
`DexReader` (class
definitions, every referenced type and method, and each class's `invoke-*` instructions) and its
merged manifest, and fails unless the release runtime classpath has no Hopi component, no type of
`dev.koga.hopi`, `hopi-api`'s and `hopi-ktor`'s included, is defined or even referenced
(the app's own `dev.koga.hopi.sample` aside), no class calls a Hopi hook, and the merged manifest
declares no provider, activity, service or receiver of `dev.koga.hopi.` other than the app's own;
as its negative control, OkHttp's `RealCall` must still call
`OkHttpClient.interceptors()` and the fake SDK `URL.openConnection()`. The sample's release build is
unminified, so names are enough there; a minified one also needs its R8 mapping.
`:sample:androidApp:verifyDebugCapture` (also in `check`) is the positive control on the debug
APK: `RealCall` calls `HopiOkHttpHooks.interceptors` and no longer the getter, no class outside the
runtime opens a `URL` connection directly, the fake SDK and `kotlin.io.TextStreamsKt` call the URL
hooks, the provider is in the merged manifest, the Ktor plugin's recorder is packaged
(`dev.koga.hopi.network.internal.ktor.KtorHooks`, the forwarder the network tool registers), and
the debug runtime classpath holds `:hopi-api`, `:hopi-core`, `:hopi-ktor`, `:hopi-network` and
`:hopi-perf`.
Dated history, all before 0.3.0, when a release build could hold `hopi-api` and `hopi-ktor`. Measured
when the plugin landed (2026-10-24): the release APK has 13 Hopi classes, 0 referenced
core or capture types and 0 classes calling a hook; the debug APK has 6 classes calling a URL hook (the fake SDK, the stdlib,
Ktor's `URIFileContent`, kotlinx-coroutines' `FastServiceLoader`, Okio's `ResourceFileSystem`, and
the runtime itself) and 0 still opening connections directly. Before the plugin: 12 Hopi classes and
0 core classes without the flag, 345 and 97 with it. Since the runtime-split plan's stage 7
(2026-10-28), with `hopi-api` in place of `hopi-rules-noop`: 32 Hopi classes, still 0 referenced
core or capture types; since stage 8 (2026-10-29), with `HopiPerf` in `hopi-api` and the perf
twin gone: 31 (perf's are `HopiPerf`, `HopiMonitor`, `HopiPerfConfig`, `HopiPerfRuntime` and
`HopiPerf_androidKt`, instead of the twin's six); since stage 9 (2026-10-29), with the Android
runtime's noop gone: 30, all of `hopi-api` and `hopi-ktor-noop`, 0 referenced runtime types and 0
Hopi manifest components; since stage 10 (2026-10-29), with the thin Ktor plugin in place of its
noop twin: 32, all of `hopi-api` and `hopi-ktor` (the noop's six replaced by the thin plugin's
eight: `HopiConfig` and its companion, `HopiKt` with its lambda and `HopiKt$Hopi$1`,
`HopiLogSink`, `HopiKtorHooks` and `HopiKtorHooks_androidKt`), still 0 referenced runtime types.
On iOS, a framework linked without the flag has no
`kfun:dev.koga.hopi.core` symbol; the Debug app the Xcode project builds has 503.

`:sample:shared:verifyIosReleaseExcludesCapture` (part of `:sample:shared:check` on macOS) links the
Release framework for `iosSimulatorArm64` and checks it mechanically, by families: in
`xcrun nm -m` (an argument array) the `_hopi_us_` symbols, the `HopiUSTask`/`HopiUSObserver`
capture classes and the rules' `HopiUSRuleProtocol`/`_hopi_us_rule…` symbols (`hopi-network`'s
URLSession library), `_hopi_hits_` (core's hit counter library), `_hopi_perf_` and the
`HopiPerfCadence` class (perf's C library), every symbol that names `dev.koga.hopi.` outside the
sample's own package, `hopi-api` and `hopi-ktor` included, and every `_OBJC_CLASS_$_SharedHopi…`
class, the generated `Hopi` among them; in the framework's bytes the C
strings of the capture and rule queues' labels and of the private selectors
`_didReceiveData:`/`_didFinishWithError:`, and the UTF-16 thread names `hopi-perf-hang` and
`hopi-perf-samp`; in its header (`Headers/Shared.h`), a declaration of any `SharedHopi…` type or of
the sample's capture probe (`SampleCaptureProbe`). Every family must be 0 and
every string absent. The positive control is a check of its own on the Debug framework,
`./gradlew :sample:shared:verifyIosDebugIncludesCapture -Phopi.enabled=true`, where every family and
string must be there, with exactly one generated `Hopi`, so
the check is known to see what it looks for; either way the header must declare no
module-prefixed Hopi class (`SharedHopi_…`, an internal type that reached Swift) and no
`HopiRuntimes`. It reads the header as declarations (`@interface`, `@protocol`, the `@class` and
`@protocol` lists), never as text: the exported KDoc names types in prose. No Release link takes part
in the positive control, since the guard exempts none. The check reads the simulator slice, not an
archive.
Dated history, before 0.3.0, when `hopi-api`'s and `hopi-ktor`'s symbols and the generated `Hopi` were
allowed in Release and the positive control was a flagged Release link. Measured before stage 9, with fewer families: 0, 0, 0 and none without
the flag; 99 `_hopi_us_` symbols, 36 class symbols, 185 core symbols and all three strings with
it. Stage 9 (2026-10-29), by the same rules on frameworks on disk: the Release framework built
without the flag has every family 0 and no string; the flagged Debug framework has every one (245
`_hopi_us_` symbols, 18 `_hopi_hits_`, 4750 runtime Kotlin symbols, 147 `_hopi_perf_`, one
`_OBJC_CLASS_$_SharedHopi`, two declarations each of `Hopi`, `HopiStartConfig` and the capture
probe) and all six strings, and neither declares a `SharedHopi_…` class or `HopiRuntimes`.
`hopi-start` is an iOS-only dependency of the sample, so the Android checks are unchanged.

## Data model (`hopi-core`)

```kotlin
class HttpTransaction(            // immutable snapshot; the store replaces, never mutates
    val id: Long,                 // monotonic, process-wide, starts at 1
    val startedAtEpochMs: Long,
    val method: String,
    val url: String,              // full URL as sent, before redaction
    val requestHeaders: List<Pair<String, String>>,   // ordered, duplicates kept
    val requestBody: CapturedBody?,
    val state: TransactionState,  // Pending | Complete | Failed
    val responseCode: Int?,
    val responseHeaders: List<Pair<String, String>>,
    val responseBody: CapturedBody?,
    val durationMs: Long?,        // request start to response body fully read (or failure)
    val error: String?,           // exception class + message on failure
    val protocol: String?,        // e.g. "HTTP/2.0"
    val source: String? = null,   // what recorded it: "ktor", "urlsession", "okhttp", "urlconnection"; null from an older app
    val finalUrl: String? = null, // the URL the response came from, when a redirect followed inside the client changed it
    val ruleId: Long? = null,     // the rule applied to this request (docs/design/rules.md)
    val ruleApplied: String? = null, // what it did: "delay,edit-request,mock,fail,edit-response" (that order, a subset)
)

class CapturedBody(
    val bytes: ByteArray,         // at most maxBodyBytes
    val totalBytes: Long?,        // total size if known (Content-Length or counted), else null
    val truncated: Boolean,
    val contentType: String?,
    val skippedReason: String?,   // e.g. "binary content-type", "streaming", "disabled" — bytes empty
)
```

`CapturedBody.NOT_FETCHED` (`"not fetched"`, built with `CapturedBody.notFetched(totalBytes)`) is a
skipped reason the app never sets: a host viewer stores a bridge summary with both bodies in that
state (size known, bytes still on the app's side), so its UI says "Loading body…" and
"Loading headers…" rather than "No body", and copy cURL waits for the detail. `notFetched` also
keeps what the app holds of the body (`originalCapturedBytes`, read as `heldBytes`: less than the
size for a truncated or skipped body), which is what a `get` would move. `CapturedBody.GONE`
(`"gone from the app"`, `CapturedBody.gone`) is the other viewer-only reason: the `get` was
answered `NOT_FOUND` (the app evicted or cleared it), so the detail says the body and headers are
gone instead of loading forever, and the row is not asked for again.

Body text decoding and pretty-printing are functions over `CapturedBody`, computed on demand.

**A failure after the response arrived keeps the response.** `failedAfterResponse(error, …)`
builds a `Failed` snapshot that keeps `responseCode`, `responseHeaders`, `protocol` and, as
`responseBody`, what arrived of the body before the failure (a partial body: its `totalBytes`
counts the bytes received, `truncated` says whether the cap cut them). Every recorder uses it when a
body read fails, the app closes a body part-way (`"cancelled"`) or the connection drops: the Ktor
plugin (teed, saved and decoded bodies), URLSession capture (a task that ends with an error after
its response), OkHttp and `HttpURLConnection`. A failure before any response stays as it was
(`code` null, no response). On the wire nothing new is needed: a failed summary line now has its
`code` and a non-zero `resBytes`, the detail its response headers and body, fields every reader
already decodes. `hopi get` titles the body "Response (partial)"; `hopi list` keeps `ERR` in the code
column and writes `(HTTP 200, then <error>)`. An older CLI parses these lines but shows them
differently: its code column prefers a present `code` over the state, so it prints `200` where the
current one prints `ERR`, and only the `(error)` after the URL says the request failed (release
note: update the CLI with the app).

`source` and `finalUrl` are additive in both directions: written only when set (the summary line
and bridge summary carry `"source"` right after `"state"`, then `"finalUrl"`, cut to fit the line
like the URL and marked `"finalUrlTruncated":true` when it was; the detail carries `"finalUrl"`
whole after `"url"` and `"source"` after `"state"`), decoded as null when absent, so an older app
and an older viewer keep working. A host viewer therefore knows where a redirect ended from the
summary alone: its list row reads `host → final-host` (`→ redirected` on the same host) and a
search matches the final URL too; the CLI's `list`/`tail` text appends `  -> <final URL>`. HAR export adds `_source` and `_finalUrl` to an entry; the CLI's `list`/`tail` text
appends `[urlsession]` (any source but `ktor`) and `get` shows both rows, `--json` passes the lines
through.

The rule marks follow the same rule: `"rule":3,"applied":"delay,mock"` come after `"finalUrl"` (or
`"source"`) and before `"error"` on the summary line and bridge summary, after `"source"` in the
detail, only when set; they are fixed fields of the line budget (at most 72 bytes with a 19-digit
id). HAR export adds `_rule` and `_ruleApplied`; `hopi list`/`tail` text appends `[delay,mock #3]`,
and `get` shows a "Rule" row. An app built before replay was removed (docs/ROADMAP.md, "Replay (no
priority)") may still send `"replayOf"`; every reader ignores it.

### Store

`HopiStore`: ring buffer of `HttpTransaction`, bounded by `maxEntries` and `maxTotalBytes`
(oldest evicted first, except the entry just written, which is evicted last: a long download that
started first and completes large is not evicted by its own completion while newer, smaller
entries stay). Writes are applied by a single consumer fed by two bounded channels, so producers
never suspend: pending snapshots go through one of capacity ~256 with `BufferOverflow.DROP_OLDEST`
(losing one is harmless, the terminal snapshot carries everything); terminal snapshots go through
their own of capacity 4096 that never drops silently. The consumer is a thread of the store's own,
`hopi-store`, at a lower priority (Android nice 5: below the app's threads, but above
`THREAD_PRIORITY_BACKGROUND`, which would also move it to the background scheduling policy and, on
many devices, the background cpu cgroup; iOS utility QoS), that
blocks on a semaphore with no timeout while nothing is queued (`WakeSignal`: a producer that finds
it awake pays one atomic exchange, and only one that finds it asleep pays the semaphore release).
While a viewer is attached (`attachViewer()`: each bridge session for its lifetime) every write wakes it, so a request shows the moment it starts and the
moment it ends. While none is, a pending write wakes nothing, and a terminal write wakes the
consumer only when it sleeps with no timer: after each pass the consumer dozes for
`batchWindowMillis` (50 ms), and the terminal writes that arrive meanwhile only mark the work (one
compare-and-set, no system call), applied together when the doze ends; a doze with nothing marked
ends in the untimed sleep. So with nobody watching, a burst of requests costs its threads one wake
in all (the first request's), a request's start is applied with its end, and a record (with its
summary log line) shows at most 50 ms after the request ended. Attaching a viewer, a `clear`, a
`close`, a lost terminal write and half the terminal lane queued without a wake all wake the
consumer at once, also out of its doze (since 2026-10-25, speed fixes; before, every terminal
write woke it, a futex wake that was about half of the calling thread's cost per request on the
emulator: Android capture has the numbers). Waking is not applying, so two callers wait for the
pass with `awaitApplied(timeout)`, which returns once a pass that began after the call has drained
both lanes and run the listeners (the summary line included): a bridge session, after it attaches
and before it reads the client's first request (at most 250 ms; a pass takes well under a
millisecond), so a `list` or `get` sent with the token and `hello` in one write sees every request
that ended before the client connected; and a dying process. With the summary log on, the default
store's installation chains an uncaught-exception handler and a shutdown hook (Android, JVM) or an
uncaught Objective-C exception handler and an `atexit` handler (iOS) that wait at most 200 ms for
that pass, then hand on to the handler they replaced, so the request whose response crashed the
app, or that ended just before `exitProcess`/`exit()`, still gets its log line. Neither runs on a
request's path or while idle. What no handler sees (`SIGKILL`, `abort()`, a Swift trap,
Kotlin/Native's own termination on an uncaught Kotlin exception) can still lose the records of
the last 50 ms, which before the batch window was a race of about 0.1 ms.
With nobody watching, a request in flight is therefore not in the store yet, and more
than the pending lane's capacity of unfinished starts loses the oldest (they appear when they end);
a store built with a `scope` (tests, which drive it with a test dispatcher) runs the same consumer
as a coroutine woken by a conflated doorbell channel. Either way the consumer waits on its wake-up,
not on a lane, so a lane holds exactly its capacity. Before, a coroutine on `Dispatchers.Default`
selected over the lanes and every write woke a pool worker, whose scheduler then spun before
parking again (measured on Android: about 4 wakes and 216 µs of other threads' CPU per request,
see Android capture).
A terminal write that does not fit is rejected (`submit` returns false) and counted in
`droppedTerminalWrites: StateFlow<Long>`; the summary log sink turns every increase into a line
`{"hopi":1,"notice":"…","dropped":N}` (N is the running total), so an agent knows
transactions are missing. A pending snapshot that arrives after its transaction's terminal one (the
two channels can reorder them) is ignored. An entry whose bodies together exceed three quarters
of `maxTotalBytes` is stored with its larger body (the request's on a tie; then, if still needed,
the other) replaced by a skipped body with reason `"over store byte cap"`, so one entry never
evicts the whole history: at least a quarter of the store stays for older entries. The plugin's
largest body cap (half the store) still fits whole with a small other body; a POST with both
bodies at that cap keeps the response.
The terminal writes queued and not yet applied hold at most `maxTotalBytes` of bodies between them
(or one write alone), so a consumer starved by a busy app cannot let a backlog of captures grow the
heap (since 2026-10-27; before, each of up to 4096 queued ends kept its bodies, up to two captures
at the cap each). The request thread pays one atomic add per end that holds bodies; the consumer
takes a pass's bytes off once the pass is published, so the events it holds until then are counted
too. A recorder that queues itself (`DeferredRecord`) reports what its captures' arrays take
(`heldBytes`); a snapshot (the Ktor plugin's, URLSession capture's) counts its bodies' arrays,
except a request body that is the very one the store holds for its pending start: both build an
end on its start, so that array is counted in the store, not again behind it, and stays with the
end whatever the queue holds (one volatile read and a binary search of the published snapshot, for
an end whose request body has bytes). A start still in the pending lane is not enough, since that
lane drops its oldest under a flood and the end then holds the array alone. An
end that would take the queue past `maxTotalBytes` while another end waits is not rejected: it goes
in with each body reduced to its size and reason `"store backlog over byte cap"` (a recorder lets
go of its captures first, `shedBodies`); one that went in without the request body its start
holds, counted while that start waited in its lane, takes the start's back when it is applied
after it (the same array, so letting it go freed nothing). An end that brings the queue to half
of `maxTotalBytes` wakes the consumer out of its doze, as half the lane does, so a burst the
consumer only dozed through keeps its bodies. `withdraw(last)` drops a record that another recorder
may also have made (the Ktor plugin's recorder's, for a request the engine had when a platform
recorder started covering it; URLSession capture's start did, see URLSession capture, and since the
runtime-split plan's stage 10 no recorder covers an engine once the Ktor recorder is registered,
Android's network tool covering first, so only the tests reach it, kept for a recorder that
would) and ignores every later snapshot of its id. It is queued like an
end; `last`, the record's final snapshot (failed, the error says why), is published as `Completed`
(not retained) only when an earlier pass published the record's start and a viewer is attached,
since only then can a list or a tail show that start; otherwise nothing of the record goes out. A
viewer that showed the start and was detached or behind by then misses that end, as it misses the
end of a record evicted or cleared before its withdrawal; a viewer that resumes can ask about the
rows it still holds pending (a `list` from just below each row's id) and end as gone one the app
no longer has.
Exposes:

- `transactions: StateFlow<List<HttpTransaction>>` for the UI (newest last),
- `events: SharedFlow<TransactionEvent>` (Started / Updated / Completed) for collectors that may lose
  events (no Hopi code collects it per request any more: the log sink and the bridge are listeners),
- `get(id)`, `since(id)`, `clear()`,
- `addEventListener(listener)`: called on the consumer for every event, in order and without loss,
  after the snapshot containing it is published. `events` drops the oldest for a slow collector
  without telling it, which a lossless `tail` cannot afford; a listener must return at once (the
  bridge's only does a `trySend`). With no listener registered it costs nothing.

Updates are cheap: a transaction is captured as one `Started` write and one terminal write.
`submit(transaction)` is non-suspending (`trySend`) and inserts or replaces by id; entries stay in
id order. `submitDeferred(terminal) { … }` queues a write whose snapshot the consumer builds, so a
recorder's request thread only queues it (Android capture builds its records this way; no hop to a
capture thread first). The entries are kept in chunks of 32 that published snapshots share
(`ChunkedTransactions`): publishing copies the chunk index, and a write to a published chunk copies
that chunk first, so one update copies about two chunks and the index (about 80 references at 500
entries) instead of the whole list, and the `StateFlow`'s equality check of the old and new list
compares only the chunks that differ. `transactions` keeps its `StateFlow<List<…>>` contract (each
value an immutable list, structurally equal as `List` requires); `get` and `since` binary-search
the same snapshot. Measured per request in a full store (500 entries), consumer run inline:
Kotlin/Native debug (iOS simulator test binary) 157.6 → 19.3 µs, 190.4 → 27.9 µs with a
`transactions` collector; JVM 2.65 → 1.89 µs (`StoreHotPathBenchmark`, `-Phopi.hotpath`). `Completed` is emitted for both terminal states (`Complete` and `Failed`), after the
snapshot containing it is published, so a subscriber's `get(id)` finds it when the store retained
it (not when it was cleared or evicted in the same batch). `clear()` drops every
transaction whose id was allocated before the call, including a pending one whose completion
arrives later. `get` and `since` honor a clear at once, before the consumer prunes the buffer, so
a bridge `list` right after `clear` never shows cleared transactions (`transactions` follows on
the consumer's next pass). Ids come from `store.nextId()`.

Body text is a body that is valid UTF-8 (strict, no replacement characters) and contains no NUL; a
truncated body drops an incomplete trailing sequence before decoding. Everything else is binary.

## Start sequence (`hopi-core`)

Since the runtime-split plan's stage 4 (2026-10-28) one start sequence in `hopi-core` starts a
debug build's tools (`dev.koga.hopi.core.start`, all `@HopiInternalApi`):
`HopiStart.start(config, tools, platform)`. `StartConfig` is the global configuration, what every
tool shares: `enabled`, the store caps `maxEntries`, `maxTotalBytes` and `maxBodyBytes`, the
redaction lists and `redactionDisabled`, `summaryLog` and `agentBridge`. A tool (`HopiTool`) has
its own settings in its constructor, a `name` (its word in the start line) and
`start(context)`, which gets the configuration and the platform object (the Android
`Application`, null on the JVM and iOS: common code names no Android type) and returns a short
note for the start line or null. On Android the provider calls it with the generated tool list
(see Android capture), which names at least one tool, since the plugin generates no configuration
for a variant with none. On any platform an empty list still starts: the sequence registers the
rules runtime and starts the bridge with `agentBridge`, and the start line, which marks its end,
names no tool. On iOS `hopi-start`'s `Hopi.start` calls it, since stage
6, and on the JVM since stage 10, with the network tool and, unless its `perf` is false, perf's
(see Consumer API): since stage 9 it is the only iOS start, since stage 10 the JVM's. Core's own
tests also call it directly. So nothing registers the rules runtime in a JVM process before or
without `Hopi.start` (a consumer's JVM test) or in an Android host unit test, which runs no
provider: there `HopiRules` returns `-1` and nothing reports it at the add (the dropped-rule hook
writes nothing on the JVM and Android; a later start's notice counts those adds), while rules
added over the bridge, which adds to `RuleEngine` itself, still reach a registered recorder. The
same holds for `HopiPerf`, which only perf's tool registers (step 7). In order:

1. `enabled = false` does nothing and writes nothing: no registration either.
2. Core's rules runtime (`ApiRules`, `dev.koga.hopi.core.rules`) registers with `hopi-api`'s
   registry (`HopiRuntimes`), since stage 7: before the caps check, so `HopiRules` works whatever
   the caps are, and whatever a tool's `rules` says (that switch only keeps a recorder from reading
   the rule state). The registration is a compare-and-set, so it happens once per process. On
   Android's main thread it loads the registry and `ApiRules`, which only forwards each call to
   `ApiRuleCalls`, and no class of the engine or the store: a debug build runs from its APK,
   unoptimized, so ART verifies a class when it is first initialized and loads every class its
   methods name. Measured on the emulator (stage 7, `Debug.getLoadedClassCount()`): the registry
   loads 4 classes and `ApiRules`' initialization 6 (among the types its forwarding methods name,
   `ApiRuleCalls` loaded but not initialized); with the calls in `ApiRules` itself, its
   initialization had loaded 42 (median 0.97 ms of the provider's start, against 0.39 ms now).
   `ApiRuleCalls` loads those at the first `HopiRules` call. A rule added before it was dropped (`HopiRules` returned
   `-1`) and counted by the registry; the call that registers reads the count and, when it is above
   zero, writes one notice line whatever `summaryLog` says, `HopiRules: <n> rules added before Hopi
   started were dropped (each call returned -1)` (singular for one), with the number and never a
   match, which can carry a secret. There is no queue: an add returns the engine's id and throws
   on bad input, which a queued rule could not.
3. Invalid caps (iOS's rule: a Swift caller cannot catch) write one notice line whatever
   `summaryLog` says, `not started, invalid configuration: <problem>`, start nothing and do not use
   up the first call. They are checked on every call, so a call with invalid caps after the start
   writes this notice, not step 4's.
4. The first valid call wins. A later call starts nothing; when its configuration differs it
   writes one notice line, with its own `summaryLog`: `already started; this call's configuration
   is ignored`.
5. The default store's caps are preset (`HopiStore.presetDefault`'s holder, so the store's class
   is not even loaded on Android's main thread) without creating the store, whose constructor
   starts the `hopi-store` thread: whoever reads the store first (a recorder's installation, the
   Ktor plugin's included, the bridge) creates it with these caps, which win over that
   installation's own. A rule's `from(id)` does not: it reads the store only when one exists
   (`HopiStore.defaultOrNull`), and before that no record exists for it to find.

   Then, still on the calling thread and before step 6, the start restores the saved rules
   (docs/design/rules.md, "Persistence"; not with `persistRules = false`). On Android this
   is main-thread I/O: every start asks for `noBackupFilesDir` and makes two `exists()` checks
   (`rules-off`, then `rules.json`), and with a file it also reads it and adds each rule through
   `RuleEngine`. Unlike step 2 it does not forward to a small class: `RulePersistence` is
   initialized at every start, and a saved file loads the engine, the JSON parser and the match
   compiler. Measured on the emulator (API 35, debug sample, 20 cold starts per case after 5
   warm-up starts; a temporary timer around the restore, placed ahead of step 2 in the provider,
   so it is also charged for classes a later step would load): with no saved file a median
   1.9 ms and 51 classes; with 5 saved rules a median 55 ms (33 to 83 ms) and 423 classes. The
   provider's whole start was a median 29 to 32 ms with no file and 68 ms with the 5 rules. Both
   restore figures are far above step 2's 0.39 ms; only a debug build pays them.

   Saved bodies add to it, since they are read and decoded here too. Same emulator, temporary
   timer, 10 to 12 starts: no file a median 1.1 ms; one rule with a few bytes of body 45 ms; 7 MiB
   of bodies (a 9.8 MB file) about 270 ms (250 to 330 ms): about 20 ms reading, 100 ms splitting
   into lines, 90 ms parsing and 45 ms decoding. Copying whole runs of a JSON string, not one
   character at a time, brought it down from about 920 ms.
6. With `agentBridge`, one background thread, `hopi-start`, makes the installation at once
   (`CaptureInstallation`: the store with the preset caps, the redaction, the summary sink with
   `summaryLog`, and the bridge), so the CLI and the macOS viewer connect before the first
   request. Without it no thread starts, and the first recorded request installs, as before. A
   recorder's own installation later finds each part done: each runs once per process.
7. Each tool starts in list order on the calling thread (Android: the main thread, before
   `Application.onCreate`, so a tool only sets state and hands work off; iOS: the thread that calls
   `Hopi.start`, the main thread in `App.init`, where the network tool installs the hooks and
   creates the store unless step 6's thread or an earlier recorder already did), timed with the
   platform's monotonic clock. Once capture runs, the network tool of each platform writes the
   network status to `hopi-api`'s registry (since stage 9: `HopiRuntimes.registerNetwork`, a
   compare-and-set from 0, once per process, read as `networkStarted` and `okHttpInstrumented`,
   which iOS and the JVM write false): one call that names only the registry, already initialized
   by step 2, so on Android's main thread it loads no class. Since stage 10 the network tool of
   Android and the JVM then registers the Ktor plugin's recorder in the registry's Ktor slot when
   the app has `hopi-ktor`: one call (`registerKtorHooks`) that builds one forwarder (`KtorHooks`,
   carrying the start's configuration and the tool's `rules`), a direct reference inside a
   `LinkageError` catch, so an app without `hopi-ktor` registers none and R8 renames both sides;
   the forwarder names the recorder, nothing of which runs at registration: on ART the forwarder's
   verification loads, without initializing, the classes its `install` names (`KtorRecorder` among
   them), none of the recorder's hooks or request classes. On the JVM that is the network tool's
   whole start: it makes no installation, every client's install makes the start's first, and it
   writes the network status only once the recorder is registered (note `ktor`). A tool that throws
   writes one notice
   line, `<name> not started: <Class>: <message>`, and the next one still starts. Nothing throws to
   the caller. A tool may register its own API runtime when it starts; perf's does (since stage
   8): after it created the controller, it registers `hopi-perf`'s `ApiPerf` as `HopiPerf`'s
   runtime (a compare-and-set, once per process), applies the last label `HopiPerf.screen` kept,
   and, when `HopiPerf.start` calls were dropped before (each counted by the registry), writes one
   notice line with their number in perf's channel (logcat tag `HopiPerf`, os_log category `perf`),
   whatever `summaryLog` says: `HopiPerf: <n> starts made before Hopi started were dropped`
   (singular for one). Its registration is the tool's, not the sequence's, so, unlike `HopiRules`
   (step 2), `HopiPerf` stays inert and keeps counting after a start with invalid caps (step 3),
   or with no perf tool, until a valid start runs the tools (on iOS a later valid `Hopi.start`).
   On Android's main thread perf's tool initializes `ApiPerf`, which only forwards, to
   `ApiPerfCalls` (loaded there, not initialized), and an Android backend that names no monitor
   class: the monitors' classes load when a monitor starts. Measured on the emulator (stage 8,
   `Debug.getLoadedClassCount()`): `ApiPerf`'s initialization loads 1 class and the registration
   none (a median 0.21 ms each); after the start `FramesMonitor`, `AndroidHangMonitor` and
   `AndroidSampler` are not loaded, and the monitors' holder `AndroidMonitors` is loaded, never
   created.

It returns each started tool's name, note and duration, or null when nothing started. The Android
provider writes them in its start line; iOS writes no start line.

## Ktor plugin (`hopi-ktor`)

Since the runtime-split plan's stage 10 `hopi-ktor` is the thin plugin: `Hopi`, built with
`createClientPlugin`, reads `hopi-api`'s Ktor slot once per installation and hands its builder to
the recorder registered there (`HopiKtorHooks`, `@HopiInternalApi`, behind a `LinkageError` catch on
Android and the JVM, so a recorder of another version leaves the client unrecorded instead of
failing it, while one whose static initializer threw, `ExceptionInInitializerError`, a bug and
never a skew, still fails it); with nothing registered it installs nothing. The recorder is
`hopi-network`'s (`dev.koga.hopi.network.internal.ktor`, in its `androidAndJvmMain`, compiled
against `hopi-ktor` and ktor-client-core as `compileOnly`, so an app without Ktor gets no Ktor class
through it): the network tool registers its forwarder (see "Start sequence", step 7), and each
client's install (`KtorRecorder.install`) first reads every `HopiConfig` member, then makes the
start's installation (`CaptureInstallation` with the start's caps, redaction lists, `summaryLog`
and `agentBridge`), then the client's own, then its hooks; a request the recorder records is ruled
only when both the client's `rules` and the network tool's are true (`RuleEngine.recorderStarted`
gets the same). Nothing registers a recorder on iOS, where URLSession capture records the Darwin
engine. The mechanics below are the recorder's.

Body observation starts from Ktor's own `Logging` plugin
(`.reference/ktor-3.5.2/ktor-client-logging`): the same pipeline phases and `replaceResponse`, with
Hopi's own pass-through (request) and delegating (response) channels in place of `split`
(reasons below):

- Request bodies: `ByteArrayContent`/`TextContent` are read directly; `ReadChannelContent` and
  `WriteChannelContent` are teed (copy to both the wire and a bounded capture) through a
  pass-through `WriteChannelContent` rather than `split`. `MultiPartFormDataContent`
  and `ProtocolUpgrade` are recorded with `skippedReason`, not captured.
- Response bodies: tee the raw content with `replaceResponse`, as `Logging` does, but through a
  delegating channel of Hopi's own rather than `split` (details below), except a body whose
  `Content-Length` fits `maxBodyBytes`, which is read from the saved copy after `SaveBody`. A body
  with a `Content-Encoding` is captured as the app receives it, after any decoder.
  The capture keeps at most `maxBodyBytes` and counts the rest without holding back the app side.
  Content types that are clearly binary (`image/*`, `video/*`, `audio/*`, `application/octet-stream`,
  `application/zip`, …) and `text/event-stream` are not captured (`skippedReason`).
- Failures (exceptions in send) produce a `Failed` transaction with `error`.
- The app must receive byte-identical request and response bodies with the plugin installed.

How the plugin implements this (Ktor 3.5.2):

- One transaction per execution of the send pipeline, recorded at `HttpSendPipeline.Monitoring`
  (where `Logging` hooks in). A redirect or retry hop is therefore its own transaction. The URL and
  headers are what that phase sees, plus the content's `Content-Type`/`Content-Length` when the
  headers lack them. Headers that the engine adds itself are not seen.
- Request bodies: `ByteArrayContent` (which includes `TextContent`) keeps a copy of at most
  `maxBodyBytes`. Copies over 256 KiB and streamed uploads appear on the terminal record only.
  The in-flight budget covers their extra bytes until the response, failure or cancellation.
  A `ContentWrapper` is unwrapped and rebuilt with `copy()`. `ReadChannelContent` and
  `WriteChannelContent` are replaced by a pass-through `WriteChannelContent` that copies every chunk to
  the wire and the first `maxBodyBytes` into the capture, flushing the wire whenever the original has
  nothing more available (engines' channels do not auto-flush, so a live body would otherwise reach
  the network only per 1 MiB). This differs from `Logging`, which uses
  `split`. The pass-through re-reads the original on every `writeTo`, so a redirect or retry resends
  the whole body, which `Logging`'s single-use channel cannot do. It needs no second channel and no
  orphaned reader, and it runs on the engine's writer coroutine. If the transaction ends before the
  body was fully sent, the request body is recorded as skipped with reason `"incomplete"`.
- Response bodies, decided when the response arrives:
  - `HEAD`, 1xx, 204 and 304 responses: no body (`responseBody = null`).
  - Binary content types and `text/event-stream`: not teed at all, so they cost nothing. The body is
    recorded with `skippedReason` (`"binary content-type"` or `"streaming"`), and its `totalBytes` is
    the `Content-Length`. `image/svg+xml` counts as text.
  - A `Content-Encoding` other than `identity`: nothing happens before `SaveBody`, because the raw
    bytes are still encoded. In a phase inserted after `HttpReceivePipeline.State`, where Ktor's
    `ContentEncoding` has decoded and `BodyProgress` (at `After`) has not yet wrapped the response, a
    saved body is read from a fresh `rawContent` access, off the call's coroutine in the client's
    scope, because decoding costs time proportional to the body (one extra decode of a body that is
    already in memory). If two accesses return the same channel, it is teed instead. A body that was
    not saved is teed there. The raw response headers (with `Content-Encoding`) are recorded.
  - `Content-Length` ≤ `maxBodyBytes`: nothing happens before `SaveBody`. In a phase inserted after
    `HttpReceivePipeline.Before`, a saved body is read directly (it is already in memory and fits the
    cap); `BodyProgress` has not wrapped it yet, so the app's `onDownload` listener does not fire for
    Hopi's read. A body that was not saved (`prepareGet().execute {}`) is teed there.
  - Otherwise (unknown or larger length), the raw channel is teed with `replaceResponse` in a phase
    inserted before `HttpReceivePipeline.Before`, that is, before `SaveBody` reads it. Reading a saved
    body afterwards would copy all of it (`SavedHttpResponse.rawContent` builds a new buffer over the
    whole array).
  - The tee is a delegating `ByteReadChannel` (`TeedBody`) handed to the app in place of the raw
    one, with no coroutine and no second channel of its own: the app's reader (`SaveBody`,
    `BodyProgress`, `bodyAsChannel`'s copy, or the app itself) reads the source directly, so a chunk
    takes no extra coroutine hop. When the reader asks for more, what the source holds moves into
    the tee's read buffer (a segment move, no byte copy, as Ktor's `CountedByteReadChannel` does).
    While the capture is below `maxBodyBytes`, each move also copies its new bytes into the capture;
    past the cap a move only adds its size to `totalBytes`, which is always the exact count. The
    capture grows in blocks (the `Content-Length` when it is known, else 8 KB, then blocks of up to
    64 KB), so growing never copies what it kept, and at the end the blocks are joined into one
    array once: on the reader when that join is at most 64 KB (cheaper than a dispatch), else in
    one coroutine on `Dispatchers.Default`, with the transaction's duration taken at the end
    itself. **The app's reader pays at most one bounded copy of `maxBodyBytes`, never a hop per
    chunk, nothing beyond the cap**, plus at most a 64 KB join (a body whose `Content-Length` is
    right needs none: its one block is the array). Simpleperf on a debuggable build on the
    emulator, measured with the earlier doubling buffer: about 0.2 ms of CPU per request for the
    default 256 KB, at most 0.5 ms for all the moves of a 1 MB body, counting the source's own
    read-buffer handoff that the reader pays without the plugin too; acceptable even when that
    reader is the main thread. That buffer grew by doubling and trimmed at the end, all on the
    reader, so an unsized body cost the reader two to three times the cap; blocks remove both. The copy reads the tee's buffer in place
    (`UnsafeBufferOperations.iterate`), one array copy per segment from the first new byte; a peek
    source with a skip cost about three times as much there. A wait that the source can answer at
    once allocates nothing either.
  - A source failure reaches the app unchanged: the tee rethrows the source's own exception. An
    app that cancels the body before its end (leaving `execute {}`) while the body is still
    arriving cancels the source, as without the plugin, so the engine can release the connection,
    and the transaction fails with `"cancelled"`. The transaction completes once the source ended
    and the reader took in everything it delivered, or the app cancelled after the whole body had
    arrived. All of it happens on the reader's own calls (or the cancel), never by blocking,
    suspending or posting per chunk; the only post is the one off-reader join above. A failure
    looks to the reader exactly as the source's own channel shows it: the wait that a reset ends
    returns false without moving anything (as `ByteChannel.awaitContent` does when the close comes
    just before it suspends), a wait on an already failed source rethrows its close cause, and the
    read buffer of a failed source throws even while bytes remain, so `readAvailable` sees the end,
    `readRemaining` throws the close cause and `readFully` an `EOFException`, exactly as without
    the plugin, and `BodyProgress`'s copy closes its channel with the source's failure. A body nobody reads and nobody cancels stays `Pending`, and
    nothing notices a failure of its source either: inside `execute {}` that lasts until the block
    returns, when Ktor cancels the body, which settles it (`Complete` if it had arrived whole).
    Through `prepareGet().body<ByteReadChannel>()` Ktor's own copy reads the tee into its 1 MB
    buffer, so a body that fits completes even if the app never reads it; a larger one, or one
    still arriving, stays `Pending` until the app reads or cancels its channel. A cancel from another thread while a reader
    runs (Ktor's `bodyAsChannel` copy forwards the app's cancel) reads only the source's state;
    only a cancel before any read moves the arrived bytes in to capture them.
  - Saved and decoded bodies keep their own paths, which never touch the app's reader: a saved body
    whose `Content-Length` fits the cap is read once from memory on the call's coroutine, and a
    saved decoded body is read from a fresh `rawContent` off the call's coroutine.
- `durationMs` uses `TimeSource.Monotonic`. It runs from the send hook to the moment the app's reader
  takes in a teed body's end, the off-path read of a decoded body ends, or the send pipeline returns
  (all other cases; a saved body has been fully read by then).
- A failed transaction keeps the request but no response fields (`code` stays null).
  `error` is `"<ExceptionClass>: <message>"`, or `"cancelled"` for a `CancellationException`.
  A teed body that ends with an error (including an app that leaves `execute {}` before reading to
  the end) also makes the transaction `Failed`. An exception thrown after the send pipeline returned
  (`HttpCallValidator` response validation, for example) leaves it `Complete`.
- Exactly one terminal snapshot is submitted per transaction (an atomic flag), all through the
  store's non-suspending `submit`, or none when the record is withdrawn because a platform
  recorder started covering the engine while it had the request (URLSession capture's start did,
  see URLSession capture, "One record per request"; since the runtime-split plan's stage 10 no
  recorder does once the Ktor recorder is registered, so only the tests reach the withdrawal,
  kept for a recorder that would).
- `enabled = false`, or no recorder registered (iOS, a JVM process before
  `Hopi.start`, a client built before the start): no hook, the store untouched, nothing of the
  recorder loaded.

## URLSession capture (`hopi-network`)

One call at startup in a debug build, `Hopi.shared.start` (`hopi-start`, whose network tool starts
it; see "Consumer API"; since the runtime-split plan's stage 9 the only start, in `hopi-network`'s
iOS source set, `dev.koga.hopi.network.internal`), records every URLSession request of the iOS process into the same store, whoever
makes it: the app, a third-party SDK (analytics, ads, crash reporting), Ktor's Darwin engine. No
session, client or SDK is configured. The full
design, the spike evidence and the reasons are in `docs/design/urlsession-capture.md`; this is the
contract.

**Observe only** (until the developer adds a rule; see "Rules"). Nothing is re-sent (DebugSwift, Netfox and Wormholy re-issue every request
through a `URLProtocol`, which is what makes them slow and changes caching, cookies, redirects,
authentication, HTTP/2 and metrics). An Objective-C library (`hopi-network/src/nativeInterop/objc`,
compiled per iOS target by two Gradle `Exec` tasks with argument arrays and embedded in the
cinterop klib, so consumers need no linker flags; a rule's hit counter is core's own small C
library, `hopi-core/src/nativeInterop/objc/hopi_hits.{h,m}`, which it reaches only through
`hopi_hits_*` calls) replaces, once, inside one `dispatch_once`:

1. `-[NSURLSessionTask resume]` on every class of the task class chains that defines it (found
   from never-resumed probe tasks): creates the per-task state, before calling the original, on
   the first resume of a suspended task;
2. `-[__NSCFURLLocalSessionConnection _didReceiveData:]` (CFNetwork's per-task connection, below
   every API and delegate shape): after the original, retains the chunk (no copy) while the kept
   bytes are below `maxBodyBytes`, copies only the part of the chunk that crosses the cap, and past
   the cap only counts;
3. `-[__NSCFURLLocalSessionConnection _didFinishWithError:]`: after the original, reads the
   response, the error and the metrics' protocol and ends the record;
4. `NSURLSession`'s upload factories (`fromData:`, `fromFile:`, streamed, and the private one the
   async `upload(for:from:)` uses): after the original, notes the body data (an immutable
   `NSData`'s `copy` is the same object; a mutable body over the cap keeps a copy of its first
   `maxBodyBytes` and its length) or that the body is a file or a stream.

Each replacement calls the previous implementation with its own selector, so swizzlers installed
before or after (Firebase Performance, Pulse, FLEX, AFNetworking) keep working in both orders
(tested with an exchange-style and two set-style swizzlers). No method is added, no app or SDK
class, delegate, `respondsToSelector:` answer or task class changes (tested over 25 delegate
selectors and four delegate shapes), and no `protocolClasses` changes except, with `rules` on
(the default), `HopiUSRuleProtocol` first in the configuration of a session created after
`start()` (background sessions untouched) and registered with `+[NSURLProtocol registerClass:]`
for `URLSession.shared` while rules exist; the protocol claims only a task whose first matching
rule is a mock or a fail (see "Rules"). With `rules` on, the session factory
`+sessionWithConfiguration:delegate:delegateQueue:` is replaced too, and the task factories
(public and private, request and URL forms) and `-suspend` only once the first edit or delay rule
was added. The private selectors are used only after a
start-time self-check (class present, both selectors defined on it with the expected type
encodings, the `_task` ivar typed `NSURLSessionTask`); otherwise, and for background sessions
(out of process), a metadata path records request, status, headers, sizes, timing and error with
bodies `"not observable"`, using KVO on the task's `state` as its end, and a notice line says so.

**One record per request.** Ktor's Darwin engine sends through URLSession, so capture records its
requests as any client's, `source = "urlsession"`, and nothing else records them: since the
runtime-split plan's stage 10 the Ktor plugin installs nothing on iOS (its recorder is
`hopi-network`'s, on Android and the JVM), so nothing defers to capture and `start()` covers no
engine. Before, the plugin recorded every engine, deferred to capture for the Darwin one through
`PlatformCapture` (`start()` covered `io.ktor.client.engine.darwin.` before its hooks went live),
and withdrew a record whose engine `start()` covered while the request was in it
(docs/design/urlsession-capture.md, "Dedupe with the Ktor plugin", a dated note now). A Ktor
client on another engine (CIO) is not recorded on iOS, and the plugin's own settings do nothing
there: the start's (`Hopi.start { }`) are the store's.

**Threads.** The app's thread that calls `resume` pays an allocation, an associated object, two
retains and one `dispatch_async`; it reads no header and copies no byte. The connection hooks run
on CFNetwork's own queue, never the main thread (counted in the tests, also for a session whose
delegate queue is the main queue). Records are built on one serial utility-QoS dispatch queue
(`dev.koga.hopi.urlsession-capture`), which holds no thread while empty: idle cost stays zero.
Kotlin runs only there, called through `staticCFunction` callbacks.

**What a record holds.** `originalRequest`'s method, URL and headers (headers URLSession adds
itself are not seen); the request body when it is `HTTPBody` or upload data, else skipped with
`"stream, not captured"`, `"file, not captured"` or `"not observed"` (an upload created before
`start()`); the final response's status and headers (a native redirect is one record, with
`finalUrl`); the response body as the app receives it (decoded), up to the cap, `totalBytes`
exact (Hopi's own count, replays excluded), also when the request names its own `Accept-Encoding`
(the app's, or Ktor's `ContentEncoding`): URLSession decodes whoever asked, and Ktor does not
decode again, while the record keeps the wire's `Content-Encoding` and compressed
`Content-Length` over the decoded body (the runtime-split plan's stage 10, R3), so no decoder
trusts a `urlsession` record's header (`heldCodings` skips them); downloads `"download"` with
their size and no bytes; binary and event-stream content types skipped by the same rule as the
plugin (`ResponseSkip` in core, mirrored in the library and compared by a test); `protocol` as
Ktor writes it (`HTTP/1.1`, `HTTP/2.0`); errors as `NSURLErrorDomain <code>: <description>`,
`"cancelled"` for a cancel; `durationMs` from the first `resume` to the network's end (not to the
app's delegate queue).
CFNetwork can hand `_didReceiveData:` the same chunk object twice (seen on a redirect and a
mid-body cancel); a chunk already counted is ignored by identity: kept chunks are compared
directly, chunks past the cap through a ring of four `__weak` references, which keep nothing alive
and read nil once freed. `countOfBytesReceived` is not used to cut a record: at
`_didFinishWithError:` it is still 0 or partial for uploads, redirects and downloads (measured).

**Coverage**, every row tested on the iPhone 16 simulator (iOS 18.2) and the iPhone 17 simulator
(iOS 27.0) unless marked: completion-handler data, upload (data, file) and download tasks with a
URL or a request, with and without a handler; `URLSession.shared`, default and ephemeral sessions;
full, partial, nil, `NSProxy` and subclass-calling-super delegates on the main and a background
queue; Swift `data(for:)`, `data(from:)`, `upload(for:from:)`, `bytes(for:)`, `download(for:)`
(XCTest target, iOS 27.0 only, see Sample app); sessions created before `start()` (their tasks
resumed after it are recorded; a task resumed before it is not, even if suspended and resumed
after it; created before and resumed after is); `HTTPBodyStream`; 204, 304, HEAD, a native
redirect, gzip (since stage 10 also with the request's own `Accept-Encoding`, plain and under
Ktor's `ContentEncoding`, in the Kotlin/Native tests on Gradle's simulator only); reset, refused,
timeout and cancel
(before the first byte and mid-body); 64 parallel uploads; an 8 MB body; Ktor Darwin (one record,
concurrent POSTs, a channel body, redirects recorded per hop because Ktor follows them itself).
Not recorded: WebSocket and stream tasks, `data:`, `file:` and custom-scheme loads, AVFoundation
media loading, WKWebView, `NSURLConnection`, raw sockets; background sessions take the metadata path while the app runs.

**Measured** (2026-10-24, simulator only, no physical iOS device; `benchmark/urlsession/`):
Hopi's own part of each hook, timed inside the library over sequential loopback requests on the
iPhone 17 simulator (iOS 27.0): `resume` 6 to 10 µs, `_didReceiveData:` 4.5 to 5 µs per chunk for
1 KB and 64 KB bodies (16 µs averaged over a 1 MB body's chunks, the one crossing copy of up to the
256 KB cap included), `_didFinishWithError:` 9 to 12 µs. On the iPhone 16 simulator (iOS 18.2): `resume` 4 to 6 µs (32 µs
averaged over the first, cold block), `_didReceiveData:` 2.7 to 10 µs, `_didFinishWithError:` 12 to
17 µs. Per request, capture on against off in
one binary (`ab.m`, 200 sequential requests, interleaved, 6 blocks per arm, host load high): wall
time from `resume` to the completion handler 466 to 476 µs on against 469 to 478 µs off at 1 KB
(one off block at 648 µs), 1036 to 1108 µs on against 1079 to 1096 µs off at 1 MB, so within the
off-to-off spread; CPU of the thread calling `resume` 21.7 to 22.2 µs on against 19.0 to 19.5 µs off
at 1 KB. Retained bytes per task in flight never exceeded the cap (262144 for an 8 MB body).
Simulator figures are an upper bound for CPU, not a device number.

**Verified end to end** (2026-10-24, iPhone 17 simulator, iOS 27.0, the sample's Debug app with Hopi
against the same Debug app built with `HOPI_ENABLED=false`, the "noop" build of these figures, which
then linked the noop twins: the scripts' `nohopi` arm since 2026-10-30; `benchmark/urlsession/e2e/`,
evidence in `build/evidence/urlsession/`): 19 URLSession shapes (`-verifyCapture`), 9 Ktor Darwin requests
(`-ktorVerify`) and the `ThirdPartySDK` file each appear exactly once through `hopi list/get/tail
--json`, matched against the dev server's own request log, all `source = "urlsession"`, none
`"ktor"`; method, URL, status or error, headers (Authorization redacted), request bodies and captured
response bytes match what the app read (SHA-256), truncated bodies match the server's first 256 KB;
the bytes every scenario read and the requests the server saw are identical on the noop build; the
os_log line carries `source`; the viewer of that day showed the rows as URLSession. Cost in the sample's
Debug build (Kotlin/Native debug framework, summary log on, bridge on, no client connected): wall
time per small loopback request 0.587 to 0.677 ms against 0.567 to 0.570 ms noop at steady state
(5000 sequential requests, 3 alternating rounds); 5 and 20 MB request plus read within the
noop-vs-noop band, 1 MB consistently about 0.8 ms (wall) and 4 ms (CPU) above noop (4 rounds);
process CPU per small request 915 to 1026 µs against 562 to 565 µs, of
which a `sample` profile puts about half in core's `HopiStore` consumer (a full `toList()` copy of the
retained list per batch) and the summary log line, not in the hooks. Idle with no client connected
every Hopi thread uses 0 µs over 60 s; with a `tail` connected the `hopi-bridge-writer` thread uses
about 0.35 ms of CPU per second while parked in `runBlocking` (`BridgeSession.writeLoop`): the
profile shows kotlinx-coroutines' `ThreadLocalKeepAlive` re-arming `Worker.executeAfter` on it. Since
the hardening pass (2026-10-24) the writer blocks on a dispatch semaphore instead (0 µs over 60 s with
`tail` connected), and process CPU per small request is 679 to 698 µs against 575 to 580 noop and
878 to 961 for the build before (iPhone 17 simulator, iOS 27.0; details in the design doc,
"Hardening"). After the speed fixes and their follow-ups (2026-10-25, the same simulator, 3 rounds
of noop / before / after / noop2, 40000 steady small requests per block, arm minus the mean of the
round's two noop blocks; `build/evidence/speed/final/ios/`): process CPU per small request +48 to
+81 µs (the tree before the follow-ups +51 to +86; noise noop2 − noop −43 to +37), median wall
within ±0.015 ms of noop; 1, 5 and 20 MB request plus read inside or near that session's wide
noop-vs-noop spread. Every `hopi-*` thread 0 µs over 60 s idle with no client, a tail, the desktop
and 10 rules; live tail latency over 2000 back-to-back requests p50 0.40, p99 3.9, max 8.8 ms.

## Android capture (`hopi-network`, the `io.github.felipekoga.hopi` Gradle plugin)

The plugin in the Android application module, `plugins { id("io.github.felipekoga.hopi") }`, and
`debugImplementation("io.github.felipekoga.hopi:hopi-network:<v>")` record every OkHttp
call and every `HttpURLConnection` of the app into the same store, whoever makes it: the app,
Retrofit, image loaders, a third-party SDK compiled long before (analytics, ads, crash reporting),
Kotlin's `URL.readText()`, Ktor's OkHttp and Android engines. No client, SDK or session is configured and no
code runs at startup. The full design, the reasons and the measurements are in
`docs/design/android-capture.md`; this is the contract.

**Build time, debuggable variants only.** The plugin (an included build, `gradle-plugin/`) registers
AGP instrumentation (`variant.instrumentation.transformClassesWith`, scope `ALL`: the app's classes
and every dependency's) with an ASM rewriter (`hopi-instrument`) for each debuggable variant, and for
no other, when the variant declares `hopi-network`: a release variant, or a debuggable one without
`hopi-network`, has no transform task at all.

1. In OkHttp's `RealCall` (`okhttp3.internal.connection.RealCall`, 4.x and 5.x; `okhttp3.RealCall`
   for 3.x: 3.14 is recorded, 3.12 and 3.13 are rewritten but the runtime, which needs 3.14's
   `RequestBody.isDuplex()`, leaves their chains alone), the one `invokevirtual OkHttpClient.interceptors()` becomes `invokestatic
   HopiOkHttpHooks.interceptors(OkHttpClient)` (the same stack effect), and the class gains
   `@HopiInstrumented`. The hook returns the client's own list while capture is off, and a
   read-only view with Hopi's interceptor last once it is on. It covers every client: subclasses,
   clients built by reflection or before capture started, `newBuilder()` copies. No list the app
   can read changes (`client.interceptors()`, the builder's, a copy's), unlike hooking
   `OkHttpClient` itself.
2. Every `URL.openConnection()`, `openConnection(Proxy)`, `openStream()`, `getContent()` and
   `getContent(Class[])` call site, and the same methods as method-reference handles of a
   `LambdaMetafactory` bootstrap, go to the static hook of the same name in `HopiUrlHooks`, which
   calls the real method and wraps an HTTP(S) connection (`java.net.URL` itself is a boot class no
   transform sees).

Each rewrite replaces one instruction or handle by one of the same stack effect, so frames are
copied, not computed, and no class hierarchy is loaded. Hopi's own classes are never rewritten.
The plugin adds no runtime: the app declares them, debug only (`debugImplementation` of
`hopi-network` and, for the monitors, `hopi-perf`), and each brings `hopi-core` as `api`, since
javac compiles the generated class inside the app and it names core's types, and core's provider
starts it. In every debuggable variant whose runtime configuration declares a runtime (this
module's dependencies, not transitive ones; see "Selecting the runtimes in a KMP project"), the
plugin generates the optional `hopi { }` block as a Java class whose constructor passes the global
settings and the tool list, each tool constructed with its own settings
(`NetworkTool(okhttp, urlConnection, rules)` when `hopi-network` is declared;
`PerfEntry(autoStart, hangThresholdMs, hangHeartbeat, remoteControl)` when `hopi-perf` is), which
the provider reads with one lookup. A debuggable variant that declares no runtime gets no
generated class and no transform, and the build prints a warning naming the dependency to add; a
runtime that reaches it only through another module writes the "no generated configuration"
notice at launch and starts nothing. The plugin uses strict version constraints for
debuggable build types. Only `hopi-track` is substituted, leaving `hopi-ktor` unchanged.
In non-debuggable variants the release guard rejects all Hopi modules except the
`hopi-track` noop on either classpath (see "Release guards"). `hopi { enabled = false }` gives no variant a transform or
a generated class; the guard still runs.

**Start.** `hopi-core`'s manifest declares `HopiInitProvider` (`initOrder` the highest, so it runs
before other SDKs' providers; the Android runtime's until the runtime-split plan's stage 4, with the
same package, which the rewriter never rewrites). Its first step checks `FLAG_DEBUGGABLE` in the
app's `ApplicationInfo`, failing closed without one: an app that is not debuggable gets one notice
line, whatever the configuration says, `not started: <package> is not debuggable (FLAG_DEBUGGABLE
unset); a Hopi runtime reached a non-debuggable build, check the app's dependencies`, and nothing
else (the run-time half of principle 1's guard). Then it reads the generated configuration with
one `Class.forName` (no generated class, as with a runtime added without the plugin: one notice
line, `not started: no generated configuration; apply the io.github.felipekoga.hopi Gradle plugin to the app`,
and nothing starts), registers core's current-activity callbacks (see Performance monitors) and
runs the start sequence with the generated tool list. The network tool looks `RealCall` up by name
without initializing it and sets the started flag; the store installation (`CaptureInstallation`,
the same semantics as the Ktor plugin's recorder and URLSession capture) is made by the first
recorded request, on its thread, unless `agentBridge` made it at start on the `hopi-start` thread;
the Ktor plugin's recorder, which the network tool registers, makes the start's installation at
each client's install (see "Ktor plugin"). With
`summaryLog` the provider writes one notice line with its own duration on the main thread, in
parts: `android capture started (<notes>, <total> us; config <n> us, network <n> us, perf <n> us)`,
the notes being the tools' (`okhttp instrumented`). The line marks the end of the start sequence,
whatever tools ran: without the network tool (no `hopi-network` declared) it has no `network`
part, and without perf's no `perf` part; its prefix stays for the device runs that read it.

Every runtime (`hopi-network`, `hopi-perf`) takes `hopi-core` (as `api` on Android, so the
generated class compiles against it; the thin `hopi-ktor` no longer does, since stage 10), so an
Android app that links one without the plugin
merges this provider too, an accepted consequence of moving it to core: each launch of its debug
build pays that one failed `Class.forName` on the main thread (a `ClassNotFoundException`) and
writes the no-generated-configuration notice, and a non-debuggable build that links one writes
the not-debuggable one. Nothing starts; the Ktor plugin the app installs records nothing (no
network tool registered its recorder), and `HopiRules` does nothing, since no start registered
its runtime.
Nor does `HopiPerf`, since the runtime-split plan's stage 8: only perf's tool registers its
runtime, and on Android only a generated configuration with `hopi-perf` declared lists that tool,
so without the plugin (or without `hopi-perf`) every `HopiPerf` call is inert and nothing reports it, where before its
first call created the runtime.

**Observe only** (until the developer adds a rule; see "Rules"). The interceptor runs as the last application interceptor: it sees the request as
the app's interceptors left it, DNS, connect and TLS failures, cache hits and WebSocket handshakes,
and the response as the app receives it (decoded). It wraps a request body in a delegating body
that copies what OkHttp writes during the first complete `writeTo`, so a one-shot body is still
written once, by OkHttp, and captured (duplex bodies are skipped); it wraps a response body in a
delegating body whose source copies what the app reads, up to `maxBodyBytes`, and counts the rest:
no `peekBody`, no read-ahead, so a long poll or an event stream reaches the app as fast as without
Hopi (tested by holding a body's second half on the server until the app has read the first). A
failure is recorded and rethrown unchanged. `HttpURLConnection` and `HttpsURLConnection` wrappers
delegate every overridable method of the compile SDK's classes (a test reads `android.jar` and fails
on a missing one), never call a delegate method the app did not call except reading the request
before the first connecting call and the cached status and headers after it, and tee the input,
error and output streams the same bounded way. A connection OkHttp implements
(`okhttp-urlconnection`) is left unwrapped, since the interceptor records it.

What the app can observe differently: `request.body`/`response.body` below Hopi's interceptor (and
in `response.request`) are Hopi's delegating classes, and a wrapped connection's class is Hopi's,
so `instanceof` checks on them or reflection on `HttpURLConnection`'s private fields behave
differently. Headers OkHttp's `BridgeInterceptor` and the platform stack add themselves (`Host`,
`User-Agent`, `Accept-Encoding`, `Cookie`) are not recorded, as on iOS.

**One record per request.** The Ktor plugin's recorder (`hopi-network`'s, which the network tool
registers; see "Ktor plugin") defers to Android capture through `PlatformCapture`, the only
platform recorder that covers an engine since the runtime-split plan's stage 10 (iOS's Darwin
cover went with the plugin's iOS recording): the network tool covers `io.ktor.client.engine.okhttp.`
only when `RealCall` carries the annotation (and links: 3.14 or later), and
`io.ktor.client.engine.android.` only when the generated configuration says the plugin rewrote that
engine's `URL` calls, so the recorder can never defer to capture that is not there (an unknown
OkHttp version writes a notice line and the recorder keeps recording, `source = "ktor"`). The tool
covers before it registers the recorder, so no Ktor request is in flight when an engine becomes
covered. One exception keeps the body as the app reads it: a request of a covered engine that
names its own `Accept-Encoding` (the app's, or the one Ktor's `ContentEncoding` adds) gets its body
from OkHttp or the platform connection still encoded, so the recorder, which takes over on the
header alone, records it itself (`"ktor"`: decoded when the client installs `ContentEncoding`,
still encoded otherwise) and marks it with `X-Hopi-Pass-Through`, which the interceptor removes
before sending (the wrapper never sets it) and which makes them record nothing for that request.
The app's own OkHttp interceptors see the marker on those requests; the wire does not. Ktor
disables OkHttp's redirects, so a Ktor redirect is one record per hop; OkHttp's own redirects and
retries are one record, with `finalUrl`.

**What a record holds.** `source = "okhttp"` or `"urlconnection"`; method, URL and headers as the
interceptor (or the connection before connecting) saw them, with the body's `Content-Type` when only
the body names it; the request body up to the cap (`"duplex, not captured"`, `"not sent"` when
`writeTo` never ran, `"incomplete"` when it threw); status, headers, `protocol` (`HTTP/1.1`,
`HTTP/2.0`; for `HttpURLConnection` from Android's `X-Android-Selected-Protocol`) and `finalUrl`;
the response body as the app read it, up to the cap, `totalBytes` exact; binary and event-stream
types not kept (`ResponseSkip`) but counted as the app reads them, so their record ends with the
body (exact size and duration, a failed download is `Failed`, an SSE stream stays `Pending` until
the app closes it); a failure after the response keeps it, with what arrived of the body; `durationMs` from the interceptor (or the first connecting call) to
the end of the body as the app reads it, not labelled "network". A body the app closes without
reading a byte is `Complete` with the body `"not read"`, one closed part-way is `Failed`,
`"cancelled"`, one read to its declared length and closed is `Complete`; a body nobody reads or
closes stays `Pending`, as with the Ktor plugin.

**Threads.** The app's request thread allocates the per-request state, copies body bytes below the
cap as its own reads move them (bounded blocks per body, the first allocated by the first copy: one
block of the `Content-Length`'s size when it is known, at most the cap, else 8 KB and then blocks of
up to 64 KB, so growing never copies what was kept) and queues the record itself twice
(`store.submitStart`, then `store.submitEnd`). The store's consumer thread builds the records
(converts headers, joins each body's blocks into one array), applies them and writes the summary
line in the same pass. The main thread runs only the provider; if an app reads a body on the main
thread, its bounded copy runs there, as with the Ktor plugin.

**Not recorded:** shaded or relocated OkHttp, code outside the APK (Play services dynamite modules,
code loaded at run time), Cronet's native API, WebView, `DownloadManager`, native HTTP stacks,
processes other than the main one, requests made before the provider runs, `URLConnection`s
obtained by reflection or through a `MethodHandle` constant, WebSocket frames.

**Release.** Non-debuggable variants have no instrumentation or Hopi manifest entry.
The release guard allows only the matching `hopi-track` noop (see "Release guards").
`:sample:androidApp:verifyReleaseHasNoRuntime` checks it on the sample's release APK and AAB, and the plugin's
TestKit tests (`:gradle-plugin:hopi-gradle-plugin:functionalTest`, part of the root `check`) build
fixture apps with AGP and check that a debug APK is instrumented and a release APK untouched, with
no Hopi class, its guard run; that an app without OkHttp builds and is instrumented; that
an app that declares only `hopi-perf` gets no transform and a generated configuration naming
perf's tool alone, and one that declares no runtime gets no transform, no generated configuration,
no Hopi class and the build warning; and that Hopi named for release by project, by coordinates or
through a library fails the release build in its guard, before any dex task.

**Measured** (2026-10-24, API 35 emulator, debuggable builds against the same app built
with `hopi { enabled = false }`, interleaved, the "noop" build of these figures, which then linked
the noop runtime and twins: the scripts' `nohopi` arm since 2026-10-30; details in the design doc):
the calling thread's CPU per small request +85 to +95 µs (OkHttp 259 to 345 µs, `HttpURLConnection` 116 to 208 µs), wall time
per small loopback request +350 to +390 µs (about 1.1 to 1.5 ms); a 300 KB body copied to the 256 KB
cap +250 µs (OkHttp) and +170 µs (`HttpURLConnection`) of CPU; cold start 1200 ms median against 1152 ms for the whole debug
Hopi (Ktor plugin, UI, bridge and capture); the provider itself 5.4 ms median (2.9 to 15.4 ms) on a
debuggable build, most of it loading core's and Kotlin's classes, above its 1 ms target (open). Raw
data in `benchmark/android-capture/2026-10-24/`. After the hardening pass (records built and logged on the store's
consumer thread; design doc, "Hardening"), with no logcat reader during a
block: wall per small request +68 to +84 µs (was +135 to +168 in the same session), the calling
thread's CPU +65 to +74 µs (was +77 to +91), process CPU +183 µs (was +460). The calling-thread
target of 30 µs is not met: about 25 µs of it is the futex wake of the parked store thread. Those
requests ran back to back, which hid a second wake: a spaced request also woke the parked store
thread at its start. Since 2026-10-25 a start wakes it only while a viewer is attached (design doc,
"Review fixes", which has the spaced and back-to-back numbers). Speed fixes (2026-10-25, raw data in the ignored
`build/evidence/speed/fixes/`): with no viewer attached a terminal write only marks the work while
the store's consumer dozes in its 50 ms batch window (Store, above), recorders queue themselves
(no `Deferred` or lambda per hand-off), the `application/json` type skips the `ResponseSkip` scan,
the interceptor list view is cached for the last four clients (so an app whose API and image clients interleave still hits), the pass-through header is scanned for only once the
Ktor plugin used it, and the `URLConnection` record's URL text is made on the store's thread.
Back to back on the same emulator, capture minus noop: the calling thread's CPU +17 to +30 µs for
OkHttp (was +49 to +65) and +23 to +27 µs for `HttpURLConnection` (was +67 to +76), median wall
+9 to +56 and −27 to +26 µs (was +52 to +83 and +69 to +103; noise noop2 − noop −15 to +43 and
−26 to +15), the store thread 0.07 timeslices and about 60 µs per request (was 1.08 and 92). Live
tail latency, with the viewer attached and so unbatched, stays at p50 6.2 ms, max 17 ms.
Re-measured after the follow-up fixes (the apply barrier, the crash flush, the four-client list
cache, the method looked up once per request for rules; raw data in the ignored
`build/evidence/speed/final/`), 4 rounds of noop / before / after / before + 10 rules / after + 10
rules / noop2: the calling thread's CPU, after − noop, +16 to +26 µs for OkHttp (median +21) and
+26 to +31 µs for `HttpURLConnection` (median +28.5; before, the same tree without these fixes,
+24 to +31), noise noop2 − noop −5 to +5 and 0 to +4 (on 2026-10-27, after the bug fixes, 8
rounds: medians +24 and +22.5 µs; android-capture.md, "Review fixes"). Median wall +9 to +19
and +14 to +29 µs, against a noop2 − noop band of −51 to +9 and −29 to +18: still about 10 to
30 µs above the noise, which is roughly the calling thread's own added CPU, so the wall target
cannot be met while that CPU stays above the band. 10 enabled, non-matching rules add −6 to +6 µs (median +2) on OkHttp,
inside the bench's CPU noise, and +6 to +19 µs (median +7.5; before +7 to +8) on
`HttpURLConnection`. `hopi-store` 0.23 to 0.35 timeslices and 226 to 251 µs on-CPU per counted
request (both stacks), unchanged. Idle: every `hopi-*` thread 0 µs and 0 context switches over
60 s with no client, a tail, the desktop's two connections, 10 rules, and 10 rules plus a tail.
Live tail latency (200 spaced requests): OkHttp p50 6.17, p99 10.2, max 11.2 ms (before 6.28 / 9.05
/ 9.60), `HttpURLConnection` 6.11 / 8.83 / 9.01 ms (before 6.04 / 8.78 / 8.80).

**Verified end to end** (2026-10-24) on the same emulator (`benchmark/android-capture/run.py e2e`): the fake SDK's
nine request shapes, `URL.readText()` and a Ktor request through the OkHttp engine each recorded
exactly once (summary log and `hopi list`/`get` over the bridge, matched against the dev server's
log), with the right source, the SDK's own headers and the request bodies the server received; the
noop build sends the same requests and records nothing.

## Rules (`hopi-core` engine and runtime; `hopi-api`'s `HopiRules`; every recorder)

A rule matches a request and changes what happens to it: **mock** (a response made up in the app,
no network), **fail** (`timeout`, `reset`, `unknown-host`, `cancel`, as the source's own exception
or `NSError`), **delay** (before the request and/or before the response, each 0..120 s, optional on
any rule) or **edit** (method, host, port, path, query, headers, body of the request; status,
headers, body of the response). Replay (re-sending a recorded request) was removed from the
product; it is in the backlog with no priority (docs/ROADMAP.md, "Replay (no priority)"). The full
design, the reasons and the rejected alternatives are in `docs/design/rules.md`; this is the
contract.

**Engine** (`dev.koga.hopi.core.rules`, all `@HopiInternalApi`). `RuleEngine` holds the rules as
added, the revision and the compiled `RuleState` in one immutable book behind one atomic reference.
A mutation publishes all three with a single compare-and-set. Revision notifications only advance,
even when concurrent writers finish out of order. `RuleState.EMPTY` is
published whenever no enabled, unexhausted rule exists, so a recorder's
whole cost without rules is one volatile read and one reference comparison
(`if (state === RuleState.EMPTY)`). At publish each source gets only the rules it can apply
(`Capabilities`), so a rule never matches where it cannot be applied and nothing checks
capabilities per request. What a source cannot do of a rule is listed with it (`unsupported`,
`applies` false for an exclusion, true for a stated difference) for the sources the rule names,
or, when it names none, for those that can record on the platform (an expect/actual set: Ktor,
OkHttp and `HttpURLConnection` on Android; URLSession on iOS, where the Ktor plugin installs
nothing since the runtime-split plan's stage 10; Ktor on a plain JVM). So on iOS a response edit,
or a before-response delay on a real request, that names no sources applies nowhere
(`Capabilities.appliesNowhere`), yet the hosts show it active, as before: they mark a rule
inactive only when the sources it names all exclude it, since its line does not carry the
platform; its `unsupported` entry for URLSession is the only sign. The first enabled rule that
matches and still has `times` left wins (higher `priority` first, then the newest); a claim is
one compare-and-increment of the rule's shared hit counter, and the claim that exhausts a rule
republishes the state without it.
Matching reads each stack's own request objects through a `RuleRequest` view, allocated only when
the state is not `EMPTY`. Globs are compiled at `add` (two-pointer matching, patterns at most 256
chars). Limits: 64 rules, 1 MiB per body, 8 MiB of rule bodies in all, 32 headers per side, 8
query and 8 header predicates. On iOS each publish also hands the URLSession
rules, compiled to C structs, to the Objective-C library synchronously (`hopi_us_rules_publish`),
whose matcher is a second implementation checked against the same JSON vectors as the Kotlin one
(`commonTest` resources); the hit counters live in C memory there, shared by both sides: core's
own `hopi_hits` library (`hopi-core/src/nativeInterop/objc`) creates and releases each rule's
counter, and `hopi-network`'s URLSession library retains it and claims it through
`hopi_hits_claim` (since the runtime-split plan's stage 9; before, the counter was the URLSession
library's).

**Who applies a rule: the recorder.** Exactly one layer records each request (`PlatformCapture`'s
one-record rule), and only that layer reads the rules for it: the Ktor plugin's recorder returns
before reading them for a request a platform recorder covers, and the interceptor and the wrappers
apply nothing to a request the recorder keeps (`X-Hopi-Pass-Through`). A rule can never be applied
twice, and a record's mark always describes what its recorder did. The Ktor column is the
recorder's, on Android and the JVM: on iOS the plugin installs nothing and URLSession rules Ktor's
Darwin engine like any session.

| | Ktor plugin (Android, JVM) | OkHttp | `HttpURLConnection` | URLSession |
| --- | --- | --- | --- | --- |
| mock, fail | yes | yes | yes | yes; not background sessions; not sessions created before `start()` (`URLSession.shared` excepted) |
| delay before request | yes | yes | yes | yes (a deferred `resume`; adds to the session's timeouts) |
| delay before response | yes | yes | yes | with a mock or fail only |
| edit request | yes | yes | yes | yes, for tasks from the hooked factories; a body only for `HTTPBody` and upload-from-data |
| edit response | yes | yes | yes | **no** |

Where it applies: the Ktor plugin's recorder at `HttpSendPipeline.Monitoring` (an edit rewrites
the builder before the record's snapshot; a mock builds the call without calling the engine);
OkHttp in the instrumented application interceptor (a mock answers without `proceed`; a
before-response wait checks for cancel every 50 ms, only while a delayed request waits);
`HttpURLConnection` in the
wrappers (a mock never connects the delegate; a URL edit builds a new delegate with the app's
`SSLSocketFactory` and `HostnameVerifier`); URLSession in `HopiUSRuleProtocol` (mock and fail,
delivered on the run loop of the thread that called `startLoading`, never cached) and the factory
and `resume` hooks (edits, delays).

**Marks.** A ruled record carries `ruleId` and `ruleApplied` (see Data model) and holds the request
as sent and the response as delivered to the app. A mock's record has
the recorder's `source`, `protocol` null and a duration that includes the delay; a fail's is
`Failed` with the exception the app saw. A Ktor client over a platform source (on Android every
request the recorder does not keep) sees that source's exception as its engine maps it, the same
with `HttpTimeout` installed (the runtime-split plan's stage 10, R4, on the host): `timeout` a
`java.net.SocketTimeoutException` ("Socket timeout has expired", OkHttp engine) or Ktor's
`ConnectTimeoutException` (Android engine), `reset` `SocketException: Connection reset`,
`unknown-host` `UnknownHostException`, `cancel` `IOException: Canceled` (OkHttp engine) or
`SocketException: Socket closed` (Android engine); the recorder's own fails (the requests it keeps,
and every request on the JVM) are `HttpRequestTimeoutException` with `HttpTimeout` (else Ktor's
`SocketTimeoutException`), `SocketException("Connection reset")`, `UnknownHostException(host)` and
`CancellationException`. A mocked 3xx, 401 or 407 is followed by Ktor's `HttpRedirect` and `Auth`
over every source (R4: `Auth` retries a mocked 401 once), each follow-up a record of its own.

**Security.** No action contacts the network outside the app's own stack: a mock and a fail
contact nothing; an edited request goes through the app's client or session with its own TLS,
certificate pinning, verifier, proxy and challenge delegate. Hopi offers no action that changes
trust, a verifier, a proxy or a challenge answer. The scheme cannot change; an edit that changes
the origin removes `Authorization`, `Proxy-Authorization`, `Cookie` and every redacted header
unless it sets them itself. Mocks and response edits never set a cookie (`Set-Cookie` rejected)
and never enter an HTTP cache. OkHttp's and `HttpURLConnection`'s caches sit below Hopi and the
URLSession protocol answers with `NSURLCacheStorageNotAllowed`; for a cache above the stack (Ktor's
`HttpCache`, which in the runtime-split plan's stage 10 experiments stored a platform mock, a body
edit and a header-only edit and served them after the rule was gone, R5) every platform mock and
response edit carries `Cache-Control: no-store` in place of any the rule or the server gave
(`ResponseEdits.noStore`), unconditionally, since a platform rule cannot see such a cache: so an
app cannot exercise its own HTTP cache through a rule-set `Cache-Control` on OkHttp,
`HttpURLConnection` or URLSession. The Ktor recorder, which sees its client, does the same only
when the client has `HttpCache`. Blobs live in memory only. The
rules, their bodies included, are saved to `rules.json` in the app's private storage (debug builds
only, not fsynced; the file can hold tokens and personal data) after each change and
restored at start (`RulePersistence`; docs/design/rules.md, "Persistence"), unless turned off; no
rule comes from any other file, an intent, a deep link, a launch argument or an environment
variable, and the only ways in are the authenticated bridge and `HopiRules`.

**Observable differences while a rule applies**, stated rather than hidden: `task.originalRequest`
is the edited request; `configuration.protocolClasses` lists Hopi's class; a delayed URLSession
task reads `Suspended` during the delay and its timeouts start after it; an OkHttp mock has no
handshake and skips the cache and network interceptors; a mocked 3xx, 401 or 407 is not
followed by OkHttp, `HttpURLConnection` or URLSession themselves (their follow-up logic is below
Hopi) and is followed by a Ktor client on any source (Ktor's is above it); an `HttpURLConnection`
mock has no certificates; a mocked URLSession upload reports no send progress; a platform mock or
response edit carries `Cache-Control: no-store` in place of the rule's or the server's.

**Switch.** Each recorder has `rules: Boolean = true` (the network tool's: on iOS and the JVM
`HopiStartConfig`, which hands it to the network tool; the Gradle DSL's
`hopi { network { rules = … } }`, generated into `HopiGeneratedConfig`; and each Ktor client's
`HopiConfig`). False means that recorder never reads the rule state and, on iOS, injects no
protocol and hooks no factory. The network tool's switch also covers the Ktor plugin's recorder it
registers (on Android and the JVM): a request that recorder records is ruled only when both its
client's `rules` and the network tool's are true, and `RuleEngine.recorderStarted` gets that AND;
a client's `rules` covers only the requests the recorder records of it, so a Ktor request a
platform capture records (on Android an OkHttp-engine or rewritten Android-engine request that
names no `Accept-Encoding` of its own, on iOS every Darwin request) follows the network tool's
switch alone. The engine and `HopiRules` stay; `hello` says `"rules":false` when every recorder
that started has it off, and the bridge then answers rule commands `UNSUPPORTED`.

**Surfaces.** Bridge commands (Agent access, "Wire protocol"); the CLI's `mock|fail|delay|edit add`,
`rules ls|rm|clear|enable|disable|reset` (Agent access, "CLI"); `HopiRules` (Consumer API); the
macOS viewer's Rules view and its mock of a request's response (see "macOS viewer").

**Compatibility.** The bridge's `"protocol"` stays 1, so a current CLI keeps working with a new
app and the other way round. A new host sends rule commands only to an app whose `hello` said
`"rules":true` (older apps omit it: "this app's Hopi does not support rules", exit 4); an older
app answers a rule command `BAD_REQUEST` ("unknown cmd", or "malformed JSON object" for a nested
one) without changing its state. A new app answers a `replay` line the same way: the command was
removed (docs/ROADMAP.md, "Replay (no priority)"). `{"type":"rules"}` notices go only to a `tail`
that asked for them, so an older client never sees an unknown line type, and the new record fields
are additive (older decoders ignore them; a new decoder reads their absence as null). On Android the generated
`HopiGeneratedConfig` gained the `rules` argument, so the plugin and the Android runtime
(`hopi-network`) must come from the same Hopi version, as they always do (the plugin holds every
Hopi module of a debuggable build type at its own version).

**Release.** No release build contains the engine and the rules runtime (`hopi-core`) or, since 0.3.0,
the API (`hopi-api`'s `HopiRules`): code that adds rules is debug-only code, in `src/debug` on Android
and behind `hopi.iosRuntime` or `#if DEBUG` on iOS. Both release guards refuse either module (see
"Release guards"). In a debug build with no runtime registered, `HopiRules` answers `-1`,
`false` or an empty list (its block and builders still run). `hopi-api` replaced `hopi-rules` in the
runtime-split plan's stage 7 (2026-10-28); its ABI dump holds the consumer API alone (its
`@HopiInternalApi` declarations excluded), the declarations `hopi-rules` had.
`:sample:androidApp:verifyReleaseHasNoRuntime` expects no Hopi type in the APK or AAB, and
`verifyDebugCapture` requires `:hopi-api` and
`RuleEngine` in the debug APK; `:sample:shared:verifyIosReleaseExcludesCapture` fails on any
`HopiUSRuleProtocol`, `_hopi_us_rule` or `_hopi_hits_` symbol and the rule queue's label, which
`verifyIosDebugIncludesCapture` requires.

## Performance monitors (`hopi-core` model; `hopi-perf`)

Design: docs/design/perf-monitors.md. Built: the core model, its JSON and bridge commands, the log
lines, `hopi-api`'s `HopiPerf` over `hopi-perf`'s runtime (until the runtime-split plan's stage 8,
`hopi-perf` held the Kotlin API), the Android monitors, the iOS monitors,
the surfaces (CLI, `hopi-connect`, the desktop Perf panel), and the
sample's perf lab and bench (see "Sample app"), verified on the Android emulator and the iOS
simulator. Measured costs (2026-10-25, emulator, debug build; design, "As built", stage 4):
nothing started is identical to the noop build of that day (0 CPU, 0 wakes idle); frames add
nothing measurable on the main thread; hangs' Looper printer adds +6.2 to +6.5 µs per main-thread message and +29 µs per
`Dispatchers.Main` resume (the framework formats the dispatch line for any printer) and nothing
while idle; the heartbeat adds nothing per message and, idle, 8 wakes per second on each of its two
threads at 250 ms (one beat per `threshold / 2`; 7.8 to 7.9 each on the emulator, 2026-10-27, and
4 each before its cadence was fixed) with 110 to 160 ms of watchdog CPU per minute; the sampler
wakes once per interval at about 1 ms of CPU per tick.

- **Off is free.** Nothing runs until a monitor starts: no thread, no listener, no lifecycle
  callback of perf's own, no monitor class loaded. Perf's tool `PerfEntry` (on Android the
  generated tool list names it when the app declares `hopi-perf`, on iOS `hopi-start`'s
  `Hopi.start` lists it unless its `perf` is false; the only start of perf since the runtime-split
  plan's stage 8) registers one `PerfController` in core's `PerfHook` and `HopiPerf`'s runtime in
  `hopi-api`'s registry, and creates the model, whose rings are allocated at their first write
  (none before a monitor writes). On Android's main thread the tool names no monitor class: the
  backend it creates only forwards to the monitors' holder, which the first start creates. An app
  without `hopi-perf` only ever loads `PerfHook` (the bridge's `hello` reads it). On Android the
  provider also registers core's one `ActivityLifecycleCallbacks` whatever tools are listed: it
  keeps the resumed activity in `CurrentActivity` (a weak reference, cleared when it pauses or is
  destroyed), so a frames or hangs start attaches to it at once, and it runs only on lifecycle
  events, with no thread and no timer.
- **Model** (`dev.koga.hopi.core.perf`, all `@HopiInternalApi`): series rings of primitive arrays
  (`frames`, `cpu`, `memory`, 1200 points), one event ring per kind (jank 1000, stalls 1000, hangs
  100, memory events 200, the previous ANR 1), process-wide `seq`, summaries since start
  (frame-time histogram for p50/p90/p99, hang count/total/worst, CPU average/max, resident
  min/max). Frames are bucketed per second with no timer: only a second strictly in the past is
  closed (by a later frame, the sampler's tick or a reader). Listeners get closed seconds, samples
  and events, never per-frame writes.
- **Hang detection** is a pure state machine (`HangDetector`) over a packed 64-bit busy state
  (`BusyState`: 24-bit sequence, 40-bit start), driven by `HangWatchdog` on `hopi-perf-hang`:
  untimed while the main thread is idle, one doze of one threshold after a unit, timed to the
  unit's deadline while busy; stacks at 1x/2x/4x, discarded when the sequence moved during the
  capture; an oversleep beyond one threshold moves the start (no false hang from a frozen
  process); a detection under a debugger takes no stack and is not counted. The detector and
  watchdog read the busy state through `MainBusy`, which `BusyState` implements in Kotlin
  (Android) and `hopi-perf` implements over C-owned state on iOS; a platform whose stacks are raw
  addresses (`HangPlatform.symbolicate`) has the event recorded and logged raw first, and named
  only once the hang's unit ended (iOS `dladdr` takes the dyld lock, which a hung main thread may
  need to finish its unit). Under a remote lease the watchdog still parks before its idle sleep
  (the lease only bounds it), so a hang that starts while a lease runs is seen.
- **Frames, Android.** A frame's own time is `TOTAL_DURATION` less its wait before it started
  (`VSYNC_TIMESTAMP - INTENDED_VSYNC_TIMESTAMP`), and a frame that started late is held to the last
  on-time frame's `DEADLINE` (API 31+; the refresh rate's interval below): read from the intended
  vsync, a late frame carries the wait in both, and frames that each block 100 ms read as 1 janky
  frame in 30 on the emulator. Janky over twice the deadline, slow over it, frozen over 700 ms.
- **Android** (`hopi-perf` androidMain): the Looper printer set and cleared by posted messages (the
  stop message clears it only if Hopi's printer dispatched it), the input bracket (a delegating
  `Window.Callback` per started activity, removed only when still on top), FrameMetrics on
  `hopi-perf-frame` (nice 5; attach only with a decor view, software windows reported), the
  sampler `hopi-perf-samp` (nice 5; `Process.getElapsedCpuTime`, Hopi's own share from each perf
  thread's CPU clock before it parks, heaps, RSS from a kept-open `/proc/self/statm`, ART GC
  stats; `/proc/self/task` only while watched), `ComponentCallbacks2` while memory runs, PSS on
  demand at most once per 10 s, the previous run's ANR (API 30+) read once on the watchdog thread.
- **iOS** (`hopi-perf` iosMain plus the native library `src/nativeInterop/objc/hopi_perf.m`, built
  per target and embedded in its cinterop klib like `hopi-network`'s URLSession library): two
  `CFRunLoopObserver`s on the main run loop for the common modes, written in C (begin at the lowest
  order for `AfterWaiting | BeforeTimers | Exit`, end at the highest for `BeforeWaiting`), publish
  the same packed busy state as Android's and enter Kotlin only for a unit over twice the frame
  deadline (a `stall`, frames tier 1; the deadline from `UIScreen.maximumFramesPerSecond`, capped
  at 60 Hz without `CADisableMinimumFrameDurationOnPhone`). Hangs add the watchdog
  `hopi-perf-hang` (an `NSThread` at the user-initiated QoS running core's `HangWatchdog`, parked
  in C calls on a semaphore of its own); a capture suspends the main thread, reads its registers,
  walks frame pointers within the stack's bounds (Swift async flag cleared, return addresses
  stripped with an explicit pointer-auth mask) and resumes it, with nothing allocated, locked or
  run in Kotlin in between; `dladdr` names the addresses afterwards. The sampler `hopi-perf-samp`
  (utility QoS) reads `task_info` (CPU of terminated and live threads, `phys_footprint`),
  `os_proc_available_memory()` and Hopi's own share; the per-thread list is `task_threads` while
  watched, every port deallocated. Memory adds the memory-warning notification and a
  memory-pressure dispatch source. Frames tier 2, a `CADisplayLink` writing the frames series with
  its callback cadence, runs only while frames runs and a viewer asks for it
  (`PerfController.watchCadence`, counted; `perf.tail` with `"fps":true`). A launch argument
  `-hopiPerf frames,hangs` is read once, by the first start of iOS's perf tool. PSS does not exist
  there.
- **Owners and leases.** A monitor runs while code, a lease (`perf.start`, `ttlSec` 600 by
  default, 0 no expiry) or a `perf.tail` session holds it; a lease's expiry rides an existing perf
  thread's timed wait (or one delayed message on the frames thread when frames runs alone).
- **Log lines** (`emitPerfLogLine`): logcat tag `HopiPerf`, os_log category `perf`, JVM stderr;
  `{"hopi":1,"perf":"hang|jank|memory|anr|sample|notice",…}`, never an `"id"`; at most 5 per
  second (excess counted in a `notice`), jank once per second with a janky frame, `sample` every
  10 s.
- **Bridge.** `hello` gains `"perf"` and `"perfControl"` (absent on older apps, read as false).
  `perf.start`, `perf.stop`, `perf.status`, `perf.snapshot`, `perf.event`, `perf.tail` are all
  accepted only after `hello` (they count as write commands); `UNSUPPORTED` without a controller,
  for a monitor the platform lacks, or a start/stop with `remoteControl = false`; `LIMIT` for a
  value out of range. Replies: `perf.status`, `perf.series`, `perf.frames`, `perf.summary`,
  `perf.event`, `perf.sample`, `perf.threads`, `perf.pss`, then `end` for a snapshot.
- **Release.** A release build holds neither `hopi-perf` nor, since 0.3.0, `hopi-api`'s `HopiPerf`.
  On Android the app declares both for debuggable build types only (`debugImplementation`), and the
  plugin substitutes nothing for them; a module that names either for a release build fails it in the
  release guard (see "Release guards"). `verifyReleaseHasNoRuntime` expects no Hopi type in the release
  APK or AAB. `verifyDebugCapture` requires `PerfEntry` and the calls the monitors are built on
  (`Window.addOnFrameMetricsAvailableListener`, `Looper.setMessageLogging`).
  `hopi-perf`'s dumps are empty (its
  public declarations are all in `dev.koga.hopi.perf.internal`, excluded), and `hopi-api`'s hold
  `HopiPerf`.
- **Surfaces.** `hopi perf start|stop|status|snapshot|tail` and `hopi hangs` (see "CLI");
  `hopi-connect`'s `PerfClient`, decoders and `RemotePerf` (the rows of `hopi perf snapshot`); the
  macOS viewer's Performance view. Each reads the
  model only while shown: a listener registered while streaming, removed after, and no timer
  anywhere.
  The per-thread scan is counted across viewers (`watchThreads`), like the iOS cadence.

## Accessibility audit (`hopi-core` controller; `hopi-a11y`)

`hopi-core` holds only the seam: `A11yController` (`audit()`, `tree()`, each one JSON line, or why
there is none) and the write-once `A11yHook` the bridge reads. `hopi-a11y`'s tool, listed by the
generated start configuration when the variant declares it (on iOS, `hopi-start` with
`HopiStartConfig.a11y`), registers the controller and, on Android, follows which Activity is
resumed. It reads nothing until asked. On iOS it walks every window of the app's scenes. Checks, limits, the API 34 floor and the
measured cost: docs/design/accessibility-audit.md. The walk, the checks and the JSON are plain
Kotlin over a `NodeSource`, so they are tested without a device.

## cURL export

`toCurl(transaction, redaction)`: `curl -X METHOD 'url'` (`curl -I 'url'` for a `HEAD` without a
body, since `-X HEAD` makes curl wait for a body), one `-H` per header in order (`-H 'Name;'` for an
empty value, which curl would otherwise not send), POSIX
single-quote escaping (`'` becomes `'\''`), `--data-raw` for text bodies, `--data-binary` with a
note for non-text, `--compressed` when the request advertised gzip/deflate/br. Truncated or skipped
request bodies and multipart requests produce a cURL with a leading `# warning:` comment line
instead of a silently wrong command. `Content-Length` and `Transfer-Encoding` request headers are
not emitted, since curl frames the body it sends; a `# note:` line says so when the captured
`Content-Length` differs from the bytes the command sends, and whenever `Transfer-Encoding` is
dropped. Redacted header values become `<redacted>`, and the URL is the redactor's (userinfo and
redacted query values masked).

The command is one line; comment lines precede it. A method that is not a plain token is quoted.

`toCurl(transaction, redaction, maxChars)` bounds the command for a clipboard or a share sheet
(the UI passes 100 000): a text body that would not fit is cut at a code point, inside a closed
quote, with a `# warning: request body cut to its first N characters (B of T bytes) to fit the
copy; this command sends the cut body` line, so the copied command is still valid shell. A body
more than 4 bytes per char of the budget is decoded only up to that, so copying the cURL of a
16 MB upload costs 0.5 ms and 0.05x the body (was 9 to 25 ms and 4 to 9x, the whole command built
to keep 100k chars). When the URL and headers alone fill the limit the body is left out, with a
warning saying so.
A binary body is written as `--data-binary '@body.bin'` preceded by
`# note: binary request body (N bytes) is not inlined; save it as body.bin before running this command`.

## Agent access

AI agents get two channels.

### 1. Realtime log stream (any device, no setup)

With the summary log on (the start's `summaryLog`, the default; a Ktor client's `logSink = Summary`
starts it too), every completed or failed transaction emits one NDJSON line, no bodies:

```json
{"hopi":1,"id":42,"method":"GET","url":"https://api.example.com/users?page=2","code":200,"ms":183,"reqBytes":0,"resBytes":5120,"state":"complete"}
```

A failed transaction adds `"error":"…"` (at most 512 chars, cut at a code point boundary) after
`state`; its `code` is null unless the response arrived before the failure (then it is the status,
and `resBytes` what arrived of the body). A transaction whose recorder is known adds
`"source":"okhttp"` (or `"urlconnection"`, `"urlsession"`, `"ktor"`) right after `state`, before
`error`; it counts toward the line budget like the other fixed fields. A redirect inside the client
adds `"finalUrl"` after `source`.

The lines are written by a store event listener, on the store's consumer thread, in the same pass
that publishes the terminal snapshot: no thread of its own, no wake per line, and no line lost to a
slow collector (it used to collect `events`, which woke a coroutine per transaction). The line is
built in one reused builder and measured only when it may exceed the budget (more than a third of
it in chars); on iOS it is encoded once by the runtime's native encoder and handed to os_log
pinned, with its length (`hopi_os_log_bytes`, `%{public}.*s`), instead of a C string per line.
Measured per line, Kotlin/Native debug: 11.6 → 9.0 µs for the line plus its UTF-8 bytes (the
`String.cstr` conversion that went with it on the device, 23 µs in the profile, is gone); JVM
0.54 → 0.50 µs. On Android `Log.i` (one logd socket write) is most of what is left.
Not every line is a transaction: notice lines carry `"notice"` and no `"id"`, e.g.
`{"hopi":1,"notice":"…","dropped":N}` when the store had to drop terminal writes (N is the
running total). Agents must skip lines without `id`.
Occurrences of the request URL inside `error` are replaced with the redacted URL, here and on the
bridge.

- Android: `android.util.Log.i("Hopi", line)`. Agent: `adb logcat -s Hopi:I -v raw`.
- iOS: `os_log` with subsystem `dev.koga.hopi`, category `http`, `%{public}s`, default level.
  `os_log` is a C macro Kotlin/Native cannot call, so `hopi-core` ships a cinterop shim
  (`src/nativeInterop/cinterop/oslog.def`) with an inline C function that calls it. The def file
  includes the system headers in its body and filters them out, so the generated binding (package
  `dev.koga.hopi.core.internal.oslog`) is only `hopi_os_log_line` and `hopi_os_log_bytes`.
  Agent: `xcrun simctl spawn booted log stream --style ndjson --predicate 'subsystem == "dev.koga.hopi"'`.
- JVM: stderr.

Lines stay within a per-platform byte budget: 3999 UTF-8 bytes on Android and the JVM (logcat
limit), 1000 on iOS. The iOS value is measured: `IosAgentBridgeTest` emits summary lines of exact
sizes through the shim on an iPhone 16 simulator (iOS 18.2, Xcode 16.2), read back with
`xcrun simctl spawn booted log show --last 5m --style ndjson --predicate 'subsystem == "dev.koga.hopi"'`.
Lines of 1000 to 1015 bytes arrive intact; every longer one (1016, 1017, 1020, 1024, 2165 bytes)
arrives as its first 1015 bytes followed by `<…>`, which is no longer JSON. The budget keeps 15
bytes of margin below that cut for other OS versions. Physical devices have not been measured. A URL, a final URL and an error that do not fit
share the budget (each an equal share, a shorter one leaving the rest to the others; without a
final URL the URL and the error split as before), are cut at code point boundaries, and the line
gains `"urlTruncated":true`, `"finalUrlTruncated":true` and/or `"errorTruncated":true` as its last
fields. Unpaired surrogates are written as `\u` escapes, so a
line is always valid UTF-8. The bridge's summaries have the same shape with `"type":"transaction"`
in place of `"hopi":1` and the 3999-byte budget, plus `"reqHeld"`/`"resHeld"` after `state`
when the app holds fewer bytes of that body than its size (truncated, or skipped: `0`): what a
`get` would move, so a host viewer can budget its fetches. A body-free live copy keeps the number.
They also carry `"startedAt"` (epoch milliseconds), which places a request on the same time line
as log lines and analytics events; it is absent on an older app.

### 2. The bridge + CLI (full detail)

The app runs a bridge server; the host CLI connects to it.

#### Threat model

The bridge serves the developer of a debug build on their own machine. It trusts **the host user**
(any process running as the macOS or Linux user that runs the CLI or the viewer) and **adb** (the
adb server and whatever it is connected to). Every transport keeps out other apps on the device,
web pages that reach host loopback and anything that has neither the key nor the token; none tries
to keep out a process of the host user, which can read the same files the CLI reads. Out of scope:
other users of the same Mac, an adb server shared with others or reached over the network (adb over
Wi-Fi to a phone included: adbd forwards anyone who reaches it), and apps on the device that run
code as the shell uid (Shizuku and similar). Nothing needs a manual step: the CLI and the viewer
find each target, its key or token and its socket by themselves, so agents can use them
unattended.

- **Android:** `LocalServerSocket` on the abstract name `hopi.<process name>` (the
  applicationId for the main process, see below). No TCP listener; a key as the first line.
  Each accepted connection's peer uid (`LocalSocket.peerCredentials.uid`) must be the shell uid
  (2000, i.e. `adbd` forwarding) or the app's own uid; anything else is closed before any byte.
  (`adb root` makes adbd uid 0, which is refused.) On an API 35 emulator another app cannot even
reach the socket: SELinux denies `connectto` between `untrusted_app` domains of different MLS
categories (`avc: denied { connectto } … tclass=unix_stream_socket`, the caller sees
`IOException: Permission denied`), so the uid check is the second layer, not the only one. The CLI runs
  `adb forward tcp:0 localabstract:hopi.<applicationId>` (adb binds host loopback) and connects.
  **adbd forwards anyone.** Every connection through the forward reaches the app as uid 2000,
  whatever opened it on the host: another user's process, or a web page that posts to
  `127.0.0.1:<port>` (a blind cross-protocol request, whose lines would otherwise be parsed one by
  one). So, as on the token transports, the first line must be a key: the proof file (below) holds
  two lines, the proof `hello` shows and the key, both fresh per start; the CLI reads both with
  `run-as` before connecting and sends the key first, and a wrong, missing or other first line
  closes the connection before any byte is sent. A squatter that receives the key gains nothing:
  the key opens only this start's bridge, which a squatter's bind kept from starting, and the proof
  it would have to show stays in the app's private storage. No file means no bridge: the CLI
  reports the app as not running.
  **The name is not owned.** Abstract socket names have no owner and no permissions: any app may
  bind `hopi.<applicationId>` while the app is stopped, and adbd (not an `untrusted_app`)
  reaches it like the real bridge, so `hello.app` alone authenticates nothing. The app therefore
  proves itself: each start generates a 256-bit proof (the token generator), binds, then writes the
  proof to `<cache dir>/hopi/<process name>.proof` (the framework sets `java.io.tmpdir` to the
  cache dir before `Application.onCreate`, so core still needs no `Context`; owner-only file in an
  owner-only directory, temporary file renamed into place), and `hello` carries it as `"proof"`.
  Only peers that passed the uid check see it, and they could read the file anyway. The CLI reads
  the file with `adb exec-out run-as <package> cat cache/hopi/<process name>.proof` and
  requires `hello.proof` to equal it (constant-time compare; never printed), so a squatter, which
  cannot read the app's private storage, is refused before any of its lines reach stdout, and
  `clear` never reaches it. `run-as` works for debuggable builds only, which is where the bridge
  belongs. When the bind fails because the name is taken, the app deletes its stale proof file and
  logs `agent bridge failed to start: the abstract socket @hopi.<name> is already bound
  (another process, possibly another app, holds it; …)`; the CLI then reports the bridge as
  unverifiable. A squatter can still deny the bridge (it holds the name), never impersonate it.
  The key itself goes to whatever holds the name: a squatter learns this start's key, which opens
  nothing (the real bridge never started), and is refused by the proof check.
- **APKSim** (droidsim, [APKSIM.md](APKSIM.md)): the app runs as one macOS process, so adb forward,
  `run-as` and the uid check cannot work there. The CLI and the viewer detect APKSim from their own
  view of the host (the adb serial, the listening adbd and the engine process, all of this user),
  read the proof file as a host file and connect to the engine's host socket for `@hopi.<app>`;
  the key and the proof work as above. On droidsim the runtime reads the key line from any peer
  (`AndroidPeers`). Host trust mode is on by default, silent at run time (its risk is in APKSIM.md);
  `--no-trust-host-simulator` refuses it.
- **iOS simulator:** macOS caps `sun_path` at 104 bytes and simulator container paths are longer, so
  the bridge listens on `127.0.0.1` port 0 (loopback only, never `0.0.0.0`) and writes
  `{"port":N,"token":"…"}` to `<app data container>/Library/Caches/hopi/bridge.json`. The CLI
  finds it with `xcrun simctl get_app_container <udid> <bundleId> data`. Every connection must send the
  token as its first line: the 64 lowercase hex characters of `token`, nothing else. A wrong,
  missing (end of input), empty or oversized first line closes the connection before any byte is
  sent, whatever follows it. The token is 256 bits from the OS CSPRNG, never logged. `bridge.json`
  is written to a temporary file created 0600 and renamed over the old one (the directory is
  0700), and deleted when the bridge is closed or stops accepting (see Threads). Accepted sockets get `SO_NOSIGPIPE`, so a CLI that
  disconnects mid-write cannot kill the app. `hello` reports the bundle identifier.
- **iPhone over USB** (D10; the host side is tested, the phone side waits for the owner's
  hardware): the app's bridge is the simulator's, unchanged, `127.0.0.1` port 0 plus token, with
  `bridge.json` in `<app data container>/Library/Caches/hopi/` (the same code; that an app on a
  device binds loopback and writes there is assumed, not yet observed). No network listener is
  added: the host reaches the device's loopback through usbmuxd, Apple's USB multiplexer
  (`/var/run/usbmuxd`), whose `Connect` turns its socket into a byte stream to a TCP port on the
  device. The token is still the first line and still checked by the bridge (see the CLI's Targets).
  The os_log stream works there too.
- **JVM:** same as the iOS simulator (`127.0.0.1` port 0 plus token), with `bridge.json` written to
  a directory given by the system property `hopi.bridgeDir` (default
  `<java.io.tmpdir>/hopi/<pid>`, mode 0700, file 0600, the same temporary-file-and-rename
  write). `hello` reports the system property `hopi.appId`, else `"jvm"`. The bridge that
  `agentBridge` (on by default) starts registers a JVM shutdown hook that closes it, so `bridge.json` (and
  the per-pid default directory, once empty; a directory named by `hopi.bridgeDir` is kept)
  does not outlive a normal exit or SIGTERM; only SIGKILL leaves a stale file. It serves a JVM app
  that starts Hopi with `agentBridge` on (`hopi-start`'s `Hopi.start`, see "Consumer API"), and
  lets the CLI's integration tests drive the real server in-process with no device
  (`JvmAgentBridge.start(store, directory)` returns the port and file and can be closed).

**Android socket name.** Core's bridge gets no `Context` (the provider in `hopi-core`'s manifest
starts it without one, on the `hopi-start` thread with `agentBridge`), so the name comes from the
process: `Application.getProcessName()` on API 28+, else `/proc/self/cmdline` up to the first NUL.
For the main process, the only one the provider starts Hopi in (its manifest entry names no
`android:process`), that is the applicationId. The CLI requires `--app`.
Verified on an API 35 emulator (google_apis_playstore arm64): the shell can read `/proc/net/unix`
(`adb shell cat /proc/net/unix` lists `… 01 <inode> @hopi.dev.koga.hopi.sample`, plus one
line per connected client), so listing bridges from `@hopi.` entries is possible on that API
level; other API levels are unverified.

**Layering.** The protocol handler (`BridgeSession`) is transport-agnostic `commonMain` code over a
blocking byte connection (`BridgeConnection`: read, write, shutdown, close) and the store; its line
source (`BridgeLineReader`) enforces the 4096-char cap while framing, before anything parses the
line, and keeps at most that much of a line (the rest is discarded as it arrives), and the token
check runs before any byte is sent. Transports are thin platform layers: `LocalServerSocket`
(Android), POSIX `AF_INET` bound to `127.0.0.1` (iOS), `java.net.ServerSocket` bound to
`127.0.0.1` given as an address (JVM; not `getLoopbackAddress()`, which is `::1` under
`java.net.preferIPv6Addresses`, while `bridge.json` carries only a port).
Never `INADDR_ANY` / `0.0.0.0`. Tokens are 256 bits from `SecRandomCopyBytes` (iOS) or
`SecureRandom` (JVM), compared in constant time, never logged.

**Threads.** One thread blocks in `accept()`. Each connection gets two dedicated threads, never the
app's `Dispatchers.IO`: one reads and answers requests, one writes, joined by a bounded reply queue
(64 lines), so a client that reads slowly only slows its own replies. The writer is a plain
blocking loop: it takes from its queues with `tryReceive` and, when both are empty, blocks on a
semaphore (`WakeSignal`) that every producer releases after queueing (a reply, a live event, a
close); it never runs a coroutine event loop, which on Kotlin/Native woke on a keep-alive timer
while parked. A live summary line is built in a builder the writer reuses and encoded straight
from it. `shutdown` unblocks the other
thread (`Socket.close` on the JVM, `shutdownInput`/`shutdownOutput` on Android, `shutdown(2)` on
iOS); the handle is closed only after both threads left it. At most 8 connections are served at
once, authenticated or not; more are closed at once. A local process that connects and stays
silent therefore holds a slot until it disconnects (there is no timer to evict it): at worst it
denies the bridge, never the app. If the bridge cannot start (bind, directory), one notice line
`{"hopi":1,"notice":"agent bridge failed to start: …"}` goes to the platform log.
If `accept()` itself fails later (file descriptors exhausted, say) while a client is connected,
the accept thread waits for a session to end, since that frees what accept lacked, and tries
again: a wake-up per session end, never a timer or a retry loop. With no client connected
nothing would ever wake it, so the bridge stops for good: the listening socket is closed (clients
get connection refused, which reads as "not running", instead of hanging in a backlog nobody
accepts), `bridge.json` or the Android proof file is deleted, connected clients keep their
sessions, and one notice `agent bridge stopped accepting (restart the app to restore it): …` is
logged.

**Large replies.** A `get` reply is queued as the snapshot itself and encoded by the writer thread
as it sends, in slices of 32K body chars (escaped, UTF-8 encoded into one reused buffer, written,
dropped), so a 16 MB body costs the decoded text plus one slice instead of the whole line built,
copied and encoded at once (measured on the JVM for an ASCII body: 1.0x the body allocated per
`get` instead of 7.9x, a transient of 18 MB instead of 80 to 130 MB; a CJK/emoji body still
allocates 3.3x with a 55 MB transient, a base64 one 2.7x and 43 MB, since a non-ASCII char is
escaped and encoded at up to 3 bytes). The 64 queued replies of a pipelining client therefore hold
references to snapshots, never 64 encoded copies; a snapshot evicted meanwhile stays reachable
until its reply is written, so a pipelining client can hold up to 64 snapshots outside
`maxTotalBytes` (its own `get`s, which it reads back).

**Slow clients.** Each tailing client has its own bounded live queue, filled by its store event
listener with a non-suspending `trySend` and nothing else; encoding happens on the client's
writer thread. A queued event is a body-free copy of the snapshot (no body bytes, no headers, each
body's reported size and flags kept), so the summary line is the same and a client that stops
reading pins a few hundred bytes per event, not the captured bodies: before, a paused
`hopi tail | less` held up to about 2,400 completed bodies (600 MB at the default 256 KB cap)
outside `maxTotalBytes` until `SLOW_CLIENT`. The backlog/live seam compares those copies by value. The store hands a listener one consumer batch in a single synchronous burst (up to
`maxBatchSize` = 1 + 256 + 4096 events, far faster than any writer sends them), so the queue holds
one full batch plus 512 (4865 events with the default store; the channel allocates slots only as
they fill): a client that reads at full speed is never cut by a burst, only one that fell 512
events behind beyond it. When it overflows, the writer finishes the line it may be writing (being
inside a write says nothing about the socket being full) and sends
`{"type":"error","code":"SLOW_CLIENT","message":"…","since":N}` as its last line, then shuts the
connection down. Should a write park instead (a client that stopped reading, its socket full),
the store's next events cut the connection once the client has fallen behind by another full
queue, so the disconnect needs no timer; that client sees the connection end without the line.
`since` is where to tail again without losing a transaction: ids are allocated when a request
starts, so the last id received is not safe; N is one below the lowest id this client was sent as
pending and never as terminal, else the highest id it was sent (before the live stream began, the
`since` it asked for). Resuming there may repeat summaries, never skip one, except a transaction
whose pending snapshot the store itself dropped under a flood (more than 256 queued) and that had
not completed yet. A client never suspends the store's consumer or another client.

**Holes in the timeline.** `hello` includes `"dropped":N` (the store's `droppedTerminalWrites`), and
`tail` sends `{"type":"notice","dropped":N}` first when the count is already above 0 (drops made
before the client connected), then whenever it grows. The first notice uses the count read after
the listener was registered, so no drop falls between `hello` and the stream.

The bridge starts only when `agentBridge` is on (the default of the start's configuration), on a
background thread, and costs nothing until a
client connects: the accept thread blocks in `accept()` (no polling, no timer), and events are
encoded to JSON only while at least one client is subscribed.

#### Wire protocol (NDJSON, one JSON object per line, both directions)

Client to app:

```json
{"cmd":"hello"}                       // → {"type":"hello","protocol":1,"app":"<id>","platform":"android|ios|jvm","count":N,"dropped":N[,"proof":"…"]}
{"cmd":"list","since":0,"limit":100}  // → {"type":"transaction",...summary...}* then {"type":"end"}
{"cmd":"list","since":0,"limit":10000,"newest":20} // → last 20 above since, oldest first, then end
{"cmd":"get","id":42}                 // → {"type":"transaction",...full detail, bodies as text or base64...}
{"cmd":"get","id":42,"omitResponseBody":true} // → same detail with response.body set to null
{"cmd":"tail","since":0}              // → summaries since `since`, then live events until disconnect
{"cmd":"clear"}                       // → {"type":"ok","through":N}; a write: after hello, as the rule commands
{"cmd":"capture.set","fullBodies":true} // → {"type":"capture","fullBodies":true,"maxBodyBytes":N}; after hello; held until this connection ends ("fullBodies":true in hello)
```

`get` accepts an optional boolean `omitResponseBody` (default `false`). When true, the bridge
queues a copy without the response body. The writer still redacts the request, both sets of
headers and all other fields as usual. The stored snapshot stays intact. The independent
`trim` flag still asks the store to trim both bodies of a terminal transaction after queueing.
Older clients receive full detail by default. Older bridges ignore the new field and return
both bodies. The CLI accepts either reply for `curl`, `get ID --body request` and the
method and URL lookup in `mock add --from ID`. The app copies the mock from its own store.

Perf commands (docs/design/perf-monitors.md, "Bridge"; see "Performance monitors" above), after
`hello`, never pipelined:

```json
{"cmd":"perf.start","monitors":["frames","hangs"],"hangMs":250,"intervalMs":1000,"ttlSec":600}  // → {"type":"perf.status",...}
{"cmd":"perf.stop","monitors":["frames"]}            // none named: all → {"type":"perf.status",...}
{"cmd":"perf.status"}                                 // → {"type":"perf.status","platform","available","remoteControl","running":{…}}
{"cmd":"perf.snapshot","series":["cpu"],"points":120,"events":true,"since":0,"threads":true,"pss":false,"fullStacks":false}  // → series, open second, summary, events, threads, pss, status, end
{"cmd":"perf.event","seq":12}                         // → {"type":"perf.event",...all stacks} | NOT_FOUND
{"cmd":"perf.tail","since":0,"samples":true,"fps":false,"threads":false,"start":["hangs"]}  // → status, backlog events, then live events, frames seconds, samples; "fps": iOS tier 2 while the session lasts
```

Rule commands (docs/design/rules.md, "Bridge"), accepted only after `hello` on the same connection
(`BAD_REQUEST`, "hello first") and sent by `hopi-connect` only after it verified `hello` (never
pipelined with it); `UNSUPPORTED` when `hello` said `"rules":false`:

```json
{"cmd":"rules.add","rule":{...}}          // → {"type":"rule",...,"id":N,"hits":0,"exhausted":false,"unsupported":[{"source","reason","applies"}]}
{"cmd":"rules.list"}                      // → {"type":"rule",...}* then {"type":"end"}
{"cmd":"rules.update","id":3,"enabled":false,"priority":5,"times":10,"resetHits":true}  // → {"type":"rule",...}; "times":null clears it
{"cmd":"rules.remove","id":3}             // → {"type":"ok"} | NOT_FOUND
{"cmd":"rules.clear"}                     // → {"type":"ok","removed":N}
{"cmd":"rules.persist","enabled":false}   // → {"type":"rules.persist","enabled":false}; without "enabled" it only asks
{"cmd":"blob.put","blob":1,"offset":0,"data":"<base64, ≤3072 chars>"}  // → {"type":"ok","blob":1,"size":N}
{"cmd":"tail","since":0,"rules":true}     // as `tail`, plus {"type":"rules","rev":N} whenever the rule set changes
```

In a Debug build the app can register `HopiAnalytics.destination(...)` alongside its
other analytics destinations. The caller checks consent before distributing events.
The Kotlin callback records each call as provider `app`, projects selected scalar fields
before queueing and omits the summary log. It reuses the existing analytics store and
protocol. The callback cannot confirm delivery to another destination. The iOS startup
source belongs to `iosMain` when available, so a Debug-only Kotlin factory can call
`dev.koga.hopi.setup.Hopi.start()` before registration. The regular factory has no Hopi
dependency. Use only one capture path per flow to avoid duplicate Firebase events.

Analytics commands (docs/design/analytics-debugger.md), accepted only after `hello`; `UNSUPPORTED`
when no analytics runtime started. `hello` carries `"analytics":true|false` (absent on an older app,
read as false). An event line holds every value; credentials are already `<redacted>`:

```json
{"cmd":"events.list","since":0,"limit":100}  // → {"type":"analytics","held","evicted","dropped","limit"}, {"type":"event",...}*, {"type":"end"}
{"cmd":"events.tail","since":0}              // → held events after `since`, then live events
{"cmd":"events.get","seq":7}                 // → {"type":"event","seq":7,"time","provider","name","params":{…},"extras":{…}[,"partial":true]} | NOT_FOUND
{"cmd":"events.clear"}                       // → {"type":"ok","cleared":N}
```

On normal input EOF, `events.tail` unsubscribes immediately. The writer drains the backlog and
queued live events, then closes the connection even if no further event arrives. If the live
queue overflows first, the subscription stays active until the writer exits so further events
can interrupt a blocked write as described under **Slow clients**. See the
[disconnect benchmark](../benchmark/bridge/README.md).

Log commands (docs/design/logs-viewer.md), accepted only after `hello`; `UNSUPPORTED` when no logs
runtime started. `hello` carries `"logs":true|false` (absent on an older app, read as false). A tail
pulls from the ring, so a slow client gets `{"type":"gap","skipped":N}` and is not disconnected:

```json
{"cmd":"logs.list","since":0,"limit":100,"level":"warn","tag":"Checkout"}  // → {"type":"logs","held","evicted","dropped","limit"}, {"type":"log",...}*, {"type":"end"}
{"cmd":"logs.tail","since":0}                // → entries after `since`, then new ones
{"cmd":"logs.get","seq":7}                   // → {"type":"log","seq","time","level","tag","message","source"[,"tid"][,"truncated":true]} | NOT_FOUND
{"cmd":"logs.clear"}                         // → {"type":"ok","cleared":N}
```

Accessibility commands (docs/design/accessibility-audit.md), accepted only after `hello`, as the
rule commands (they run a walk on the app's main thread):

```json
{"cmd":"a11y.audit"}   // → {"type":"a11y","status":"ok","screen","nodes","truncated"[,"truncatedBy"][,"unread"],"ms","mainMs","slices","maxSliceMs","density","rtl","screenReader","scope","findings":[{"check","severity","message","class","bounds":[l,t,r,b][,"text"][,"description"][,"hint"][,"resourceId"],"path","node"}]}
{"cmd":"a11y.tree"}    // → {"type":"a11yTree",...the same header...,"tree":[{"id","parent","depth","class","bounds"[,"text"][,"description"][,"hint"][,"resourceId"],"flags":[…]}]}, nodes in pre-order, parent -1 for the root
```

`resourceId` is the view's id in the app's code (Android `viewIdResourceName`, iOS
`accessibilityIdentifier`); `node` is the finding's node in `a11y.tree`. `scope` is `activity-window` (Android: the focused window only) or `all-windows` (iOS); absent on
an older app. Errors: `UNSUPPORTED` (no `hopi-a11y`, or below API 34), `NOT_FOUND` (no screen in front), `LIMIT`
(the main thread never finished the walk). `hello` carries `"a11y":true|false` (absent on an older
app, read as false).

`hello` gains `"rules":true|false` (absent on an older app, which a host reads as false), and
`"rulesPersistence":true` where `rules.persist` works; a rule line carries `"restored":true` when
it came from the last run. Rule
commands parse with a bounded tree parser (depth 6, the same 4096-char line); every other command
stays flat, so a nested value in one is still `BAD_REQUEST` "malformed JSON object". Replies echo
bodies as `{"bytes":N}` only and header values through the store's redactor. Blobs (at most 2 of
1 MiB per session, in order by `offset`, any failure discarding the blob) live in the session and
die with it. New error codes: `LIMIT` (a limit of the design's table) and `UNSUPPORTED`.

Errors: `{"type":"error","code":"NOT_FOUND|BAD_REQUEST|UNAUTHORIZED|SLOW_CLIENT","message":"…"}`;
`SLOW_CLIENT` adds `"since":N` (see Slow clients). `proof` is sent on Android only (see the
Android bullet).
`UNAUTHORIZED` is reserved and never sent: authentication failures close the connection before any
byte (token transports) or at accept (Android), so an unauthenticated peer learns nothing.

`tail` first sends a summary of every retained transaction with an id above `since`, in any state,
then one summary per store event (`Started`, `Updated`, `Completed`) for ids above `since`, until
the client disconnects. The listener is registered before the backlog is read, and a live event is
skipped when the backlog already sent that very snapshot or showed that transaction terminal, so
nothing falls between backlog and live and nothing repeats. A transaction can therefore appear as
`pending` and later as `complete`. Input after `tail` is read only to notice the disconnect. A
client that half-closes after `tail` (or goes away) ends the stream: no new events are queued,
and the writer still sends the backlog and the events already queued, then closes. (Reading
cannot tell a half-close from a close; a client that went away makes those writes fail, which
bounds the work.)

Full detail uses `{"encoding":"utf8","text":"…"}` for text and
`{"encoding":"base64","data":"…"}` for binary bodies. Each includes `truncated`, `totalBytes`,
`contentType` and `skippedReason`. With masking on, multipart bodies and declared text that
cannot be safely decoded are omitted with a reason. The bridge masks configured headers,
URL credentials and query parameters.
For text bodies the redactor handles recognized JSON fields and URL-encoded form parameters.
Free text, binary payloads and unrecognized fields can still contain identifying information.
The app retains captured bytes for local operations such as creating a mock from a response.

Full detail shape: `{"type":"transaction","id","startedAt","method","url","state","code","ms",
"protocol","error","request":{"headers":[["name","value"],…],"body":{…}|null},"response":{…}}`;
headers are `[name, value]` pairs so order and duplicates survive; each body also has
`capturedBytes`.

Requests are at most 4096 chars (UTF-16 units, not counting the `\r` of a `\r\n` ending); a longer one
is answered with `BAD_REQUEST` and the session goes on with the next line. Blank lines are ignored.
`since` and `limit` default to 0 and 100; `limit` is 1..10000; `get` needs `id` ≥ 1. Unknown fields
are ignored; anything else malformed is `BAD_REQUEST`. A client that half-closes after its requests
still receives every reply already queued, including a `tail` backlog.

#### CLI

```
hopi devices [--platform android|ios] [--json]  # what can be reached: adb devices, booted simulators, USB iPhones
hopi list   --app <id> [--platform android|ios] [--device <serial|udid>] [--json] [--limit N] [--since ID]
hopi tail   --app <id> [...] [--since ID] [--json]  # live; NDJSON with --json, one line per event
hopi get    <id> --app <id> [...] [--json]    # full detail incl. bodies
hopi curl   <id> --app <id> [...]             # prints the cURL command
hopi clear  --app <id> [...] [--json]
hopi <command> --platform jvm --bridge-file <path> [--app <id>]   # a JVM bridge (tests, desktop)
hopi perf start  --app <id> [--frames] [--hangs [--hang-ms 250]] [--cpu] [--memory] [--interval 1s] [--for 10m | --no-expiry]
hopi perf stop   --app <id> [--frames] [--hangs] [--cpu] [--memory]   # none named: all, every owner
hopi perf status --app <id> [--json]       # one line per monitor: setting, owners and lease, counts
hopi perf snapshot --app <id> [--json] [--threads] [--pss]
hopi perf tail   --app <id> [--json] [--since SEQ] [--samples] [--fps] [--threads] [--start hangs,frames]
hopi hangs       --app <id> [--json] [--since SEQ]   # every hang with its full stacks
```

The perf commands (docs/design/perf-monitors.md, "CLI") check their flags before connecting
(ranges as the app's `LIMIT`: `--hang-ms` 100..10000 with `--hangs`, `--interval` 250ms..10s with
`--cpu` or `--memory`, `--for` 1s..60m, never with `--no-expiry`) and send nothing before `hello`
was verified and said `"perf":true` (`PerfClient`; exit 4 otherwise). `--json` prints the bridge's
lines as received (`perf start|stop|status`: the `perf.status` line; `snapshot`: every line before
`end`; `hangs`: the hang `perf.event` lines of a snapshot with full stacks). Human `status` adds
the counts of a one-point snapshot (`perf.status` carries none); an Android frames monitor that no
window reports yet prints how to attach it. `perf tail --start` holds its monitors exactly as long
as it runs.

`hopi-cli` is a Kotlin/JVM application. It depends on `hopi-core`'s JVM artifact for the
cURL export, the JSON writer (requests), `prettyPrintJson` and `formatBytes` (`hopi-connect`
uses its `parseFlatJsonObject` for `bridge.json`), and on kotlinx-serialization-json only for its
JSON tree parser (replies; no compiler plugin). It parses its own arguments (no CLI library). `./gradlew :hopi-cli:installDist`
produces a runnable `hopi-cli/build/install/hopi-cli/bin/hopi`. Everything that
reaches an app (adb, simctl, usbmuxd and devicectl, the targets below, `bridge.json`, the bridge client with its
handshake and proof check) lives in the JVM module `hopi-connect`; the CLI adds argument parsing, rendering and exit codes on top. Its whole public API is
`@HopiInternalApi`, kept in `hopi-connect/api/` by `updateLegacyAbi` (`checkLegacyAbi` in its `check`).

`hopi-connect` also holds `BridgeDecoder` (summary and `get` lines back into `HttpTransaction`s:
the inverse of core's `TransactionJson`, round-trip tested) and `SessionExport` (see "Export"
below), which `hopi export` runs.

**Targets.** `--platform` is inferred when only one of adb/simctl has a target: a `--device` names
its platform; otherwise the platform with a ready target (adb state `device`, or a booted simulator)
wins, both is a usage error, neither is "not reachable". Within a platform, exactly one ready
target is used, or `--device`; several without `--device` is a usage error that lists them, and a
named device that is `unauthorized` or `offline` is "not reachable". An iPhone on USB is a target
only when `--device` names it or nothing else would be: inferred, only when no adb device is
ready and no simulator is booted; within iOS, only when no simulator is booted. So attaching
one never changes the target a command found before. Adb is found at
`$ANDROID_HOME/platform-tools/adb`, `~/Library/Android/sdk/platform-tools/adb`, or `PATH`, and run
by that absolute path; simctl and devicectl only as `/usr/bin/xcrun`, never looked up on `PATH`.
Subprocesses are spawned with argument arrays, never through a shell, and `--app` and `--device`
must match `[A-Za-z0-9_][A-Za-z0-9._:-]*` before they reach one (no value can read as an option or
a path).

- **Android:** `adb -s <serial> forward tcp:0 localabstract:hopi.<app>`; the port is the digits
  adb prints. A phone over USB or over wireless debugging (`adb pair`, `adb connect`) is an adb
  device like an emulator, with this same flow and no code of its own; it has run on emulators
  only, and a phone waits for the owner's hardware check. The CLI always removes that forward (`adb -s <serial> forward --remove tcp:<port>`)
  when the command ends, and a JVM shutdown hook, registered before the forward is created, removes
  it on SIGINT during `tail` (removal runs once either way). Without `--app`, the CLI finds the
  bridges in `/proc/net/unix` (`hopi apps`) and connects when exactly one answers. adb drops every forward of a device whose transport resets
  (an emulator's adb connection did twice in one session; `adb reconnect` does it on demand), which
  ends the connection while the app keeps running. When an established connection ends, the CLI
  runs `adb -s <serial> forward --list`: if its port is gone it says "adb lost its connection to
  <serial> and dropped the forward; the app may still be running: run the command again" instead of
  "the app closed the bridge connection (app stopped?)". Both exit 2.
  Once `hello` arrived (so an app that is not running still reads as not running), the CLI runs
  `adb -s <serial> exec-out run-as <package> cat cache/hopi/<app>.proof`, where `<package>` is
  `--app` up to the first `:`, and refuses a `hello` whose `proof` differs or is missing: "…is not
  <app>'s bridge (its hello lacks the proof <app> wrote): another app may hold the socket name; if
  <app> just restarted, run the command again". If `run-as` cannot read the file (not debuggable,
  no bridge started), it says "cannot verify the bridge of <app> …". Both exit 2. adbd passes these
  arguments to the device's shell, so only validated values reach it (`--app` matches the pattern
  above; the path is fixed around it). Removing the forward is best effort and never fails a
  command or escapes the shutdown hook.
- **iOS simulator:** `xcrun simctl list devices booted -j`, then
  `xcrun simctl get_app_container <udid> <bundleId> data`, then
  `<container>/Library/Caches/hopi/bridge.json`.
- **iPhone over USB** (`Usbmuxd.kt`, `Devicectl.kt`; macOS with Xcode 15 or later). Found:
  usbmuxd's `ListDevices` on `/var/run/usbmuxd`, plist protocol version 1 (each message a 16-byte
  little-endian header: length including the header, version 1, type 8 = plist, a tag the reply
  repeats; then an XML plist, read with DTDs off, so Apple's DOCTYPE URL is never fetched). Each
  request has a socket of its own, and a reply of another version, type or tag is refused. Its
  `USB` entries are the iPhones, one per `SerialNumber` (the UDID; 24 hex digits, a 25-character
  UDID without its dash, get the dash back); a UDID that fails the `--device` pattern is dropped.
  While an attached one is not named yet, `xcrun devicectl list devices --json-output <file>`
  names it (`properties.state.name` and `properties.software.osVersionNumber`, the deprecated
  `hardwareProperties` and `deviceProperties` for older Xcodes; `reality` `simulated` entries left
  out). A `Targets` keeps the names devicectl gave; a phone devicectl does not list (not trusted
  yet, say), or a devicectl that fails, only leaves the name out, and the next listing asks again.
  Read: `xcrun devicectl device copy from --device <udid> --source Library/Caches/hopi/bridge.json
  --destination <dir>/bridge.json --domain-type appDataContainer --domain-identifier <bundleId>`
  into a fresh 0700 temporary directory, deleted before `open` returns, or by a shutdown hook when
  the JVM ends first (SIGINT): the copy holds the token. Neither the deletion nor the read follows
  a link devicectl may have made; a link in the file's place reads as no file copied. Then the
  port and token as from a simulator's file. Connected: the endpoint is a relay on
  `127.0.0.1` port 0 (`UsbmuxRelay`); each connection the client opens there gets a usbmuxd
  `Connect` of its own (`DeviceID`, `PortNumber` the bridge's port in network byte order), and the
  relay then copies bytes both ways, passing an end of input on as a half close. usbmuxd's 3
  (connection refused: nothing listens, so the app is not running) closes the client's connection
  before a byte, which reads as "app not running or agentBridge = false: no bridge answers for
  <app> on <udid> (USB)", as an adb forward nothing answers does. A copy devicectl cannot make says
  the same, with "(devicectl could not copy …: <its first line>)": devicectl's own words tell not
  installed from not running or bridge off, and they have not been seen yet. When an established
  connection ends and usbmuxd no longer lists the UDID: "<udid> (USB) is no longer attached
  (usbmuxd does not list it); the app may still be running: reconnect it and run the command
  again". Each usbmuxd reply is awaited at most 5 s; no socket, a 2 (no such device) or another
  code each have their own message. `Listen` is not used. Several iPhones without `--device` is a
  usage error; `--device` matches a UDID in any case, with or without its dash. With an iPhone
  attached, a `--device` that names neither a booted simulator nor an attached iPhone is "iOS
  device <id> not found (available: …)", listing both; with none attached it is the simulators'
  "booted simulator <id> not found", as before.

  What is verified: the host side, against `FakeUsbmuxd` (a Unix-socket server owned by
  hopi-connect's tests that answers `ListDevices` and `Connect` and relays to host loopback as if
  it were the phone's) and a fake devicectl: the framing (the whole request plist within the
  header's length, replies in pieces, a wrong tag or version), `PortNumber`'s byte order, the
  errors, two relayed connections at once, a `list` through the relay, links in the copy, `hopi
  devices` and `--device` (`UsbmuxdTest`, `UsbIphoneTargetsTest`,
  `DeviceFlowTest`). Against Apple's daemon, with no phone attached
  (2026-10-30, a probe that sends the bytes `Usbmuxd.kt` builds): `ListDevices` got a 237-byte
  reply of version 1, type 8 and the request's tag, its list `<array/>`, and a `Connect` to a
  `DeviceID` it does not know got 2, with its tag. devicectl 651.13.5's `device copy from --help`
  lists the flags above. What waits for the owner's hardware (no iPhone was attached on
  2026-10-30): two points known from libusbmuxd's sources (Apple documents none of usbmuxd), not
  observed with a phone: that `SerialNumber` is devicectl's UDID, and that `Connect` reaches a
  listener on the device's loopback. Assumed: that a physical device's `list devices` JSON has the
  shape of the simulated entries devicectl 651.13.5 printed, that the app binds loopback and writes
  `bridge.json` on a device as on a simulator (the same code), and that usbmuxd stops listing a
  detached phone before, or as, it closes its connections (the "no longer attached" message relies
  on it; `FakeUsbmuxd` detaches in that order). The check: `hopi devices`, `hopi list --app
  dev.koga.hopi.sample --device <udid>`, `hopi tail`, `hopi perf status` (each with `--app` and
  `--device`), and the macOS viewer.
- **JVM:** `--bridge-file <path>` (implies `--platform jvm`); `--app` is optional and, when given,
  checked like on the other platforms.

The CLI connects to `127.0.0.1` given as an address (not `localhost`, which may be `::1`) and never
prints the token: it is the first line it sends, and no error message carries it.

**Handshake.** Every command first sends `hello`, in one write together with the token (token
transports) and its request, so a read-only command costs one round trip; `clear` is sent only after
`hello` was checked, so a mismatch can never clear another app. The CLI requires `"protocol":1`, the
expected `platform`, `app` equal to `--app` and, on Android, the proof (see Targets). A connection that closes before the `hello` reply
means nothing serves the app, which is "not reachable" with "app not running or agentBridge =
false": adb accepts the forwarded host connection even when nothing listens in the app, and a bridge
closes a wrong token (a stale `bridge.json`) without a byte, so both read the same.

**Commands.** `list` prints the newest `--limit` transactions (default 20, 1..10000) with an id
above `--since` (default 0), oldest first. An unfiltered list asks for this many via the optional
`newest` field (integer, 1 through the bridge page limit). The bridge selects the suffix of
the retained snapshot after applying `since`, before serializing summaries. `mark` and `tail`
without an explicit cursor ask for the newest one, including a pending request. All three
keep the page limit of 10000 and page through a full reply from older bridges that ignore
`newest`. An unfiltered `export` with an explicit `--limit` uses the same suffix selection.
Filtered queries and implicit `wait` need the full history.
`tail` sends `tail` with `--since` and runs until interrupted
(SIGINT; the JVM exits 130) or until the app closes the connection (exit 2). `get` and `curl` read
the `get` detail. Both `get ID --body request` and `curl` ask for `"omitResponseBody":true`.
Other `get` modes keep the full reply, including the body metadata for `--headers-only`.
`curl` rebuilds the request
from the reply as a `HttpTransaction` (text bodies re-encoded
as UTF-8, base64 bodies decoded, truncation and skip reasons kept) and prints core's `toCurl` with
redaction disabled, because the bridge already redacted it with the app's redactor and redacting
again would hide what the app chose to show.

`hopi events tail` reads the loss counts from `events.list` before opening the stream. With
`--since N` (including zero), it asks for events after `Long.MAX_VALUE` with the minimum limit
of 1, so only the status and `end` come back. The stream uses the original N. Without a cursor
the CLI reads the full ring to find its newest sequence number, since the list is oldest first.
The [tail benchmark](../benchmark/cli/events-tail.md) measures both the list reply and the
complete exchange.

**`--json` output** is NDJSON and stable: it is the contract for AI agents. What an agent reads
leaves the machine with its context, which is why redaction is on by default; and the captured
URLs, headers and bodies come from servers, so they are data an agent never takes as
instructions. `edit add --host/--port` refuses to run without `--allow-other-origin`: an agent
moved by text in a captured body cannot redirect the app's requests without a person agreeing.
The app enforces it too: a rule that changes host or port without `"allowOtherOrigin":true` is
refused, and a redirected request leaves its credential headers and redacted query parameters
behind.

- `list`, `tail`, `get`: the bridge's own lines, verbatim (wire protocol above): `list` prints one
  `{"type":"transaction",…summary…}` per transaction and no `end` line, preceded by
  `{"type":"notice","dropped":N}` when `hello` reported N > 0 drops (those transactions stay
  `pending`); `tail` prints summaries and `{"type":"notice","dropped":N}` lines (the first one at
  once when drops happened before it connected), flushed one by one; `get` prints the one detail
  line. Agents skip types they do not know. `--url`, `--method` and `--status` filter the
  summaries on the host (`list` keeps the newest `--limit` that match); `tail --full-bodies` sends
  `capture.set` after `hello` offered `fullBodies` (exit 4 when it did not) and never prints its
  `capture` answer.
- `clear`: `{"type":"ok","through":N}`, N being the last id the clear covers (a host viewer clears
  its own copy up to exactly that id, keeping what its tail brought from after the clear).
- `devices`: one line per target,
  `{"type":"device","platform":"android"|"ios","id":"…","state":"…","name":"…"|null,"os":"…"|null}`;
  Android's `state` is adb's word (`device` = ready, `unauthorized`, `offline`, …) and `os` is null;
  a booted simulator has `"state":"booted"` and `os` like `"iOS 18.2"`; an iPhone on USB
  `"state":"usb"`, with `name` and `os` from devicectl, both null when it does not know the
  device, listed after the simulators. No target prints nothing.
- `wait`: the first transaction to end (complete or failed) that passes the filters, as its
  summary line, newer than `--since` or, without it, than the newest when `wait` connected; exit
  6 when `--timeout` (30s) passes first. `get --body request|response` prints that body's bytes
  alone (a truncated or skipped one is noted on stderr).
- `export`: HAR 1.2 (one JSON document) or, with `--format ndjson`, one `get --json` line per
  transaction, written by `SessionExport` (see "Export" below) over every retained
  summary (or the newest `--limit`) that passes the filters, each completed with `get` within the
  export budget; transactions left without bodies are counted in a `hopi: note:` on stderr.
- `apps`: one line per app whose bridge answers,
  `{"type":"app","app":"…","platform":"android"|"ios"|"jvm","device":"…"|null,"deviceName":"…","bridgeFile":"…"|null}`:
  Android from each ready device's `@hopi.<app>` sockets (a phone adb lists twice, by address
  and by mDNS name or over USB and Wi-Fi, counted once by its `ro.serialno`), simulators and JVM processes from their
  `bridge.json` once the bridge answers `hello` (which names the app); iPhones on USB are not
  scanned. Every other command without `--app` (and without `--bridge-file`) uses the only app
  this finds, narrowed by `--platform` and `--device`; several stop with exit 1 and the flags
  for each, none with exit 2.
- `curl` takes no `--json` (its output is one shell command, with any `# warning:`/`# note:` lines first).
  Control characters in the request are shown as `\uXXXX`, after a line
  `# warning: the request contains control characters, shown as \uXXXX escapes; this command does not send them as captured`.
- Errors never go to stdout.

Human output: `list` and `tail` print aligned columns (`ID METHOD CODE TIME SIZE URL`; `...` is
pending, `ERR` failed with the error after the URL); `tail` pads to fixed widths since it cannot
measure rows ahead; a URL is cut at 200 characters with `…`. `get` prints an overview block, then
headers and bodies, each cut to `--max-body` (8 KB by default, `0` for whole, `--headers-only`
for none) with a line naming `hopi get N --body …` for the rest; a whole JSON body is
pretty-printed with `prettyPrintJson`, a cut one is not. A binary body is only described.
`get --json` cuts the same way (`"cut":true`, `"shownBytes"`; a cut binary body loses `data`).
`--json` lines are the bridge's with null fields left out, rewritten with core's `JsonWriter`, so
strings stay escaped as the bridge escapes them.
`list` ends with `! the app's store has dropped N transactions …` when `hello` reported drops.
Every value that comes from the bridge (URL, method, error, header names and values, body text,
content type, skip reason, and peer strings quoted in error messages) is printed with C0 controls
(except `\n` and `\t` in bodies), DEL and C1 controls replaced by `\uXXXX`, so a server cannot
move the cursor, rewrite lines or send OSC sequences (clipboard writes) to the developer's
terminal. `--json` needs nothing: JSON escapes them.

Exit codes: 0 ok, 1 usage (including several targets without `--device`), 2 not reachable (no device, app not installed, app not running, bridge off, a
`SLOW_CLIENT` disconnect, which says `run hopi tail --since N to resume without losing a transaction`, the app closing the connection, adb dropping the forward, a bridge that fails the Android proof), 3 not found (`get`/`curl` of an id the
store does not hold, a rule id the app does not have, a perf event it no longer holds), 4
unsupported (rules off or absent in the app's Hopi, no perf monitors in it, a monitor the platform
lacks, or a perf start or stop with `remoteControl = false`), 5 rejected (the app answered
`BAD_REQUEST`, `LIMIT` or a code the CLI does not know: a rule it refuses, a perf value out of
range), 6 timeout (`wait` reached `--timeout`). `apps` with no app found is exit 2, and `get
--body` with no such body (or one not captured) exit 3.
The rule commands (`mock|fail|delay|edit add`, `rules ls|rm|clear|enable|disable|reset`)
are listed in `hopi --help` and docs/design/rules.md ("CLI"). Every error is one actionable line on stderr, `hopi: <message>`;
with `--json` (anywhere in the arguments, even when they fail to parse) it is one object instead:
`{"type":"error","exit":N,"code":"usage|not_reachable|not_found|unsupported|rejected|timeout","message":…}`,
with `apps` (one `hopi apps --json` object each) when several apps answer and `since` after a
`SLOW_CLIENT`. `list --json` writes the dropped notice on stderr, so stdout holds transactions only.
stdout is a buffered writer over the raw file descriptor (not `System.out`, which hides write
errors), flushed once at the end, and after every line in `tail`; when stdout is closed (`hopi
tail | head -1`) the CLI exits 0 without a message.

**Session diagnostics.** `hopi diagnose --json` reads summaries over one verified connection
and returns a version 1 [session report](GUIDE.md#session-diagnostics). Its five-minute window
uses request start times and log timestamps. Each network group (`http4xx`, `http5xx`,
`transport`, `pending`) counts all matching records, including ruled ones. `pending` tracks
requests still open in the snapshot. A failed request can also carry an HTTP status.
Within each group, `ruleCount` counts records with a positive rule ID across the whole window,
even when only the five most recent references fit. Such references include `rule` and, when
the summary carries a canonical `RuleMark`, `applied`. These are the recorder's marks.
Older summaries may lack them. The report omits free text, URLs, headers, bodies and rule
definitions. It never fetches a transaction or a rule to infer missing information.

**Export.** `SessionExport` (hopi-connect), behind `hopi export`, streams one transaction at a
time, giant bodies in 32K-char slices (`JsonWriter.chunkedValue`). Each transaction known only by
its summary is first completed with `get` while it fits the budget (`ExportBudget`): 32 MB per
transaction and 256 MB per export, counted in the bytes `get` would move (the summary's
`reqHeld`/`resHeld`), so a 50 MB download the app truncated to 256 KB costs 256 KB. Beyond that it
is written with its sizes and a comment, so an export never pulls every giant body over the bridge
at once. A row gone from the app is written without bodies, and its comment says so.
For either format, `--output` writes a temporary file beside the destination with
mode 0600 on POSIX from creation. Use a private directory with no shared access grants. After the stream closes successfully, a single atomic move
publishes the file. The destination must be new or a writable regular file. A link, directory,
special file or filesystem without atomic replacement yields a write error. On failure or
normal JVM shutdown the CLI removes the temporary file and keeps any previous export.

- **HAR 1.2:** `log.version` `"1.2"`, `creator` (`Hopi`, the app's jar version), one entry
  per transaction in store order. Each entry has `startedDateTime` (ISO 8601, UTC, milliseconds)
  and `time` (the duration). Its request has the method, the URL, `httpVersion` (the protocol),
  the headers and the percent-decoded `queryString` as name/value pairs, `postData` (`mimeType`,
  `text`; binary as base64 with `_encoding`), `headersSize` -1 and `bodySize`. Its response has
  `status` (0 when pending or failed), `content` (`size`, `mimeType`, `text`, `encoding` `"base64"`
  for binary), `redirectURL` from `Location`, and `_error` for a failure. It also has an empty
  `cache` and `timings` with only `wait` measured (send and receive 0, so they add up to `time`).
  `comment` says pending, failed, truncated, not captured or not exported, and `_hopiId`
  carries the app's id. Redaction is the store's `Redactor.Default`, as for copy as cURL.
- **NDJSON:** one bridge `get` line per transaction (`TransactionJson.writeBridgeDetail`), exactly
  what `hopi get --json` prints, which `BridgeDecoder.detail` reads back.

`SessionExportTest` (`:hopi-connect:test`) checks every export against a HAR 1.2 structure
validator: required fields and types, name/value pairs, ISO dates, timings that add up, no field
outside the spec unless it starts with `_`. It also covers the budget and the NDJSON round trip.

## macOS viewer (`hopi-mac`)

A native SwiftUI app for macOS 26 or later that shows one app's traffic, rules, performance, accessibility tree,
analytics events and logs on
the developer's screen (`hopi-mac/README.md`). It is a host tool like the CLI and never a
dependency of an app: it speaks the bridge protocol unchanged (see "Wire protocol"), so the app
needs nothing new. It reaches apps on Android emulators and devices (`adb forward`, with the app's
proof), booted iOS simulators and JVM apps (`bridge.json` plus token), in five views: Requests
(with Rules as a choice inside it), Performance, Events, Timeline and Accessibility (the audit's findings beside the platform
accessibility tree, read on opening and on Refresh). `hopi viewer [--app X --platform p --device d]` opens it and has it attach
that app as soon as a scan finds it. It is an Xcode project (`project.yml`, XcodeGen), not a
Gradle module, and is not published to Maven Central.

Requests filters the session locally, in arrival order. Search still matches a URL substring,
a whole method (both case insensitive) or an exact status code. The Status menu and search
apply together. One pass over the session discovers methods even on rows those filters hide,
counts the rows that pass both filters by method, then keeps rows with any selected method
(exact, case sensitive). An empty selection means All. The strip shows as many of GET, POST,
PUT, PATCH and DELETE as fit above the table. More holds the rest, followed by HEAD, OPTIONS,
CONNECT, TRACE and then any other methods in alphabetical order. Zero counts stay selectable. Clearing
traffic keeps the filters, including selected custom methods, while unused custom methods go
away with their rows.

The table, visible count, automatic scrolling and both exports use the same filtered rows.
Only visible requests stay selected for inspection or comparison. Opening a request from Timeline
returns to the traffic pane and clears just the filters that would hide it. With traffic but
no matches, Reset Filters clears search, status and methods without touching the app's store.

For request and response bodies, the viewer names each side truncated during capture (A, B or
both). It says "Compared as captured" only when it compared the text. If a body is missing,
binary, skipped or too large to compare, the viewer explains why and keeps any truncation
warning. A skipped body shows the reason from the recorder and states only once that the
body was not captured.

It ships as a `.dmg`, built by `scripts/mac-dmg.sh` and the `macOS app` workflow
(`.github/workflows/mac-app.yml`), unsigned until Apple's signing secrets are configured, then
signed and notarized (docs/RELEASING.md, "The macOS viewer"). It replaced the Compose Desktop
viewer (`hopi-desktop`, with its screens in `hopi-ui`), removed 2026-11-07; the in-app UI those
screens once held was removed in the runtime-split plan's stage 5 (2026-10-28, D7').

## Sample app (`sample/`)

A Compose Multiplatform app for Android and iOS that makes real requests to a dev server on the
host, so the inspector, the log stream and the CLI can be exercised (and measured) end to end.

- **`sample/shared`** (KMP: `android`, `iosArm64`, `iosSimulatorArm64`; foundation only, no
  Material) holds everything both apps share. Its `commonMain` names no Hopi module (see "Selecting
  the runtimes in a KMP project"): its screens, the perf lab and the benches call an optional
  interface of the sample, `SampleInspector` (`SampleBuild.inspector`, null unless a debug host sets
  it). The implementation (`Inspector`, over `HopiAnalytics`, `HopiLogs` and `HopiPerf`) and the rules
  self-test are in `src/inspected/kotlin`, a folder that the Android app's debug source set and, when
  `hopi.iosRuntime` is true, `iosMain` compile, and no release build does. The Android app's debug
  `MainActivity` sets it; on iOS Swift calls `installInspector()` after `Hopi.shared.start()`.
  The module applies `io.github.felipekoga.hopi`, which adds and exports `hopi-api` and `hopi-start` and
  generates `Hopi` in a Debug build only, and guards every Release link. It declares the runtimes as
  `debugImplementation`, as
  the Android app does; its `hopi { }` block sets what the Android app's does (`agentBridge`, the
  caps from `-Psample.maxBodyBytes`/`-Psample.maxTotalBytes`). The Diagnostics
  caption and the evidence lines (`"build"` of the giant-JSON, perf-lab and perf-bench lines,
  `"real"` of the rules self-test's `done` line) say whether the build records: on Android from the
  network status in `hopi-api`'s registry (`HopiRuntimes.networkStarted`), read by the debug
  `MainActivity`, on iOS because `installInspector()` ran. One
  process-wide Ktor client (`SampleHttp`; OkHttp on Android, Darwin on iOS,
  `ContentNegotiation` with kotlinx-serialization JSON) serves the UI; the Android debug build installs
  the Ktor plugin on it, with
  `logSink = Summary` and `agentBridge = true`, from its debug sources, and iOS installs none
  (URLSession capture records the Darwin engine and `Hopi.start` starts the bridge). The UI is a small shop with three tabs:
  **Items** (`GET /items`, a lazy list keyed by id, then `GET /items/{id}` for the detail),
  **New item** (a validated form that POSTs JSON to `/items` with an
  `Authorization` header and opens the created item), and **Diagnostics**, whose "Fire requests"
  sends, one after the other, a GET returning JSON, a POST with a JSON body and an `Authorization`
  header, a 404, a GET to an unresolvable `.invalid` host, a response larger than 256 KB and a
  chunked response. Two more buttons serve the device checks: "Slow request (60 s)" (`GET /slow`,
  a transaction that stays pending for a minute) and "Create 500 items" (500 `POST /items`, 8 at a
  time), which fills the store to its default 500 entries and gives the app's own item list as
  many rows (until the runtime-split plan's stage 5, the in-app inspector's scrolling was compared
  with the app's). "Giant JSON
  (1, 5, 20 MB)" and "Giant JSON (8 MB)" fetch `/giant` and parse each body into a `JsonElement`
  with `body<JsonElement>()` on `Dispatchers.Default`, as an app would, logging one JSON line per
  run (fetch and parse times, on Android ART's GC counters and heap, and the main thread's frame
  gaps, which a frame ticker drawn on every vsync during the run exposes). A device run passes a
  spec instead (`GiantSpec`: `mb=1,5,20;shape=minified|pretty|string|nested;chunked=0|1;runs=5;
  hold=S;post=0|1;delay=S`): `--es giant <spec>` on Android, the launch argument `-giant <spec>`
  on iOS; `--el maxBodyBytes N` / `-maxBodyBytes N` sets `SampleHttp.maxBodyBytes`, the plugin's
  cap, before the client exists (force-stop the app first). On Android it reaches only the
  requests the Ktor plugin records itself: OkHttp capture, which records the sample's Ktor
  requests, takes the debug build's caps, which `-Psample.maxBodyBytes=N` and
  `-Psample.maxTotalBytes=N` feed into the `hopi { }` block (defaults 256 KiB and 16 MiB) and the
  start presets for the store (since the runtime-split plan's stage 4; ROADMAP.md, "Desktop
  viewer"); on iOS, where the plugin installs nothing, the same properties feed `sample/shared`'s
  `hopi { }` block, which the generated `Hopi` passes to the start (since O8). The log goes to
  the `HopiSample` tag on Android and stdout on
  iOS (`simctl launch --console-pty`). The back gesture (ui-backhandler `BackHandler`) returns to
  the item list. iOS gets `MainViewController()`, a `ComposeUIViewController`; the static
  framework is `Shared`.
- **Perf lab and bench** (`sample/shared`, `PerfLab.kt`, `PerfBench.kt`; docs/design/perf-monitors.md,
  "Device verification plan" and "Performance plan"). They reach `hopi-api`'s `HopiPerf` through `SampleInspector` (above), so a build without Hopi runs
  the same work with no monitor; since the runtime-split plan's stage 8 nothing here names `hopi-perf`: on Android `sample/androidApp` declares it as `debugImplementation` and the
  start registers its tool, on iOS `hopi-start` brings it and `IOSApp.init`'s `Hopi.shared.start`
  registers it before the UI. Diagnostics opens the **Perf lab**
  screen: a full-width "Click burn" button (600 ms of spinning inside
  `onClick`, `PerfLab.clickBurn`), one button per step and "Stop every monitor". A run starts every
  monitor as code and injects, in order: 30 frames each blocked 20, 50 and 100 ms inside
  `withFrameNanos` (a state write per frame makes each one draw); main-thread units, each its own
  posted message or main-queue block, sleeping 200, 300, 1000 and 3000 ms (`PerfLab.hang`) and
  spinning 600 ms (`PerfLab.burn`); a Compose `Dialog` for 5 s; two threads `perf-burn-1`/`-2`
  spinning 5 s; a touched 64 MB `ByteArray` held 4 s, then 64 MB touched outside the managed heap
  (a bitmap's pixels on Android, malloc'd since API 26; `nativeHeap` on iOS) held 4 s; on iOS a posted
  `UIApplicationDidReceiveMemoryWarningNotification` (Android's trim levels come from the host).
  Each step logs one `{"perfLab":…}` line under `HopiSample` with its wall-clock window (the clock of
  Hopi's events), ending with `{"perfLab":"done"}`; the monitors stay on for the host to read.
  `--es perfVerify all` / `-verifyPerf` (or a comma list of steps) opens the lab and runs it at
  launch; `benchmark/perf/verify.py` drives it, takes its own references (gfxinfo framestats per
  jank step, `/proc/<pid>/stat` around the CPU step, `dumpsys meminfo`, `am send-trim-memory`), taps
  the click-burn button with `adb shell input tap` (input dispatch), reads `hopi perf snapshot` and
  `hopi hangs`, and checks each expectation. `--es perfBench <spec>` / `-perfBench <spec>`
  (`monitors=none|all|hangs,frames;n=10000;runs=3;mode=messages|idle`) starts the named monitors,
  then posts `n` main-thread units one after the other per kind (Android: a reused `Runnable`, a new
  lambda per message, a `yield()` on `Dispatchers.Main`; iOS: `dispatch_async` to the main queue, a
  `yield()`) and logs the median, p90, p99 and mean gap between unit starts, the main thread's CPU
  per unit and the GC count; `mode=idle` starts the monitors and does nothing.
  `benchmark/perf/bench.py` alternates arms in blocks (a second install with
  `-Psample.hopiCapture=false -Psample.applicationIdSuffix=.nohopi` is the `nohopi` arm, no runtime) and
  `benchmark/perf/idle.py` reads every thread's CPU ticks and context switches over an idle minute.
- **`sample/androidApp`** (`applicationId` `dev.koga.hopi.sample`) hosts the shared UI in one
  activity, applies `id("io.github.felipekoga.hopi")` (with `agentBridge = true`), and depends on
  `sample/shared` and `sample/fakesdk`, and declares every Hopi module it uses, `hopi-api` and
  `hopi-ktor` included, as
  `debugImplementation`: its debug build gets the runtimes (automatic capture with the Ktor
  plugin's recorder, perf) and its release build no Hopi module, and the plugin fails a release build that
  would resolve one; `-Psample.hopiCapture=false` builds the debug variant without the runtimes and
  their instrumentation (`hopi { enabled = false }`), with the same debug sources and so the inert Ktor
  plugin and `hopi-api`, the
  control arm of the capture A/B. **`sample/fakesdk`** is a Java-only Android
  library with neither the plugin nor any Hopi dependency, the stand-in for a third-party SDK: a
  static `OkHttpClient` with its own application and network interceptors (`enqueue` and
  `execute`), a subclass built by reflection, a
  `newBuilder()` client, `HttpURLConnection` GET, fixed-length POST and a 404 read through
  `getErrorStream`, `URL.openStream()` and a `URL::openConnection` method reference; it is compiled
  against OkHttp 4.12 and runs on the 5.3.2 Ktor brings. The Diagnostics button "Third-party SDK and
  URL.readText()" (`am start … --es capture all` at launch) runs it plus Kotlin's `URL.readText()`
  and logs one line per request and the network status (`HopiRuntimes.networkStarted` and
  `okHttpInstrumented`, printed as `started=` and `okHttpInstrumented=`) under
  `HopiSample`; `--es captureBench 'kinds=okhttp,urlconnection;path=/json;n=1000;warmup=1000'`
  runs the A/B workload (sequential GETs through the SDK's client and connection on one worker
  thread, logging the median and p90 wall time and the thread's CPU per request).
  `benchmark/android-capture/run.py` drives both (`e2e`, `ab`). The app also adds what only Android
  has, as a Diagnostics button and two intent extras. "Bridge self-check" connects to the app's own bridge as the app's
  uid and logs the `hello` reply under the `HopiSample` tag, its `proof` value replaced by
  `<redacted>`; `am start … --es selfCheck <process name>` runs it at launch (opening Diagnostics)
  against another app's bridge, and a second install built with
  `-Psample.applicationIdSuffix=.probe` (another uid) uses that to prove the bridge cannot be
  reached from another app. `am start … --es squat <process name>` makes that second install bind
  the other app's socket name first and answer with a forged `hello` (right app id, no proof) plus
  one forged transaction, to prove the CLI refuses a squatter. Both need the real bridge, which every
  debug build has (it declares the runtimes as `debugImplementation`). `-Psample.largeHeap=true` sets
  `android:largeHeap` (512 MB instead of 192 MB on the API 35 emulator), so the giant-body runs
  can see past the app's own heap limit.
- **`sample/iosApp`**: a SwiftUI app (bundle id `dev.koga.hopi.sample`, iOS 16+) whose only
  view hosts `MainViewController()`. `project.yml` describes it and the checked-in
  `iosApp.xcodeproj` is generated from it with XcodeGen (2.46.0); no CocoaPods, no SwiftPM. A
  pre-build phase runs `./gradlew :sample:shared:embedAndSignAppleFrameworkForXcode`, and the
  plugin reads Xcode's configuration, so Release links no Hopi module, and the iOS release guard fails
  a Release link that would hold one.
  Script sandboxing is off for that phase (Gradle writes to `sample/shared/build`). ATS: the Debug
  configuration's `Info-Debug.plist` allows insecure HTTP loads to `127.0.0.1` and `localhost`
  only (`NSExceptionDomains`; no `NSAllowsArbitraryLoads`, no `NSAllowsLocalNetworking`);
  `Info-Release.plist` has no ATS exception. Run on an iPhone 16 simulator (iOS 18.2), both
  configurations reach `http://127.0.0.1:8765`: ATS does not apply to IP address literals, so the
  `127.0.0.1` exception is not what lets the requests through (the `localhost` one is the exception
  that matters, and the sample does not use that name). The simulator build excludes `x86_64`
  (`EXCLUDED_ARCHS[sdk=iphonesimulator*]`), since the framework has only an `iosSimulatorArm64`
  slice and a Release build otherwise builds, and fails on, every architecture.
  `IOSApp.init` calls `Hopi.shared.start()` first thing, inside `#if DEBUG` (since 0.3.0; from O8 to
  0.2.0 the same line ran in every configuration, against a stub in Release): a Debug build starts Hopi
  with `sample/shared`'s `hopi { }` block, a Release build has neither the call nor `Hopi`. The giant-body caps are build properties now
  (`-Psample.maxBodyBytes=N`, as on Android), no longer the launch arguments
  `-maxBodyBytes`/`-maxTotalBytes`, which only set the Ktor plugin's caps (nothing on iOS).
  `project.yml` sets no Hopi setting; its build phase runs `embedAndSignAppleFrameworkForXcode`,
  passing `SAMPLE_GRADLE_ARGS` if the xcodebuild command line sets it. Swift's `HopiRules.shared`
  calls need `hopi-api`, which only the Debug framework exports, so they are inside `#if DEBUG` too.
  `ThirdPartySDK.swift` stands in for an SDK the app does not own: plain Swift, no Kotlin import, `URLSession.shared` with a completion
  handler, an ephemeral session with its own data delegate uploading JSON, and `data(for:)`,
  `upload(for:from:)` and `bytes(for:)`; the launch argument `-thirdPartySDK` runs it
  (`xcrun simctl launch booted dev.koga.hopi.sample -thirdPartySDK`). The XCTest target
  `iosAppCaptureTests`, hosted by the app, calls the five Swift async APIs and the SDK file against
  the dev server and reads each record through `SampleCaptureProbe` (a source directory of
  `sample/shared` compiled only in a Debug build with Hopi, `hopi.iosRuntime`); `sample/iosApp/scripts/capture-swift-test.sh`
  starts the dev server and runs it (not in the base check: it boots a simulator, and the
  Xcode build phase runs Gradle). An earlier Xcode 27.1 build of the Debug app did not launch on the iOS
  18.2 runtime (Kotlin/Native's `platform.CoreGraphics` binding referenced
  `kCGAdaptiveMaximumBitDepth`, which iOS 18.2 lacks, and dyld aborted before `main`), so the Swift
  tests ran on the iPhone 17 simulator, iOS 27.0. The current build launches on the iPhone 16
  (iOS 18.2) too (the perf lab ran there on 2026-10-26); the Kotlin/Native tests run on both.
  `CaptureVerification.swift` (launch arguments `-verifyCapture`, `-captureBench <spec>`,
  `-idleCPU S`) and `-ktorVerify` (`KtorVerify.kt`, iosMain) drive the end-to-end check in
  `benchmark/urlsession/e2e/`; `xcodebuild ... SAMPLE_GRADLE_ARGS=-Phopi.enabled=false` builds
  a Debug framework without Hopi, for A/B runs at the same optimisation level (the
  scripts' `nohopi` arm); it declares no `Hopi`, so that build also passes
  `'SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG NO_HOPI'`: the sample's own `NO_HOPI` compiles out the
  Swift calls into Hopi and keeps the rest of the Debug-only code.
- **Rules scenarios.** Debug-only code, on `hopi-api`: `debugImplementation` in the Android app,
  added and exported for Swift by the plugin in an iOS Debug build.
  `RulesVerify.kt` runs the self-test over a list of `RulesTarget`s, each a way of
  sending a request named by the source that records it: for each target, a mock, every fail
  kind, a before-request delay, a delayed mock, a request edit (path `/missing` to `/echo` plus a
  header, which the echo shows), a request body edit, a response edit (expected unsupported, and
  the real response read, on URLSession), `times = 1` and a mocked 302 to `/items/1` (since the
  runtime-split plan's stage 10: a target that follows redirects, every Ktor one, reads the real
  200 its `HttpRedirect` reaches, the fake SDK's OkHttp and `HttpURLConnection` read the 302, and
  the line notes the status expected), each rule limited to the target's
  source and to its own `rv=<target>-<scenario>` query key and removed again afterwards; one
  `{"rules":…,"ok":…}` line per scenario and a `{"rules":"done","failed":N}` line under
  `HopiSample` (stdout on iOS). A debug build with no runtime registered (on Android
  `hopi { enabled = false }`) answers `"ok":false` everywhere, the
  control; a Release build, and an iOS build with `-Phopi.enabled=false`, have no rules scenarios.
  `runRulesTargets` instead sends a GET of `/json`, a GET of `/missing` and a POST of `/echo`
  tagged `rv=host-<target>` per target, for rules the host adds with the CLI or the desktop. Android (`--es rulesVerify all`, `--es rulesTargets all`, and
  the Diagnostics buttons "Rules self-test", "Rules targets"): the targets are the Ktor plugin (a
  request with its own `Accept-Encoding`, which the plugin keeps), Ktor's OkHttp engine (ruled by
  the interceptor), and the fake SDK's OkHttp client and `HttpURLConnection` (`FakeSdk.call`, still
  without any Hopi dependency); then `FakeSdk.pinned` checks that a client pinning the
  `verifyHttps` host to a key no server has fails the pin without a rule and under a request edit,
  and that a mock answers it without a connection (needs the emulator's network). iOS
  (`-verifyRules`, `-rulesTargets`, the same buttons): Ktor Darwin as the URLSession target from
  Kotlin, while `CaptureVerification.verifyRules` runs mock, fail (timeout, unknown host), request
  and response edits on `URLSession.shared` with a completion handler, a full delegate session,
  async `data(for:)` and a download task through `HopiRules.shared`, then the same pinning check
  with a session delegate that cancels every server-trust challenge (`-verifyRulesHttps <url>`).
  No Ktor-plugin target exists on iOS: the plugin installs nothing there, and the Darwin engine is
  always recorded and ruled by URLSession capture.

`sample/devserver/devserver.py` (Python 3 standard library, bound to `127.0.0.1:8765`; `--nodelay`
sets `TCP_NODELAY`, for per-request benchmarks, since Python writes headers and body in separate
sends and Nagle's algorithm then holds each small keep-alive response about 40 ms; `/json` and
`/echo` ignore a query string, so callers can tag requests; `/echo` answers a GET too, the oracle
of a rule's request edit) serves those routes (`/slow?s=N` sends a chunked body over N seconds, one chunk every 5 s so no client read
timeout fires; `/items` keeps created items in memory until it exits and answers 400 to a body that is not
an item; `/giant?mb=N&shape=S&chunked=0|1` generates about N MiB of JSON while sending it, with
a Content-Length computed in advance or chunked; `POST /sink` reads and drops a body of any size; `/redirect?to=/path&code=302` redirects to a path on
the same server only)
and logs every request as one JSON line on stdout. The log and echo mask credential headers and
query/form fields, and withhold unstructured bodies and JSON containing credential fields. Use only
synthetic data. For `X-Hopi-Verify` requests the log also includes a keyed comparison tag over the
original target, headers and body (except the discarded upload to `/sink`).
Run both sides of the A/B check against the same server process,
which holds the temporary key in memory. The Android emulator reaches it with
`adb reverse tcp:8765 tcp:8765`; the iOS simulator shares the host's loopback, so it needs nothing.
The Android debug build's network security config allows cleartext to `127.0.0.1` only. Nothing
reaches an external network.

## Performance budget

The Ktor plugin's recorder, measured with a JVM benchmark against `ktor-client-mock`, plugin
installed vs not (`HopiOverheadBenchmark` and `TeedBodyTest`, in `hopi-network`'s JVM tests since
the runtime-split plan's stage 10, 2026-10-29, through the thin plugin's hooks; the figures in
GUIDE.md, "Measured performance", were measured on 2026-10-23, with the recorder inside
`hopi-ktor`). The platform recorders state their own cost, measured on the emulator and the
simulator, under "Android capture" and "URLSession capture" ("Measured"):

- Added latency per request on the caller path: < 50 µs median for a 1 KB JSON response.
- No added allocation proportional to body size beyond `maxBodyBytes`.
- The app's reader pays at most one bounded copy of `maxBodyBytes`, never a hop per chunk, nothing
  beyond the cap, plus at most a 64 KB join at the end (`TeedBodyTest`: reading 8 MB past the cap
  allocates the same bytes on the reader as without the plugin, and the capture copies nothing
  more; from the first byte to the end of a chunked body, at 64 KB and 8 MB caps, the reader
  allocates less than the kept bytes plus 128 KB over the run without the plugin).
- A 10 MB response is received intact by the app while at most `maxBodyBytes` is retained.
- With `enabled = false` the plugin installs no hooks at all.

### Giant bodies

Opt-in JVM benchmarks (`./gradlew :hopi-network:jvmGiantBodyBenchmark`, the Ktor plugin's
recorder, in `hopi-network` since the runtime-split plan's stage 10, and the same task in
`:hopi-core`; `:hopi-cli:testGiantBodyBenchmark`), excluded from the
normal test tasks, generate six JSON shapes in memory (minified and pretty records, nesting 128K+
deep, one huge string, CJK/emoji with byte 262144 inside a sequence, a number array) at 256 KB,
1, 5, 20 and 50 MB, and save their tables under each module's `build/giant-body/`. The tables of
record are in `benchmark/giant-body/2026-10-23/` (`before/`, `after/`, and `after-fixes/` for the
second round). Measured on JDK 17, Apple M2; every allocation figure below is allocation per
call, not a peak, and JDK 17 builds Latin-1 strings and builders (1 byte per ASCII char) where ART
and Kotlin/Native builders take 2, so device figures are measured separately below.

- **The app's request:** beyond the cap the plugin's cost does not grow with the body. With the
  default 256 KB cap a 50 MB response costs the app no measurable time (within noise on MockEngine
  and a real local socket, `Content-Length` and chunked, saved and streamed) and 0.3 MB more
  allocation, the same as for a 1 MB one (run-to-run noise on a 50 MB request is about ±5 ms).
  With a raised cap the extra allocation is 1x the cap when the body has a `Content-Length` (the
  capture buffer is allocated at the cap at once: socket, 50 MB, +7.1 MB at the 8 MB cap and
  +15.1 MB at 16 MB, was +14.7 and +30.8 MB while it grew from 8 KB by doubling, which also held
  1.5x the cap during its last copy) and still about 2x the cap without one (chunked: +15.2 MB at
  8 MB, +31.2 MB at 16 MB: no size to start from). The 16 MB copy costs up to 9 to 13 ms at p50 on
  MockEngine (none measurable on the socket). A request body is copied up to the cap on the
  caller's coroutine: 0.02 ms at the default cap, 0.5 to 8 ms for 16 MB. A body whose
  `Content-Length` fits the cap is copied once.
- **Formatting, off the main thread:** linear in the body for every shape. `splitText` was
  quadratic for a body with long lines: 1.6 s for 16 MB on one line, now 2 to 5 ms. A pure-ASCII
  body is decoded with one byte allocated per byte (was three), 2.8x faster. The detail view
  pretty-prints JSON straight into its pieces in 32K-char batches: 16 MB minified 60 ms with 4.4x
  the body allocated (was 69 ms and 8.1x), pretty records 44 ms and 3.4x (52 ms, 4.6x), CJK/emoji
  32 ms and 6.6x (10.3x); a 16 MB truncated body is no longer pretty-printed only to fail at its
  end: 13 ms and 2.0x (was 57 ms and 5.8x). The view keeps 16 to 27M chars while it is shown (the
  just-formatted view is kept above the 4M-char cache budget). Core's `prettyPrintJson`, which the
  CLI uses, pre-sizes for 1.75x and caches each depth's newline and indent: 16 MB minified 32 ms
  and 3.4x (was 43 ms and 5.4x; the 65 ms in `after/core-formatting.md` was a noisy run, two
  reruns gave 33 and 32 ms). cURL for copy is built within the 100k-char limit:
  0.4 to 1 ms and 0.05 to 0.15x for any 16 MB body (was 9 to 25 ms and 4 to 10x).
- **The main thread:** composing the Response tab of a 1, 8 or 16 MB body (pretty, minified,
  truncated to one line, one huge string) takes 6 to 12 ms headless and does not grow with the
  body. Scroll frames, headless: median 0.4 to 0.7 ms, p95 3.7 to 6 ms, max 7 ms. No piece reaches
  a text layout above 4096 chars, and neither does a header value or the URL (cut for display at
  4096 chars with "… N more chars", rows at 1024; copy keeps the whole value).
- **Memory, the real bound:** the store holds at most `maxTotalBytes` of bodies (on G1 an array of
  1 MB or more is rounded up to whole regions, so the heap shows up to 2x for 1 MB bodies; ART
  does not round), and one entry at most three quarters of it. Outside it, in normal running:
  every capture in flight (1x the cap each with a `Content-Length`, up to 2x without), the
  `events` buffer (up to 1,024 snapshots with their bodies, if the summary log sink lagged that
  far), and up to 64 queued bridge `get` replies (each a snapshot, which may have been evicted).
  So: `maxTotalBytes` + concurrent captures x cap (x2 when chunked) + those queued snapshots, plus,
  while the store's consumer is behind, at most another `maxTotalBytes` of queued ends.
  A tail client's live queue is no longer part of it (body-free events, see Agent access). The ends
  queued for a stalled consumer hold at most `maxTotalBytes` of bodies between them (see Store): a
  later end goes in with its sizes only (`"store backlog over byte cap"`), and a pass releases what
  it applied once it is published. Before 2026-10-27 the terminal channel held every queued body
  (up to 4096 snapshots): the benchmark's `stalled` row (32 queued 8 MB bodies, a 32 MB store)
  retained 288 MB, 256 MB beyond the cap; it now retains 36 MB, 4 MB beyond (G1's rounding), the
  28 later ends kept with their sizes only (measured 2026-10-27, not in the tables of record). Not
  counted: a start still in the pending lane (at most 256) keeps the request body the Ktor plugin
  or URLSession capture copied at the start, the array its request in flight or its queued end
  holds too, and still after that end went in without it (its record then keeps the start's); and
  an end whose start the store held counts only its response, so a pass that evicts that start
  before the end is applied leaves the end holding the request's array alone until then, at most
  what that pass evicted.
- **CLI `get`:** linear, 59 to 152 ms for 16 MB, 4 to 20x the body allocated in the CLI's own
  process (JSON tree, pretty-print, escaping); it never touches the app. The bridge reply that
  feeds it costs the app 1.0x an ASCII body (3.3x CJK/emoji, 2.7x base64).

Measured on device (2026-10-23, sample debug builds, API 35 emulator and an
iPhone 16 simulator on iOS 18.2; raw data and scripts in `build/evidence/giant-json/` and, for the
second round, `build/evidence/giant-json-fixes/`; the scripts are kept in `benchmark/device/scripts/`,
except those that drove the in-app inspector (`ab.sh`, `inspector.sh`, `post.sh` and `reopen.sh`,
which tapped "Open Hopi", and `ios_hold.sh` with its `ios_hold_table.py`, which tapped it by
coordinates), removed with it in the runtime-split plan's stage 5). Dated history: the app's
requests were recorded by the Ktor plugin, which then held the recorder; the details were opened
in the in-app UI, removed on 2026-10-28; and "noop" is the same app linking the noop twins,
removed on 2026-10-28 and 29.
Metrics are named as measured: *settle* is tap to the last frame drawn (gfxinfo framestats);
*UI thread* is one frame's `Vsync` to `SyncQueued`; *frame gap* is the longest time between two
frames while the sample's frame ticker draws every vsync, so only there does a gap mean a blocked
main thread (a gap in framestats alone can be an idle one, since Compose draws only on change):

- **Android, the app's request + parse, warm runs (after the 5th), real vs noop:** 1 MB 79 vs
  66.5 ms (+19%; fetch 30 vs 21 ms), 5 MB 344 vs 307.5 ms (+12%), 20 MB within noise, 50 MB
  (large heap) 3,048 vs 3,049 ms. Compiled ahead of time (`cmd package compile -m speed`) the 1 MB
  gap falls to 73 vs 70 ms. The tee's pump was about 1 ms of CPU per MB in a debuggable build;
  the rest was the second coroutine hop per chunk (engine channel, pump, app channel) and the
  debuggable runtime. The pump is gone since: the tee is now a delegating channel read by the
  app's own reader (see Ktor plugin), which pays at most one bounded copy of the cap. Measured
  again on the same emulator (`build/evidence/inline-tee/android-ab5.*`, scripts in
  `benchmark/device/scripts/`: `abn.sh` with `HOST_LOAD_MAX=3`, every block started at a host load
  under 3 and a guest load under 2.5; 3 rounds of 15 runs per size, the runs after the 5th; each
  arm's block median against the mean of a noop block before and after it, then the median of
  the 3 rounds, `paired.py`). Fetch gap over noop, Content-Length / chunked: 1 MB pump (9c82848)
  +5.3 / +9.3 ms, inline tee with capture blocks -0.3 / +4.0 ms; 5 MB pump +4.8 / +5.0 ms,
  inline tee -6.0 / +3.0 ms. Request + parse: 1 MB pump +5.7% / +12.6%, inline tee +1.0% / +9.1%;
  5 MB pump +4.0% / +4.9%, inline tee -1.6% / +0.5%. The noise is as large as most of these
  differences: noop against noop is +3.5 / -1.5 ms fetch and +11% / -5% request + parse at 1 MB,
  and up to 22 ms at 5 MB, and the same APK run twice in the same round (the tee arm and the
  control below) differs by up to 23 ms at 5 MB. What holds round by round: the inline tee's
  chunked 1 MB fetch gap is at most the pump's (+1.8 vs +9.3, +5.0 vs +10.5, +4.0 vs +4.0 ms),
  and its Content-Length 1 MB gap is smaller in two rounds of three (-0.3 vs +7.8 and -1.3 vs
  +5.3 ms; +6.3 vs +2.3 ms in the first); and the capture itself is not measurable at 1 MB: a control arm, the same build with
  a 1-byte cap (the tee with only the count past the first byte), shows the same chunked 1 MB
  fetch gap, +4.0 ms (+1.5 to +4.8). Whatever is left there comes from the tee's delegation and
  the rest of the plugin (request side, store) on a debuggable runtime, not from the capture
  copy, and it is within about twice the noop-to-noop spread. On a debuggable APK `cmd package compile -m speed` now leaves `status=verify`,
  so no AOT figure was taken. On the iPhone 16 simulator the new tee and the pump are within
  1.5 ms of each other at 1, 5 and 20 MB. With an 8 MB cap a body that fits is copied on the
  request coroutine: 5 MB fetch 88 vs 64.5 ms. At 20 MB with the 8 MB cap on the default 192 MB
  heap the app (179 MB after its own parse) still pays blocking GCs: median 138 ms with
  `Content-Length` and 90 ms chunked after the capture buffer fix (122 and 114 ms before, 5 runs
  each: within run-to-run noise), and frame gaps up to 100 ms (167 ms before). The GCs come from
  the app's own 20 MB parse near the heap limit plus what the raised cap keeps, not from the
  capture's growth; with the large heap there were none. A cap must leave the app its own headroom.
- **Android main thread and UI:** no ANR, no OOM. 50 MB bodies (every shape) and the 20 MB nested
  body run out of the 192 MB heap in the noop build too (the app's own `JsonElement` tree). The
  detail of an 8 MB minified body (8 MB cap, pretty-printed), the same emulator, old and new build
  back to back, 5 opens each: settle 600 to 768 ms before and 569 to 771 ms after; the Java heap's
  peak while it opens (dumpsys every 0.3 s) 68.7 MB before and 56.4 MB after, 38.9 MB for both
  once collected. The heaviest frame's UI thread is 15 to 64 ms (the first open after launch 57 to 63 ms); with
  the frame ticker on, the longest frame gap while the detail opens is 67 ms (none over 100 ms),
  so the 330 to 480 ms without frames that framestats shows is the formatting running off the
  main thread with the main thread idle. The Response tab then draws in one frame (UI thread 14
  to 35 ms); scrolling the body has a UI thread of 1.5 ms at p50 and 8 ms at p95. With a 16 MB cap
  (`maxTotalBytes` 32 MB) the 16 MB detail settles in 1.0 to 1.2 s, heaviest UI thread 18 to
  66 ms, Java heap peak 84 MB and 58 MB once collected, on the default 192 MB heap. Copy cURL of
  an 8 MB request body settles in 1.9 to 2.1 s in both builds (the confirmation's display time;
  heaviest UI thread under 25 ms), and the command is now cut inside a closed quote with its
  warning line; Share opens the system sheet in 17 to 58 ms with the text within 100k chars. The
  open list after a giant run had a first frame of 127 to 164 ms of UI thread (one-off composition
  of a new pane in a debug build). `hopi get --json` of the 8 MB body takes 0.9 to 1.0 s and
  the app's frames meanwhile show no gap over 50 ms.
- **iOS (Debug, real, vs Release, noop, so only fetch is comparable):** fetch within noise for
  minified and pretty bodies, +5 to 10 ms for 20 and 50 MB of one string; no frame gap over
  43 ms during any request run. The 8 MB detail (8 MB cap), driven by coordinate taps with the
  frame ticker on, two runs: frame gaps at most 78 ms in one and one gap of 134 ms while the
  detail opened in the other; Response tab, scrolling and reopening under 65 ms. The 16 MB detail
  (16 MB cap, 32 MB store) at most 77 ms, footprint 190 MB after. The first round, driven with
  accessibility queries (which block the main thread too), had shown gaps of 116 and 435 ms
  during the detail and scrolling. `hopi get --json` of the 8 MB body takes 1.1 s with no
  gap over 50 ms in the app.

### Idle cost is zero — rules learned from DebugSwift

DebugSwift is known to make apps and emulators noticeably slow. The causes are design choices, and
Hopi rejects each of them:

| DebugSwift does                                                  | Hopi rule                                                                 |
| ---------------------------------------------------------------- | ------------------------------------------------------------------------------ |
| Many monitors on by default (FPS, CPU, memory, leaks, UI tree)   | Each tool a module of its own, in debug builds only: network capture is on by default there, every performance monitor off until started, each on its own |
| Polling timers sampling the app continuously                     | **No timers, no polling, no periodic work anywhere.** Everything is event-driven |
| Global interception that re-sends every request through a `URLProtocol` | Observe only, unless a rule the developer added applies: a rule's `URLProtocol` claims only the requests a mock or fail rule matches and answers them itself, re-issuing nothing, and with no rule a task of a session created after `start()` costs one `canInitWithTask:` answer; every other recorder pays one volatile read. The OkHttp before-response wait checks for cancel every 50 ms only while a delayed request waits. Global capture exists, but only after an explicit start (`Hopi.shared.start`) in a debug build, never in release (no Hopi module there, and the iOS release guard fails a Release framework that would link one). It re-issues nothing, replaces method implementations only on `NSURLSessionTask`, `NSURLSession`'s upload factories (with rules on, also its session factory, and its task factories once an edit or delay rule was added) and CFNetwork's connection class (never an app or SDK class), adds no method, copies no bytes on the app's threads, and wakes nothing while no request runs. On Android, global capture exists only in debuggable variants of an app that applies `io.github.felipekoga.hopi` (a release variant gets no Hopi module, and its release guard fails a build that resolves one): it rewrites at build time one call inside OkHttp's `RealCall` and the `java.net.URL` connection call sites, adds no method, field or interface to any class (one annotation on `RealCall`), changes no list or object the app reads except the delegating bodies and connection wrappers it hands on, and wakes nothing while no request runs |
| UI/overlay work on the main thread while the app runs            | No Hopi UI in the app: the macOS viewer and the CLI run on the developer's machine |
| Formatting and storing everything eagerly                        | Capture raw bytes only; decode, pretty-print, encode only when a screen, log line, or agent asks |

Concretely, when nothing is looking (no viewer or agent connected, log sink off):

- the only per-request work is header copy, bounded byte copy, one `trySend`;
- the store's consumer thread (`hopi-store`) is blocked on its semaphore, with no timeout, between
  bursts of requests: after a burst it dozes once for 50 ms (the window in which later requests'
  ends only mark the work), then blocks with no timer again;
- the bridge thread is blocked in `accept()` (not spinning) and encodes nothing; a connected client
  that is idle (a `tail` with no traffic) leaves its reader blocked in `read()` and its writer
  blocked on a semaphore: no coroutine event loop on either (Kotlin/Native's `runBlocking` loop
  re-armed a keep-alive timer on the writer, about 0.35 ms of CPU a second), checked by
  `IdleWakeupTest` on the JVM and the iOS simulator (0 wakes in 1.5 s, one per event);
- nothing in the app collects `transactions`: there is no Hopi UI there, and a bridge session
  reads the store only while it is connected;
- no thread wakes up on its own. A CPU profile of an idle app with Hopi installed must be
  indistinguishable from one without it.

The performance monitors (docs/design/perf-monitors.md) are the stated, opt-in exceptions, each
off by default and running only while a monitor is started: the sampler (one wake per interval,
1 s by default), the hang watchdog (none while the main thread is idle; at most one per threshold
while busy, plus one per idle-to-busy transition) and a remote lease's expiry (no thread of its
own: one deadline in a perf thread's timed wait, or one `dispatch_after` when iOS frames runs
alone). The Android heartbeat (`hangHeartbeat`) and iOS tier 2's display link (only while a viewer
asks for it) are the two that wake while the app is idle.

These rules are reviewed in every phase and measured in the sample app.

Measured on device (phase 3 acceptance, 2026-10-23, sample debug builds, API 35 emulator and an
iPhone 16 simulator on iOS 18.2). The launcher, scrolling and opening figures measured the in-app
UI, removed in the runtime-split plan's stage 5; they stay as its record, and "noop" there is the
build with the noop twins, which that plan removed (2026-10-28 and 29):

- **Idle, launcher visible, screen closed, 60 s** (`/proc/<pid>/stat` and every
  `/proc/<pid>/task/*/stat`): the real build and the noop build both use 0 CPU ticks once ART's
  post-install `Profile Saver`/JIT work is over (that first window costs both, 9 to 19 ticks), and
  draw 0 frames. The real build has 2 more threads; the one of Hopi's own,
  `hopi-bridge` (blocked in `accept()`), uses 0 ticks. On iOS the Debug (real) app used
  0.18 to 0.19 s of CPU per minute and the Release (noop) app 0.11 s, both near 0%; per thread
  (`ps -M`) the bridge thread uses 0 and the difference is in the Kotlin/Native GC's own thread,
  which both builds run. Debug and Release differ in optimisation too, so that comparison is not
  exact.
- **Scrolling 500 transactions** (identical flings, `dumpsys gfxinfo` summary plus `framestats`,
  UI thread = `Vsync` to `SyncQueued`), measured again on the build that stops drawing the hidden
  app (debug, `-Phopi.enabled=true`, default headless renderer, SwiftShader, guest load under
  2, 6 rounds of two flings each, the inspector opened over the app's own item list): the
  inspector list had 1 to 6.2% janky frames per round, p95 29 to 61 ms, GPU 17 ms at the median,
  UI thread 1.9 to 4.0 ms at the median and 6 to 13 ms at p95. The app's own list on the same
  emulator: 21 to 27% janky, p95 53 to 61 ms, GPU 20 to 21 ms, UI thread 7.5 to 10 ms at the median
  and 15 to 18 ms at p95. The same build with the draw guard removed (an A/B APK, everything else
  equal) measured the same (1 to 5.2% janky, GPU 17 ms, UI p95 3.6 to 12 ms): on SwiftShader the
  hidden app's layer is not what costs the 17 ms, so no frame of either list meets 16.7 ms there
  either way. HWUI's overdraw view (`debug.hwui.overdraw show`) does show the difference: with the
  guard the screen over the item list is 1x everywhere, without it the app's cards show through at
  2x to 4x, which a real GPU pays for in fill rate. The earlier rounds' "UI thread under 1 ms at the
  median" was optimistic for this build: the phase 3 device report noted a p95 of 16 to 17.5 ms in
  4 of 6 rounds of its final build on a loaded host (no raw data kept), and these settled rounds
  put it at 6 to 13 ms. With `-gpu host` (phase 3
  build, not re-measured) both lists had 0.8 to 1% janky frames and the same p90 21 ms, p95 22 ms,
  of which the emulator's GPU path is 14 to 15 ms at the median; the inspector list's UI thread
  p95 was 3.5 ms. An emulator's frame percentiles are an upper bound, not a device number.
- **Opening:** the screen settles 284 to 335 ms after the tap, a detail 267 to 317 ms (both
  include the 200 ms transition), and the Response tab of a 256 KB JSON body (300 KB, truncated)
  draws in 1 or 2 frames, 41 to 77 ms after the tap. The first composition of a new pane is one
  long frame (UI thread 20 to 50 ms in a debug build without R8).

## Unified Timeline

A host projection of a single attached debug session uses the existing verified list commands
(CLI) or live streams (viewer). It adds no runtime, capture, persistence or wire capability.
Read logs and analytics only when advertised. Skip legacy requests without a start timestamp.
Order by app wall-clock milliseconds, then log, network, analytics, then numeric sequence or
request ID. Clock changes can reorder observations. Proximity does not establish causality.
IDs are local to a source and session. A CLI snapshot reads the rings sequentially and can miss
concurrent writes or evictions. The viewer resets its selection on reattachment.

Keep at most 10,000 request summaries and the existing log and event windows in the projection.
Filter before the global CLI output limit. Emit references and selected metadata only, leaving
payload inspection to existing commands. Apply CLI text search to the projected summary in
both output formats. Filtering raw fields could reveal hidden values through the presence or
absence of a row. Future performance and state rows need their own stable
source ranks, bounded windows and explicit timestamp semantics.
