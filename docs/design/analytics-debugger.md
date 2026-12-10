# Design: analytics debugger

Status: design only (2026-12-10), nothing built. The roadmap item "Analytics debugger".
Decisions marked **Owner** wait for the owner; each carries a recommendation.

## Decision and v1 scope

Build it. An app's analytics wrapper calls Hopi next to its vendor SDK; Hopi checks the event
against that provider's limits and shows what is wrong, in debug builds only.

```kotlin
fun logEvent(name: String, params: Map<String, Any?>) {
    HopiAnalytics.track("firebase", name, params)   // Hopi: look, never send
    vendorSdk.logEvent(name, params)                // the app's own code, unchanged
}
```

In v1:

- `HopiAnalytics.track(provider, name, params)` in `hopi-api`.
- The runtime in a module of its own, `hopi-analytics`, off by default, debug builds only.
- Declarative rule sets: built-in presets, plus rules the app defines in code.
- All three surfaces the roadmap asks of every tool: realtime log line, bridge and CLI, macOS
  viewer. No in-app screen.

Not in v1: see "Out of scope".

### Goals

- Say before production that an event breaks a documented provider limit.
- Never report an unchecked event as a passing one.
- Observe only: no swizzling, no vendor SDK internals, nothing sent anywhere.
- Zero cost in release; a stated, measured cost when on.

## Modules and wiring

| Piece | Where |
| --- | --- |
| `HopiAnalytics`, rule builder, runtime interface, `HopiRuntimes.analytics` slot | `hopi-api`, package `dev.koga.hopi.analytics` |
| Validation, rule presets, ring buffer, log lines, bridge commands' data | new `hopi-analytics` (Android, iosArm64, iosSimulatorArm64, JVM), on `hopi-core` |
| Android: tool entry added when the variant declares `debugImplementation` of `hopi-analytics` | `gradle-plugin`, DSL `hopi { analytics { } }` |
| iOS and JVM Debug builds: brought in by `hopi-start`, off until the start's configuration turns it on | `hopi-start` |
| `hopi events` | `hopi-cli`, client in `hopi-connect` |
| "Events" section | `hopi-mac` |

It follows `HopiPerf`: `hopi-api` alone does nothing, and the runtime registers into a write-once
slot at start. `HopiTool.start` runs on the app's thread at startup, so it only registers; the
presets are built on the first event.

Release checks to extend in the same change that adds the module:

- `HopiReleaseGuard`'s runtime list (Android) and the iOS release guard.
- `:sample:androidApp:verifyReleaseHasNoRuntime`.
- `:sample:shared:verifyIosReleaseExcludesCapture`: allow `hopi-api`'s new `dev.koga.hopi.analytics`
  package, reject the runtime's.

`hopi-api`'s ABI dumps change (`./gradlew updateLegacyAbi`).

## Capture API

```kotlin
public object HopiAnalytics {                       // hopi-api
    public val isActive: Boolean                    // a runtime is registered
    public fun track(provider: String, name: String, params: Map<String, Any?> = emptyMap())
    public fun rules(provider: String, block: HopiAnalyticsRules.() -> Unit)
}
```

- `track` returns at once and never throws.
- `provider` is a free string. `"firebase"`, `"ga4"`, `"amplitude"` and `"mixpanel"` have presets.
  A provider with neither preset nor rules is still recorded, marked `"checked": false`.
- Swift: `HopiAnalytics.shared.track(provider:name:params:)`.
- Without a runtime, `track` and `rules` do nothing. As with `HopiRules`, calls made before the
  start are lost; one notice line says so when the runtime registers. Hopi keeps no queue.

## Rule model

A rule set is plain data. Every field is optional, and an unset field checks nothing.

| Field | Violation id |
| --- | --- |
| `maxNameLength` | `name_length` |
| `namePattern` (regex) or the preset's built-in character check | `name_pattern` |
| `reservedNames`, `reservedPrefixes` | `name_reserved` |
| `maxParams` | `param_count` |
| `maxParamNameLength`, `paramNamePattern` | `param_name_length`, `param_name_pattern` |
| `reservedParamPrefixes` | `param_name_reserved` |
| `maxStringLength` (with per-parameter overrides) | `param_value_length` |
| `allowedTypes` (string, integer, decimal, boolean, list, map) | `param_type` |
| `maxDepth`, `maxNestedSize` (keys of a map, elements of a list) | `param_depth`, `param_size` |
| `event(name) { requireParams(...) }` | `param_missing` |

User rules are Kotlin code in `commonMain`, so one definition serves Android, iOS and the JVM:

```kotlin
HopiAnalytics.rules("firebase") {                   // on top of the preset
    event("purchase") { requireParams("transaction_id", "value", "currency") }
}
HopiAnalytics.rules("backend") {                    // a provider of the app's own
    maxNameLength = 64
    maxParams = 50
}
```

- On a preset's provider, only the fields the block sets change; the rest stay.
- Rules apply to events tracked after the call.
- An invalid regex writes one notice line and that field checks nothing.
- **Recommendation:** code only in v1, no rules file. A file needs its own format, a way into the
  app on three platforms, and a parser; code needs none of that.

## Provider limits

Checked on 2026-12-10 against the pages in "Sources". Limits change: each preset records its
sources and that date in its KDoc.

### Firebase and GA4 (`firebase`, `ga4`)

| v1 ships | Value | Source |
| --- | --- | --- |
| Event name length | 40 | [1], [2] |
| Event name characters | starts with a letter; letters, digits, `_` | [2], [3] |
| Reserved name prefixes | `firebase_`, `google_`, `ga_` | [2], [4] |
| Reserved event names | the list on the Firebase `Event` page, copied as is | [4] |
| Params per event | 25 | [1], [2], [5] |
| Param name length and characters | 40; as event names | [1], [2] |
| Reserved param prefixes | `firebase_`, `google_`, `ga_` | [2] |
| String value length | 100; `page_title` 300, `page_referrer` 420, `page_location` 1,000 | [1] |
| Value types | string, integer (`long`), decimal (`double`); a list only under `items` | [2], [4] |

**Recommendation:** one rule set under both ids. The app SDK and GA4 share these numbers [1][2].
"Letters" means any Unicode letter, since GA4 allows non-English names [3]; the roadmap's example
regex `^[a-zA-Z]...` would flag valid names, so the preset does not use it.

Not shipped, with the reason:

- 500 distinct event names per app user [1]: it spans the user's whole history, which Hopi has not
  got.
- Reserved parameter names such as `currency` and `user_id` [3]: the page reserves them for custom
  dimensions, and `currency` is a normal parameter of a purchase. Flagging them would be wrong.
- The web-stream reserved events (`click`, `scroll`, ...) [3]: not an app's list.
- User properties (25 per property, name 24, value 36) and User-ID (256) [1][2]: `track` does not
  carry them.
- Item parameters (27 custom per item [1]): `items` is accepted, its content is not checked.
- Analytics 360 raises some limits (string values 500 [5]); an app can set `maxStringLength = 500`.

### Amplitude (`amplitude`)

| v1 ships | Value | Source |
| --- | --- | --- |
| String values and event name | 1,024 characters | [6] |
| Object depth | 40 | [6] |
| Reserved event names | `[Amplitude] Start Session`, `End Session`, `Revenue`, `Revenue (Verified)`, `Revenue (Unverified)`, `Merged User` (each with the `[Amplitude] ` prefix) | [6] |

Not shipped: rate and batch limits (30 events per second per user, 2,000 events and 1 MB per
request) [6] belong to the upload, which Hopi never sees.

### Mixpanel (`mixpanel`)

| v1 ships | Value | Source |
| --- | --- | --- |
| Properties per event | fewer than 255 | [7] |
| Keys per nested object, elements per list | fewer than 255 | [7] |
| Nesting depth | 3 | [7] |
| String values | 255, longer ones are truncated | [7] |

Not shipped: 1 MB per event, batch limits and `$insert_id` rules [7] (the SDK sets and sends
those).

**Recommendation (Owner):** ship all three rule sets. Each is a short table. The alternative is
Firebase only, with the others as examples of user rules.

## Output on the three surfaces

A violation carries no parameter value:
`{"rule":"param_value_length","param":"coupon","limit":100,"actual":130}`.

### Log line

```json
{"hopi":1,"analytics":"event","seq":7,"provider":"firebase","name":"checkout_started","params":3,"checked":true,"violations":[{"rule":"param_value_length","param":"coupon","limit":100,"actual":130}]}
```

- One line per event, `"violations":[]` when it passed. No `"id"`, so agents that read HTTP lines
  skip it, as they skip perf lines.
- Android tag `HopiAnalytics`, iOS category `analytics` of `dev.koga.hopi`, JVM stderr. The same
  byte budgets (3,999 and 1,000). Violations that do not fit are counted in `"moreViolations"`.
- `summaryLog = false` removes the lines.
- **Recommendation (Owner):** no parameter values on the line, only the count. Analytics params
  often hold personal data and device logs are easier to read than the bridge.

### Bridge and CLI

`hello` gains `"analytics":true`; an absent field reads as false. `events.list`, `events.tail`,
`events.get` and `events.clear` are accepted only after `hello`, with the bridge's existing limits.
`protocol` stays 1.

```text
hopi events       --app <id> [--violations] [--provider P] [--since SEQ] [--limit N] [--json]
hopi events tail  --app <id> [--violations] [--provider P] [--json]
hopi events get   SEQ --app <id> [--json]
hopi events clear --app <id>
```

- `hopi events --violations --json` prints one JSON object per violating event, with its
  (redacted) params.
- So that an empty result cannot read as a pass by mistake, stderr states how many events were
  seen, how many were unchecked, and how many were dropped or evicted.
- Exit 4 when the app has no analytics runtime. **Recommendation:** otherwise exit 0 whether or not
  violations exist, as the other list commands do.

### macOS viewer

An "Events" section: rows with time, provider, name and a violation count. A violating row is
highlighted; the inspector highlights the parameter that broke the rule and states limit and
actual. Filters: violations only, provider, text. An unchecked event is labelled "no rules".

## Cost

### Off

- Release: no runtime is linked. `track` is one volatile read and a return: no allocation, thread,
  timer or listener in Hopi.
- Debug without the module: the same (plus remembering once that a call was lost).
- The caller still builds its map. A wrapper that builds one only for Hopi can skip that with
  `isActive`.

### On

```text
caller thread                      Hopi's analytics thread
track() -> bounded copy -> queue -> validate -> redact -> ring buffer -> log line, bridge
```

- The caller only copies, with bounds: 256 params, 4,096 characters per string, 512 nested values,
  64 KiB of text per event, depth 4 (41 for a rule set that allows more). Real sizes are recorded,
  so a cut value still reports its true length. The copy is needed because the app may change its
  map after the call.
- An event the bounds left partly unread is marked `"partial":true`, so it does not read as a full
  pass.
- Hopi never calls `toString()` on a value. Another type keeps its type name only.
- Queue: bounded; when full the new event is dropped and counted.
- Ring buffer: 500 events and 1 MiB, oldest evicted first, like the HTTP store. Memory only,
  nothing on disk.
- No events: the thread stays parked, 0 wakes, no timer.

### Budget to measure on the sample app before shipping

| Measure | Target |
| --- | --- |
| `track` on the caller's thread, 10 short params | median ≤ 5 µs added |
| `track`, 25 params of 100 characters | median ≤ 20 µs added |
| Validate, redact, store and log on Hopi's thread | median ≤ 200 µs per event |
| Idle for 60 s with the tool on | 0 wakes |
| Release | no runtime classes (the release checks) |

Method: a bench in the sample, 10,000 events, on against off, 8 rounds, medians, on the API 35
emulator and the iOS simulator; results go in an "As built" section. Device numbers stay open until
the owner runs them.

## Privacy

- Parameter keys that match `Redactor.DEFAULT_BODY_FIELDS` (ignoring case, `_` and `-`), or a list
  in the analytics configuration, have their values redacted, at any depth, before the ring buffer.
  So the log, the bridge, the CLI and the viewer never get them.
- Validation runs before redaction, so lengths and types stay right.
- `unsafeDisableRedaction()` applies here too.
- Redaction is by key. A secret under an innocent key, or inside the event name, is not caught.

## Tracking plan file

**Recommendation (Owner): no in v1.**

- The file lives in the repository, on the developer's machine; the check Hopi runs lives in the
  app. Bridging them means a file format, a loader and a rule for which side wins.
- Teams keep plans in different shapes (spreadsheet, JSON Schema, code). Picking one now is a guess.
- The two checks that matter most are already covered: provider limits, and `requireParams` for
  chosen events.
- `hopi events --json` gives an agent or a script everything needed to compare against any plan.

If wanted later, make it a host-side check (`hopi events --plan <file>`): no app cost and no new
code in the app.

## SDK adapters

**Recommendation: none in v1.**

- The wrapper call is one line and works with every SDK.
- An adapter ties a Hopi release to a vendor SDK's version, and would have to respect Hopi's
  consumer floor (Kotlin 2.2).
- Hopi does not intercept SDKs, so an adapter could only be another wrapper.

The first candidate, if asked for, is GitLive's `firebase-kotlin-sdk`. Its API and versions were
not checked for this design.

## Out of scope for v1

- User properties and user ID (**Owner**; recommendation: later, with their own call, once events
  have been used).
- Tracking plan file, rules file, SDK adapters (above).
- Stateful checks: distinct-name quotas, "same name, same parameters", rates, duplicates.
- Checking what the vendor SDK really sends, stores or drops.
- Capturing automatic SDK events (sessions, screen views the SDK logs itself).
- Persistence across restarts, replay, export, an in-app screen, rules edited from CLI or viewer.
- Failing a build or a test on a violation by itself.

## Unverified risks

- **Documented is not enforced.** The limits come from the pages below; none was tested against a
  live SDK or service.
- **API against SDK.** Amplitude's numbers are from its HTTP V2 API and Mixpanel's from its import
  API. Their mobile SDKs may differ.
- **Counting characters.** The pages do not say whether a limit counts code points or UTF-16
  units, and GA4 mentions encoded URL length for the web [1]. v1 counts code points.
- **Boolean params.** Firebase lists string, long and double [2], so a Boolean is flagged. What
  each platform's SDK does with one was not tested.
- **Swift values.** How `Bool`, `Int` and `Double` in a `[String: Any]` arrive in Kotlin (through
  `NSNumber`) was not tested. It decides whether `param_type` is reliable on iOS; test it first.
- **The wrapper can drift.** Hopi sees what the wrapper passes. If the wrapper changes params
  after `track`, or some call skips the wrapper, Hopi does not know.
- **Budgets** are targets. Nothing is measured yet.

## Implementation order

1. `hopi-api` surface, the runtime with the Firebase rules, log line, tests (JVM host).
2. Wiring: Gradle plugin, `hopi-start`, release checks.
3. Bridge and CLI.
4. macOS viewer.
5. The other presets, the sample screen and bench, device runs, "As built".

## Sources

All read on 2026-12-10.

1. [GA4: Event collection limits](https://support.google.com/analytics/answer/9267744?hl=en)
2. [Firebase Android reference: `FirebaseAnalytics`](https://firebase.google.com/docs/reference/android/com/google/firebase/analytics/FirebaseAnalytics)
3. [GA4: Event naming rules](https://support.google.com/analytics/answer/13316687?hl=en)
4. [Firebase Android reference: `FirebaseAnalytics.Event`](https://firebase.google.com/docs/reference/android/com/google/firebase/analytics/FirebaseAnalytics.Event)
5. [GA4 Measurement Protocol: sending events](https://developers.google.com/analytics/devguides/collection/protocol/ga4/sending-events)
6. [Amplitude HTTP V2 API](https://amplitude.com/docs/apis/analytics/http-v2)
7. [Mixpanel: Import events](https://docs.mixpanel.com/reference/import-events)
