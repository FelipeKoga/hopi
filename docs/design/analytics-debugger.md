# Design: analytics debugger

> **Mobile builds since 0.3.0.** The [production isolation guide](production-isolation.md)
> supersedes earlier release instructions here. Keep the full API, Ktor adapter, runtime and
> startup in Debug. Only the optional `hopi-track` noop can appear in Release.

Status: built, not released. The measurements are under [As built](#as-built).

## What it is

A live, readable list of the analytics events of the current session, so a developer sees what the
app handed to its analytics SDKs without a provider's console. It shows; it does not judge. There is
no validation: no provider limits, no rules, no violations.

- **Session** means one run of the app process. A restart starts an empty list.
- Debug builds only, off by default, observe only: Hopi sends nothing and changes nothing.
- The macOS viewer and `hopi events` read the same events over the bridge. Firebase events and
  calls with an explicit provider can also appear in the device log. No in-app screen.

## Capture

The debugger records arguments at the time of a call. It cannot establish delivery to a provider.

### Shared Kotlin calls

With [`hopi-track`](../GUIDE.md#analytics-events), the service calls `HopiAnalytics.track(name, params)`
after consent in `commonMain`. The name-only overload is `HopiAnalytics.track(name)`. Release uses
a standalone object with two empty functions. Neither reads, queues, counts nor logs events. Kotlin
still evaluates the arguments. Debug resolves the same signatures in `hopi-api`. The runtime reads
up to 32 top-level scalar values from the supplied map, masks known credentials and configured keys,
and skips summary logs. Only pass values that may appear in the viewer and CLI. The
[integration app](../../compat/dispatcher/README.md) uses the same service in both builds.

### Kotlin destination

Register [`HopiAnalytics.destination(...)`](../GUIDE.md#register-a-kotlin-destination) once alongside
the app's existing analytics destinations. The service checks consent before distribution and passes
a name and a map to the callback. Hopi records each call as provider `app`. Two identical purchases
remain two events. Keep this registration in Kotlin sources shared by the Android Debug application
and the enabled iOS Debug framework. On iOS, start Hopi from Kotlin before creating the service.

The callback validates the key list once. A bounded projection scans the map without reordering
access-ordered maps and reads only selected scalar values. The destination masks credential fields,
the default credential headers and custom redaction keys before enqueueing, even if other tools
have redaction turned off. The queue skips the summary log for these events. Reentrant capture,
failed copies and full queues count as losses.

### Firebase Analytics on mobile

The [Gradle option](../GUIDE.md#analytics-events) requires `hopi-analytics` in
`debugImplementation`. It enables the pipeline unless `analytics.enabled` is explicitly false.
Hopi never adds the Firebase SDK to the dependency graph. The app owns its SDK, consent and
collection settings. Hopi can record a call even when SDK collection is disabled.

- **Android.** The existing ASM transform redirects calls to
  `FirebaseAnalytics.logEvent(String, Bundle)` through a synthetic method in the caller.
  It passes the evaluated arguments to Hopi and then to the original method. The transform
  runs on debuggable variants, independently of network capture.
- **iOS.** After registering the analytics runtime, Hopi replaces the implementation of the
  public `+[FIRAnalytics logEventWithName:parameters:]` for this process. The replacement
  snapshots the parameters and forwards the original arguments to the prior implementation.
  Installation is idempotent. A missing class or incompatible signature leaves the SDK alone
  and produces a startup notice. Another library replacing the same method must forward it
  for both observers to work.
- Both send the copy to `track` under provider `firebase`. Events generated internally by
  the SDK and default parameters it attaches later are outside this contract. There is no
  deduplication with manual calls. The [integration probes](../../compat/firebase/README.md)
  use the actual Android and iOS SDKs.

### Manual capture in Debug code

Call `HopiAnalytics.track` directly to supply extra context or use another provider.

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
  says so when the runtime registers. Hopi keeps no queue for them.

## Extras

Extra context a developer wants to read next to an event (screen, feature flag, A/B variant, session
id). Hopi shows them; they are never part of what the vendor SDK sends.

**Decided (the owner): per call only, the `extras` argument of `track`.** There is no session-level
`setExtra`. An extra belongs to exactly that event, so there is no stored state to go stale.
Session-wide values need no Hopi API: the wrapper is one function, so it adds them there.

```kotlin
HopiAnalytics.track("firebase", name, params, extras = commonExtras() + ("screen" to screen))
```

Hopi has no session id of its own for analytics: a `session_id` shown is the one the app passed, in
`params` or `extras`.

## What an event holds

`seq` (per session, from 1), `time` (when `track` was called), `provider`, `name`, `params`,
`extras`, and `partial` when a bound cut something. Values are strings, booleans, 64-bit integers,
doubles, null, maps and lists. A `Float` goes through its text, so `0.1f` stays `0.1`.
On Android the Firebase integration also reads nested bundles and converts `Char` and
`CharSequence` to text. Manual calls keep bundles opaque. Other objects show as their
type name (`<Uri>`). Events are listed in the order Hopi received them.

## Output

### Viewer

An "Events" section (⌘5), live: rows with time, provider, event and values, the newest followed like
the request list. Selecting one shows params and extras side by side, nested values flattened
(`items[0].sku`). A search field, a provider menu, a count and a Clear button. The window keeps the
newest 1,000.

### Bridge and CLI

`hello` gains `"analytics":true`; an absent field reads as false. `events.list`, `events.tail`,
`events.get` and `events.clear` are accepted only after `hello`, with the bridge's existing limits.
`events.list` starts with a status line (`held`, `evicted`, `dropped`, `limit`); `events.clear`
replies `{"type":"ok","cleared":N}`. `protocol` stays 1.

```text
hopi events       [--app <id>] [--provider P] [--name N] [--since SEQ] [--limit N] [--json]
hopi events tail  [--app <id>] [--provider P] [--name N] [--since SEQ] [--max N] [--duration D] [--json]
hopi events get   SEQ [--app <id>] [--json]
hopi events clear [--app <id>]
```

```text
12  10:31:05.120  amplitude  purchase  params: plan="pro" count=3  extras: session_id="s-1"
```

`--json` is NDJSON, one event per line as the bridge sent it. `list` shows the newest events, bounded
by `--limit` as the other commands are; `tail` starts from now (`--since 0` replays). Evicted and
dropped counts go to stderr under `--json`, so a partial list does not read as complete. Exit 4 when
the app has no analytics runtime, 3 for a missing `SEQ`.

### Log line

```json
{"hopi":1,"analytics":"event","seq":7,"provider":"firebase","name":"checkout_started","params":{"currency":"EUR","value":12.5},"extras":{"screen":"Checkout"}}
```

- **The line carries the parameter and extra values** (the owner's decision), so an event can be
  read from the log alone.
- Within the line budget (3,999 bytes Android and JVM, 1,000 iOS): entries that do not fit are left
  out and the line is marked `"cut":true`. The full event is on the bridge.
- No `"id"`, so agents that read HTTP lines skip it. Android tag `HopiAnalytics`, iOS category
  `analytics` of `dev.koga.hopi`, JVM stderr. `summaryLog = false` removes the lines.

## Privacy

The CLI and the viewer read the same parameter values. Both can receive personal data. The
`events.tail` command used by the viewer is also available to agents. The CLI's
`timeline --source analytics` omits parameters and extras, but still shows provider and event names.

- By default, Hopi masks recognized credentials before storing events. They show as
  `<redacted>`, as in HTTP records. The keys are `Redactor.DEFAULT_BODY_FIELDS` **without
  `sessionid`**, plus `api_secret`. Matching is on the whole key, ignoring case, `_` and `-`, at any
  depth, in params and extras.

  | Redacted | Shown |
  | --- | --- |
  | `access_token`, `refresh_token`, `id_token`, `token`, `session_token`, `auth_token` | `session_id`, `ga_session_id` |
  | `password`, `passwd`, `secret`, `client_secret`, `api_key`, `api_secret`, `private_key` | `user_id`, `device_id`, `distinct_id`, `insert_id` |
  | `authorization`, `cookie`, `otp` | every other key, personal data included |

- `session_id` is a standard analytics field: a session counter or start time, not a login. The
  exception is for analytics events only; HTTP records redact it as before.
- Mixpanel's `token` property is the project token and **stays redacted**: the same key often holds
  a login token.
- Configured `redactedQueryParameters` count too, as they do for HTTP bodies, `session_id` included
  when the app lists it. There is no separate analytics key list.
- `unsafeDisableRedaction()` affects explicit provider and Firebase events. The Kotlin destination and shared calls always
  masks credential keys, including default and configured headers, before reading their values.
- Redaction is by key and covers credentials, not personal data in general. A secret under an
  innocent key, or inside a value, a provider or an event name, is not caught.
- The event store lives in memory. With summary logging enabled, explicit provider and Firebase
  events also reach the device log. Kotlin destinations and shared calls skip it.

## Modules and wiring

| Piece | Where |
| --- | --- |
| `HopiAnalytics`, runtime interface, `HopiRuntimes.analytics` slot | `hopi-api`, package `dev.koga.hopi.analytics` |
| Queue, ring buffer, redaction, JSON and log lines | `hopi-core`, package `core.analytics` |
| The runtime: bounded copy and the tool entry | `hopi-analytics` (Android, iosArm64, iosSimulatorArm64, JVM), package `dev.koga.hopi.analytics.internal` |
| Switches | `analytics { enabled.set(true) }` for Kotlin destinations or manual events. `firebase.set(true)` additionally captures Firebase calls. Use a single integration per flow. |
| Android | `debugImplementation` of `hopi-analytics` |
| iOS and JVM Debug builds: brought in by `hopi-start`, off until configured | `hopi-start`, `HopiStartConfig.analytics` |
| `hopi events` | `hopi-cli`, client in `hopi-connect` |
| "Events" section | `hopi-mac` |

It follows `HopiPerf`: `hopi-api` alone does nothing, and the runtime registers into a write-once
slot at start. `hopi-analytics` does not depend on `hopi-network`.

## Release

Since 0.3.0 [mobile production builds](production-isolation.md) exclude both `hopi-api` and `hopi-analytics`.

| | In the app | In a release build |
| --- | --- | --- |
| `HopiAnalytics.track`, `isActive` (`hopi-api`) | Debug only | absent |
| `hopi-analytics` | Android: `debugImplementation` only. iOS: only through `hopi-start` | absent |

- **Android.** `hopiReleaseGuard<Variant>` fails a non-debuggable variant whose runtime **or compile**
  classpath holds a Hopi module, `hopi-api` and `hopi-analytics` included, so `compileOnly` is refused too. A library
  module's own `compileOnly` does not reach the app's classpaths and is not seen.
- **iOS.** The plugin adds `hopi-start` to a Debug build only, and its guard fails every Release link
  whose compile or export classpath holds a Hopi module.
- **JVM.** No build variants and no guard: a desktop app keeps the runtime out of its release by its
  own dependency setup, as with the other runtimes.
- **The sample's checks.** `verifyReleaseHasNoRuntime` forbids `dev/koga/hopi/analytics/internal/`
  in the release APK, `verifyDebugCapture` requires it in the debug one, and
  `verifyIosReleaseExcludesCapture` looks for `dev.koga.hopi.analytics.internal` Kotlin symbols in a
  family of its own and checks the native `_hopi_fa_` symbols. Run `verifyIosDebugIncludesCapture -Phopi.enabled=true` separately as the positive control.

## Cost

### Off

- Android and iOS Release builds contain no Hopi code. In Debug without Firebase capture
  the SDK's call sites and method implementation are unchanged. If the analytics pipeline
  is off, a manual `track` counts a lost call and returns before copying anything.
- The caller still builds its maps. A wrapper that builds one only for Hopi can skip that with
  `isActive`.

### On

```text
track() -> bounded copy -> queue -> Hopi's thread: redact, ring buffer, log line, bridge
```

- Caller's thread: `track` only copies, with bounds (256 entries per map, 4,096 characters per
  string, 512 nested values, depth 8, 64 KiB of text per event). A cut event is marked
  `"partial":true`. The copy is needed because the app may change its map afterwards.
- Queue: 256 events or 2 MiB, whichever comes first; when full the new event is dropped and counted.
- Ring buffer: 1,000 events and 2 MiB, oldest evicted first.
- Idle: the thread `hopi-analytics` stays parked, no timer.

### Budgets

| Measure | Target |
| --- | --- |
| `track`, 10 short params | median ≤ 5 µs on the caller |
| `track`, 25 params of 100 characters | median ≤ 20 µs on the caller |
| Redact, store and log one event | median ≤ 200 µs on Hopi's thread |
| Idle for 60 s with the tool on | 0 wakes |
| Release | no runtime classes (the release checks) |

## Out of scope

- Reading traffic: no decoding of any provider's upload.
- Any validation of events.
- User ID and user properties, profile and group updates, session-level extras.
- Persistence across restarts, export, replay, an in-app screen.

## Limits

- The list shows the arguments at the observed call. It cannot confirm storage or delivery.
- Values from Swift (`Bool`, `Int`, `Double` in a `[String: Any]`) are converted from `NSNumber`.
  Kotlin tests exercise Foundation values. The Swift integration app checks numeric values
  and nested items passed to Firebase.

## As built

Measured on 2026-12-11 on an API 35 arm64 emulator (headless, on an 8 GB Mac), with the debuggable
sample. The raw per-round numbers are in [`analytics-debugger-raw.txt`](analytics-debugger-raw.txt).

| Measure | Off | On | Added | Mean, on | Target |
| --- | --- | --- | --- | --- | --- |
| `track`, 10 short params, median on the caller | 0.63 µs | 5.15 µs | 4.5 µs | not recorded | ≤ 5 µs: **not met** (5.15 µs) |
| `track`, 25 params of 100 characters, median on the caller | 0.58 µs | 3.96 µs | 3.4 µs | not recorded | ≤ 20 µs: met |
| Hopi's thread CPU per event, 10 short params, median | | 88 µs | | 97 µs | ≤ 200 µs: met |
| Hopi's thread CPU per event, 25 params of 100 characters, median | | 152 µs | | 160 µs | ≤ 200 µs: met |
| Wakes of `hopi-analytics` in 60 idle seconds | | 0 | | | 0: met |

- The 10-param budget is on the whole `track` call, so it is missed by 0.15 µs although Hopi adds
  4.5 µs. The budget is unchanged; whether to change it is the owner's decision.
- Caller times, how: `runAnalyticsBench` in the sample times each of 10,000 `track` calls on the main
  thread per case, after 2,000 uncounted ones, in batches with pauses. It reports the median, p90 and
  p99 of a round, not the mean. 8 rounds per build (off, first build, on, alternating, one app start
  each). Each number in the table is the median of the 8 round medians.
- Thread CPU, how: temporary code at the log call, never committed, read the thread's CPU clock
  between two log lines, so one gap is one whole event (redaction, the ring, the line, and its share
  of waking). Per round and case: 10,000 gaps after the first 2,000, their median and mean. 8 rounds
  per build, alternating, in separate app starts from the caller's. Each number is the median of the
  8 round values, for the means too.
- Builds, caller: "first build" is 68d1667; "on" is 68d1667 plus the change committed as 120e34d.
  Both are from before 45476f2, the text-cap fix in the caller's copy, which adds one comparison per
  entry and was not timed.
- Builds, thread CPU: "after" is 68d1667 plus the changes committed as 120e34d and 9b955c5; "before"
  is the same with the log line writer of 68d1667. 45476f2 changes only the caller's copy.
- The 25-param case was first reported as 319 µs: a **mean** on 68d1667, taken as the thread's CPU
  over a round divided by its events (median of 8 rounds). The later 300 µs median and 308 µs mean
  are a re-measurement with the method above, on the "before" build, to compare like with like. The
  319 and 308 µs differ in method, run and build, not through a fix.
- A CPU profile of 68d1667 put over half of the thread's time in counting the log line's UTF-8 bytes
  one char at a time, interpreted in a debuggable app. A line that fits is now measured once;
  redaction (key comparison) and escaping are the largest costs left.
- That change makes the caller slightly slower, side by side with the first build: 25 params 3.08
  to 3.96 µs, and 10 params 5.00 to 5.15 µs. The caller's code did not change; the cause was not
  found.
- Tail of the caller's time, on: p99 221 µs (10 params) and 51 µs (25 params), against 150 µs and
  32 µs for the first build.
- With the first build, no event was dropped in a run of 24,000 and the ring kept the newest
  1,000; this and the idle wakes were not measured again.
- Release: `verifyReleaseHasNoRuntime` and `verifyIosReleaseExcludesCapture` pass with the sample's
  `track` calls in; the positive control finds 24 analytics symbols.
- Not measured: the iOS simulator, any physical device.
