# Design: analytics debugger

Status: design only (2026-12-10), nothing built. The roadmap item "Analytics debugger".
Decisions marked **Owner** wait for the owner; each carries a recommendation.

## What it is

A live, readable list of the analytics events of the current session, so a developer sees what the
app sent without DebugView or a provider's console. It shows; it does not judge. There is no
validation: no provider limits, no rules, no violations.

- **Session** means one run of the app process. A restart starts an empty list.
- Debug builds only, off by default, observe only: Hopi sends nothing and changes nothing.
- Surfaces: realtime log line, bridge and CLI, macOS viewer. No in-app screen.

## Capture: two routes

| | (a) `HopiAnalytics.track()` | (b) decoding captured requests |
| --- | --- | --- |
| App code | one line in the analytics wrapper | none |
| Providers | any | Amplitude, Mixpanel, GA4 Measurement Protocol |
| Firebase Analytics | yes | no |
| When it shows | at once | when the SDK uploads: Amplitude's default is every 30 s or 30 events [2], Mixpanel's every 60 s [3][4] |
| Events the SDK logs itself | no | yes, those in the upload |
| Proves it left the app | no | yes, with the HTTP result |
| Extras | yes | no |

**Recommendation: both, (a) first.** (a) is the only route that is live and the only one for
Firebase. (b) adds what the wrapper cannot see (events the SDK creates, calls that skip the
wrapper) for the providers whose uploads can be read. (b) is not a live view: events arrive in
batches.

**Providers: decided later.** Both routes stay in the design until the owner names the providers.
With Firebase only, (b) adds nothing and should not be built.

Every event carries `source`: `track` or `network`. With both routes on, one event appears twice.
Hopi does not merge them (there is no reliable shared key); the viewer and the CLI filter by source.

### (a) The wrapper

```kotlin
public object HopiAnalytics {                       // hopi-api, package dev.koga.hopi.analytics
    public val isActive: Boolean                    // a runtime is registered
    public fun track(
        provider: String,
        name: String,
        params: Map<String, Any?> = emptyMap(),
        extras: Map<String, Any?> = emptyMap(),
    )
}
```

```kotlin
fun logEvent(name: String, params: Map<String, Any?>) {
    HopiAnalytics.track("firebase", name, params)   // Hopi: look, never send
    vendorSdk.logEvent(name, params)                // the app's own code, unchanged
}
```

- Returns at once, never throws. `provider` is a free label.
- Swift: `HopiAnalytics.shared.track(provider:name:params:extras:)`, all four arguments.
- Without a runtime it does nothing. Calls made before Hopi starts are lost, and one notice line
  says so when the runtime registers. Hopi keeps no queue.

### (b) Decoding what network capture records

`hopi-analytics` listens to the HTTP store. A finished request to a known analytics host is decoded
into events, each linked to its request. It needs `hopi-network` capture on, and no app code.

| Sender | How it sends | Decoded |
| --- | --- | --- |
| Amplitude Android (Kotlin SDK) | `HttpURLConnection`, JSON, gzip by default [2] | yes |
| Amplitude Swift | default `URLSession`, JSON, gzip by default [5] | yes |
| Mixpanel Android | `HttpURLConnection`, form field `data` holding base64 JSON, gzip off by default [3][6] | yes |
| Mixpanel Swift | `URLSession.shared`, JSON, gzip by default [4][7] | yes |
| GA4 Measurement Protocol (the app's own calls) | JSON [8] | yes |
| Firebase Analytics, Android | protobuf. The app's SDK usually hands events to Google Play services, which uploads from its own process; the SDK also has an in-app upload path over `HttpURLConnection` [9] | **no** |
| Firebase Analytics, iOS | protobuf. Its network library uploads from a file on a background session when background networking is on [10][11], and Hopi records only metadata for those | **no** |

- **gzip is not a blocker.** The capture holds the compressed bytes and the runtime inflates them
  (`java.util.zip` on Android and the JVM, zlib on iOS).
- **protobuf is.** No schema is published for the Firebase upload, so v1 does not guess one.
- A body cut at the capture cap (`maxBodyBytes`, 256 KiB), another encoding (br, zstd) or an
  unknown shape produces one "could not decode" entry with the reason and the request. Never
  silence.
- Known hosts are built in. An app behind its own proxy adds the host in the configuration.

All rows come from reading the SDKs on 2026-12-10, not from running them. Formats change with SDK
releases; a test fixture per format catches a decoder that no longer matches its fixture, not an
SDK that moved on.

**Where decoding runs: in the app.** Decoding in the CLI and the viewer would cost the app nothing,
but needs two decoders (Kotlin and Swift), gives no log line, and moves redaction of the decoded
body to the host.

## Extras

Extra context a developer wants to read next to an event (screen, feature flag, A/B variant, where
in the code). Hopi shows them; they are never part of what the vendor SDK sends.

**Recommendation: per call only, the `extras` argument of `track`.**

- An extra belongs to exactly that event. There is no stored state to go stale, and no question of
  which value was in force.
- Session-wide values need no Hopi API: the wrapper is one function, so it adds them there.

```kotlin
HopiAnalytics.track("firebase", name, params, extras = commonExtras() + ("screen" to screen))
```

The cost: events decoded from the network have no extras. A session-level map would not fix that
cleanly, since an upload arrives up to a minute after the events in it, so Hopi would have to keep
a history and match by time. Add `setExtra(key, value)` later if that is missed.

## What an event holds

| Field | `track` | `network` |
| --- | --- | --- |
| `seq`, `time`, `provider`, `name`, `source` | yes | yes |
| `params` | as passed | the event's properties |
| `extras` | as passed | absent |
| `payload` | absent | the whole event object as sent |
| `requestId` | absent | the HTTP record it came from |

Events are listed in the order Hopi received them. A decoded event also shows its own timestamp
when the payload has one.

## Output

### Viewer

An "Events" section, live: rows with time, provider, name and source, newest following like the
request list. Selecting one shows params and extras side by side, the payload as sent, and for a
decoded event a jump to its request with the HTTP status. Filters: provider, source, text.

### Bridge and CLI

`hello` gains `"analytics":true`; an absent field reads as false. `events.list`, `events.tail`,
`events.get` and `events.clear` are accepted only after `hello`, with the bridge's existing limits.
`protocol` stays 1.

```text
hopi events       --app <id> [--provider P] [--name N] [--source track|network] [--since SEQ] [--limit N] [--json]
hopi events tail  --app <id> [same filters] [--json]
hopi events get   SEQ --app <id> [--json]
hopi events clear --app <id>
```

`--json` is NDJSON, one event per line with values and extras, the whole held session by default.
stderr says how many older events were dropped or evicted, so a partial list does not read as
complete. Exit 4 when the app has no analytics runtime.

### Log line

```json
{"hopi":1,"analytics":"event","seq":7,"source":"track","provider":"firebase","name":"checkout_started","params":{"currency":"EUR","value":12.5},"extras":{"screen":"Checkout"}}
```

- **The line carries the parameter and extra values** (the owner's decision), so an event can be
  read from the log alone. A decoded event's line carries its properties, not the whole payload.
- Within the line budget (3,999 bytes Android and JVM, 1,000 iOS): what does not fit is cut and the
  line marked `"cut":true`. The full event is on the bridge.
- No `"id"`, so agents that read HTTP lines skip it. Android tag `HopiAnalytics`, iOS category
  `analytics` of `dev.koga.hopi`, JVM stderr. `summaryLog = false` removes the lines.

## Privacy

**Parameter values are shown on every surface: log lines, bridge, CLI and viewer. They can contain
personal data, and device logs can be read by anyone with access to the device's debug tools.**

- Values under a key matching `Redactor.DEFAULT_BODY_FIELDS` (ignoring case, `_` and `-`), or a
  list in the analytics configuration, are redacted at any depth, in params, extras and decoded
  payloads, before they are stored. So "as sent" means as sent apart from those keys.
- Decoded bodies need this step of their own: the capture cannot redact inside compressed or
  base64 bytes.
- `unsafeDisableRedaction()` applies here too.
- Redaction is by key and covers credentials, not personal data in general. A secret under an
  innocent key, or inside an event name, is not caught.
- Memory only, nothing written to disk, nothing sent off the device but over the bridge.

## Modules and wiring

| Piece | Where |
| --- | --- |
| `HopiAnalytics`, runtime interface, `HopiRuntimes.analytics` slot | `hopi-api`, package `dev.koga.hopi.analytics` |
| Ring buffer, redaction, decoders, log lines | new `hopi-analytics` (Android, iosArm64, iosSimulatorArm64, JVM), on `hopi-core` |
| Android: tool entry when the variant declares `debugImplementation` of `hopi-analytics` | `gradle-plugin`, DSL `hopi { analytics { } }` |
| iOS and JVM Debug builds: brought in by `hopi-start`, off until configured | `hopi-start` |
| `hopi events` | `hopi-cli`, client in `hopi-connect` |
| "Events" section | `hopi-mac` |

It follows `HopiPerf`: `hopi-api` alone does nothing, and the runtime registers into a write-once
slot at start. `hopi-analytics` does not depend on `hopi-network`; it only reads core's store.

`hopi-api`'s ABI dumps change (`./gradlew updateLegacyAbi`).

## Release

A release build links `hopi-api` and never `hopi-analytics`.

| | In the app | In a release build |
| --- | --- | --- |
| `HopiAnalytics.track` (with `extras`), `isActive` (`hopi-api`) | any code, every build | linked; no runtime registers, so `track` does nothing and `isActive` is false |
| `hopi-analytics` (runtime, package `dev.koga.hopi.analytics.internal`) | Android: `debugImplementation` only. iOS: only through `hopi-start` | absent |

The app's code calls only the `hopi-api` surface. The runtime has no API for an app to call.

### What stops it from reaching a release

- **Android.** `debugImplementation` keeps it off the release classpath. The plugin's
  `hopiReleaseGuard<Variant>` fails a non-debuggable variant that has it anyway (`implementation`,
  `releaseImplementation`, or through a library), before any dex task.
- **iOS.** Kotlin/Native has no `debugImplementation`. The plugin adds `hopi-start`, which brings
  the runtime, to a Debug build only, and its iOS release guard fails every Release link whose
  classpath holds a runtime (a Release build with `-Phopi.enabled=true`, or a module that names
  `hopi-analytics`). The guard is the protection; the symbol scan below is a second, partial line.

### Release code that references the runtime

The build fails, in one of two ways:

- **Declared as above.** The class is not on the release compile classpath, so compiling fails with
  `Unresolved reference` (Android: `compileReleaseKotlin`). In `iosMain` it does not resolve in any
  build, because `hopi-start` depends on the runtime with `implementation`.
- **Dependency widened to make it compile** (`implementation` on Android, naming the module in
  `commonMain` or `iosMain`). The release guard fails: `variant release is not debuggable, but its
  runtime classpath holds Hopi's runtime: ...` on Android, `Hopi's iOS release guard: <link task>
  links a Release binary with Hopi's runtime on its classpath: ...` on iOS.

### Changes to the checks

The change that adds the module makes all of these:

| Check | Change |
| --- | --- |
| Both guards (`HopiRuntimeGraph.RUNTIMES`) | add `hopi-analytics` |
| `verifyReleaseHasNoRuntime` | forbid `dev/koga/hopi/analytics/internal/` classes and references. Its component list stays `hopi-api` and `hopi-ktor`, and `dev.koga.hopi.analytics` itself is allowed (it is `hopi-api`) |
| `verifyDebugCapture` | require the analytics runtime in the debug APK (positive control) |
| `verifyIosReleaseExcludesCapture` | count `dev.koga.hopi.analytics.internal` Kotlin symbols: 0 without the flag, above 0 with `-Phopi.enabled=true` (positive control) |
| Gradle plugin `functionalTest` | a release variant and a Release link that name `hopi-analytics` both fail in the guard |

### The command that proves it

The sample declares `debugImplementation(project(":hopi-analytics"))` and calls
`HopiAnalytics.track` from shared code. Then, on a Mac:

```sh
./gradlew :sample:androidApp:verifyReleaseHasNoRuntime :sample:shared:verifyIosReleaseExcludesCapture
```

It builds the sample's release APK and its Release iOS framework (simulator slice) with the `track`
call in them, and fails if either holds the runtime. The positive control, run by its own name so
the check is known to see the runtime:

```sh
./gradlew :sample:shared:verifyIosReleaseExcludesCapture -Phopi.enabled=true
```

Neither has run for analytics: nothing is built yet.

**Not covered:** the JVM has no build variants and neither guard handles it. A desktop app keeps the
runtime out of its release by its own dependency setup, as with the other Hopi runtimes today.

## Cost

### Off

- Release: no runtime is linked. `track` is one volatile read and a return.
- Debug without the module: the same (plus remembering once that a call was lost). Nothing listens
  to the HTTP store.
- The caller still builds its maps. A wrapper that builds one only for Hopi can skip that with
  `isActive`.

### On

```text
track()            -> bounded copy -> queue -+
                                             +-> Hopi's thread: decode, redact, ring buffer, log, bridge
HTTP record done   -> host check ------------+
```

- Caller's thread: `track` only copies, with bounds (256 entries per map, 4,096 characters per
  string, 512 nested values, depth 8, 64 KiB of text per event). A cut event is marked
  `"partial":true`. The copy is needed because the app may change its map afterwards. Hopi never
  calls `toString()` on a value; another type keeps its type name.
- Network route: nothing added on the app's threads. Each finished request costs one host
  comparison; only analytics hosts are decoded, from bytes already captured.
- Queue bounded; when full the new item is dropped and counted.
- Ring buffer: 1,000 events and 2 MiB, oldest evicted first.
- Idle: the thread stays parked, 0 wakes, no timer.

### Budget to measure on the sample app before shipping

| Measure | Target |
| --- | --- |
| `track`, 10 short params | median ≤ 5 µs added on the caller |
| `track`, 25 params of 100 characters | median ≤ 20 µs added |
| Redact, store and log one event | median ≤ 200 µs on Hopi's thread |
| Decode a gzip batch of 30 events | median ≤ 20 ms on Hopi's thread |
| Idle for 60 s with the tool on | 0 wakes |
| Release | no runtime classes (the release checks) |

Method: a bench in the sample, 10,000 events, on against off, 8 rounds, medians, on the API 35
emulator and the iOS simulator; results go in an "As built" section.

## Out of scope for v1

- Any validation of events.
- Decoding Firebase or any protobuf upload.
- User ID and user properties through the wrapper: useful to a debug view, so a later item with
  its own call. Decoded payloads already show them when the upload carries them.
- Mixpanel profile and group updates; SDK adapters; session-level extras.
- Persistence across restarts, export, replay, an in-app screen.

## Open for the owner

Defaults in force until the owner says otherwise:

1. **Screen: the macOS viewer only.** No on-device view, which would reverse Hopi's removal of
   in-app UI. Open: confirm that "without leaving the app" means without the provider's console.
2. **Providers: not decided.** Both capture routes stay in the design. Route (b) is built only if
   Amplitude, Mixpanel or the GA4 Measurement Protocol is in use.

## Unverified risks

- **Decoders.** Everything about route (b) comes from source and class files; no upload was
  captured. First step of building it: capture one real upload per SDK and platform.
- **Firebase.** That uploads normally leave from Google Play services' process is read from the
  SDK's binding to its service, not observed. The iOS library is closed; the background session is
  what its networking dependency does, not something seen on a device.
- **Mixpanel Android's endpoint and form.** Server settings or a proxy can change them.
- **Swift values.** How `Bool`, `Int` and `Double` in a `[String: Any]` arrive in Kotlin (through
  `NSNumber`) was not tested; a Boolean may display as 1.
- **The wrapper can drift.** It shows what the wrapper passes, not what the SDK stores or sends.
- **Budgets** are targets. Nothing is measured.

Not evaluated: reading Firebase's own debug log (`FA` tags in logcat, `-FIRDebugEnabled` on iOS)
from the host as a third route. It could show Firebase's automatic events; its format is not a
stable interface.

## Implementation order

1. `hopi-api` surface, the runtime (ring buffer, redaction, log line), tests on the JVM host.
2. Wiring: Gradle plugin, `hopi-start`, release checks.
3. Bridge and CLI.
4. macOS viewer.
5. Sample screen and bench, device runs, "As built".
6. Route (b), if the owner's providers call for it: real captures first, then one decoder per
   format with those captures as fixtures.

## Sources

Read on 2026-12-10, at each repository's default branch.

1. [Hopi: Android capture](android-capture.md) and [URLSession capture](urlsession-capture.md)
2. Amplitude-Kotlin: [`HttpClient.kt`](https://github.com/amplitude/Amplitude-Kotlin/blob/HEAD/analytics-core/src/main/java/com/amplitude/core/utilities/http/HttpClient.kt), [`Configuration.kt`](https://github.com/amplitude/Amplitude-Kotlin/blob/HEAD/analytics-core/src/main/java/com/amplitude/core/Configuration.kt)
3. mixpanel-android: [`MPConfig.java`](https://github.com/mixpanel/mixpanel-android/blob/HEAD/analytics/src/main/java/com/mixpanel/android/mpmetrics/MPConfig.java)
4. mixpanel-swift: [`MixpanelOptions.swift`](https://github.com/mixpanel/mixpanel-swift/blob/HEAD/Sources/MixpanelOptions.swift)
5. Amplitude-Swift: [`HttpClient.swift`](https://github.com/amplitude/Amplitude-Swift/blob/HEAD/Sources/Amplitude/Utilities/HttpClient.swift), [`Constants.swift`](https://github.com/amplitude/Amplitude-Swift/blob/HEAD/Sources/Amplitude/Constants.swift)
6. mixpanel-android: [`HttpService.java`](https://github.com/mixpanel/mixpanel-android/blob/HEAD/analytics/src/main/java/com/mixpanel/android/util/HttpService.java), [`AnalyticsMessages.java`](https://github.com/mixpanel/mixpanel-android/blob/HEAD/analytics/src/main/java/com/mixpanel/android/mpmetrics/AnalyticsMessages.java)
7. mixpanel-swift: [`FlushRequest.swift`](https://github.com/mixpanel/mixpanel-swift/blob/HEAD/Sources/FlushRequest.swift), [`Network.swift`](https://github.com/mixpanel/mixpanel-swift/blob/HEAD/Sources/Network.swift)
8. [GA4 Measurement Protocol: sending events](https://developers.google.com/analytics/devguides/collection/protocol/ga4/sending-events)
9. Classes of `com.google.android.gms:play-services-measurement-impl` 24.0.0 ([Google Maven](https://maven.google.com/web/index.html#com.google.android.gms:play-services-measurement-impl))
10. GoogleUtilities: [`GULNetworkURLSession.m`](https://github.com/google/GoogleUtilities/blob/HEAD/GoogleUtilities/Network/GULNetworkURLSession.m)
11. GoogleAppMeasurement: [`Package.swift`](https://github.com/google/GoogleAppMeasurement/blob/HEAD/Package.swift), which depends on that library
