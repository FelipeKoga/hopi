# Design: log viewer

> **Mobile builds since 0.3.0.** The [production isolation guide](production-isolation.md)
> supersedes earlier release instructions here. Keep the API, Ktor adapter, runtime and Swift
> startup in Debug only.

Status: built, not released. The measurements are under [Cost](#cost), what was not checked under
[Not verified](#not-verified).

## What it is

The app's log lines of the current session, next to its requests and analytics events, so a developer
reads "what happened around this call" in one place instead of matching timestamps between two tools.

- **Session** means one run of the app process. A restart starts an empty list.
- Debug builds only, off by default, observe only: Hopi passes every byte on and changes nothing the
  platform logs.
- Surfaces: log line, bridge and `hopi logs`, the macOS viewer's Logs section. No in-app screen.

## Capture

Each platform has one place where an app's lines can be read without a permission and without
polling. What a platform does not offer, `HopiLogs.log` covers.

| Platform | Read by Hopi | Source name | Not seen |
| --- | --- | --- | --- |
| Android | the process's own logcat: `main`, `system` and `crash` buffers, so `Log`, `println` and uncaught exceptions | `logcat` | other processes, including a second process of the same app |
| JVM | `System.out` (level info) and `System.err` (level warn) | `stdout`, `stderr` | a logger that kept the original stream before Hopi started; writes to the file descriptors from native code |
| iOS | standard output: `println`, Swift's `print` | `stdout` | `os_log`, `NSLog` and standard error |
| All | `HopiLogs.log` | `app` | |

```kotlin
public object HopiLogs {                            // hopi-api, package dev.koga.hopi.logs
    public val isActive: Boolean
    public fun log(level: HopiLogLevel, tag: String, message: String, throwable: Throwable? = null)
}
```

- Returns at once, never throws. A throwable's stack trace is appended to the message.
- Without a runtime it does nothing. Hopi keeps no queue for lines written before it starts.
- On Android, do not pass to it what you also write to logcat: the line would show twice.

Decisions:

- **Android: a `logcat -B --pid=` child process**, read by one blocking thread. The binary format
  carries level, tag, thread and time without parsing text. An app may read its own entries with no
  permission. Entries older than the process start are left out (the buffer may hold lines of an
  earlier process with the same pid), and so are Hopi's own tags.
- **iOS: standard output only, through a pipe**, with C's `stdout` set to line buffering so Swift's
  `print` does not arrive minutes late. Standard error is left alone, so a crash's last words never
  wait on Hopi. `os_log` has no push API and reading `OSLogStore` means polling, so it is not read.
  A line still in the pipe when the app crashes can be missing from the console.
- **No swizzling, no bytecode rewriting of `Log` calls**: neither is needed for these sources, and
  both change what the app does.
- **No adapters for logging libraries in V1.** A log writer of Kermit, Napier or Timber is a few
  lines that call `HopiLogs.log`.

## Pipeline

- `HopiLogs.log` (the app's threads): the line is bounded and put in a queue of 2,000 lines or 4 MiB.
  A full queue drops the line and counts it. A Hopi thread redacts and stores.
- Hopi's reader threads (logcat, the standard streams on iOS) redact and store on their own thread,
  so a burst waits in the platform's buffer and is not dropped here. On the JVM the tee runs on the
  writing thread, so its lines go through the queue.
- The store is a ring of 5,000 entries or 4 MiB, oldest evicted first, in memory only. A message is
  cut at 16,384 characters and a tag at 128, and the entry says it was cut.

## Privacy

The keys are the ones analytics redacts (`api_key`, `api_secret`, `token`, `password`, `secret`,
`authorization` and the app's `redactedQueryParameters`), ignoring case, `_` and `-`. A log line is
free text, so this is a **best effort**:

- Covered: `key=value` and `key: value`, quoted or not, in query strings, `toString()` output, JSON
  and escaped JSON; the credential after `Bearer`, `Basic`, `Token`, `ApiKey` or `Digest`; a bare
  `Bearer` token; JSON Web Tokens.
- An unquoted value ends at white space or at `& , ; ) ] } " '`.
- **Not covered**: a value with no `=` or `:` (`--token abc`), words between key and value
  (`API key: abc`), XML, and any secret that has no key next to it and is not a JWT.
- Only what Hopi shows is redacted. Logcat and the console keep the line as the app wrote it.

Redaction happens before the line is stored, so no surface can show the original.
`unsafeDisableRedaction()` turns it off, as for the other tools.

## Output

### Log line

Captured lines are in the platform's log already, so Hopi does not write them again. Only `app`
entries are written, redacted, when `summaryLog` is on:

```
{"hopi":1,"log":"entry","seq":12,"level":"warn","tag":"Checkout","message":"retrying"}
```

Logcat tag `HopiLogs`, os_log category `logs`, standard error on the JVM. At most 3,999 bytes
(Android, JVM) or 1,000 (iOS); a longer message is cut and the line says `"cut":true`.

### Bridge

| Command | Arguments | Reply |
| --- | --- | --- |
| `logs.list` | `since`, `limit` (100, at most 10,000), `level` (that level and above), `tag` (exact) | status line, then entries, oldest first |
| `logs.get` | `seq` | one entry |
| `logs.tail` | `since`, `level`, `tag` | entries as they arrive |
| `logs.clear` | | `{"type":"ok","cleared":N}`; a write command |

```
{"type":"logs","held":120,"evicted":0,"dropped":0,"limit":100}
{"type":"log","seq":12,"time":1760000000000,"level":"warn","tag":"Checkout","message":"retrying","source":"app"}
```

- `tid` and `truncated` appear when known. `hello` says `"logs": true` when the app has the tool.
- Reads answer only after `hello`, as the other tools do.
- **The tail pulls from the ring** instead of having entries pushed to it, so a slow client costs no
  memory and is not disconnected. Entries that left the ring before it read them are reported as
  `{"type":"gap","skipped":N}`. The first backlog reports no gap.
- **New on transaction summaries:** `startedAt` (epoch milliseconds), so a client can place a request
  on the same time line as logs and events. The field is additive, only on the bridge, and a client
  that meets an app without it falls back to what it did before.

### CLI

```
hopi logs --level warn --tag Checkout --grep timeout
hopi logs tail --json --duration 30
hopi logs get 12
hopi logs clear
```

- `list` is the default: `--limit` 20, `--since`. `--level`, `--tag`; `--grep` matches tag or
  message, any case, in the CLI. `--json` prints the bridge's NDJSON.
- A line reads `seq  HH:mm:ss.SSS  L  tag  message`. Further lines of a message are indented, and
  control characters are escaped, so a log line cannot drive the terminal.
- `tail` without `--since` shows only new lines. Gap and loss notices go to standard error.
- Exit code 4 when the app has no logs.

### Viewer

**Logs** (⌘6) is one table: time, level, tag, message.

- A colour per level: verbose gray, debug blue, info green, warn orange, error red, fatal purple.
- **Time line:** requests (teal) and analytics events (indigo) sit between the log lines by time. The
  clocks are all the app's own, so they line up without correction.
- Filters: level chips with counts (⌥-click shows only that level), HTTP and Events chips, a tag
  menu, search.
- **Follow** keeps the newest row in view; selecting a row turns it off.
- Inspector: the full message, JSON inside it pretty-printed and highlighted, what happened within 2
  seconds with offsets, and "Open in Requests".
- Copy (⌘C), Copy as JSON, Show Only tag; export what is shown as text or NDJSON; Clear.
- It holds the newest 5,000 lines and takes new ones in batches every 80 ms.

Better than Android Studio's Logcat is the aim in three places: requests and events in the same
list, the JSON readable without copying it elsewhere, and filters that are one click.

## Modules and wiring

- `hopi-api`: `HopiLogs`, `HopiLogLevel`.
- `hopi-core`: entry, redaction, store, pipeline, log lines, bridge commands.
- `hopi-logs` (new runtime module): the platform sources and the runtime `HopiLogs` calls.
- Android: `hopi { logs { enabled = true } }`; the Gradle plugin adds `debugImplementation` of
  `hopi-logs` and its release guard checks that no release build has it.
- iOS and JVM: `hopi-start` brings the module; `HopiStartConfig.logs` (default false) turns it on.

## Cost

### Off

On Android the module is not linked unless `logs` is enabled. Nowhere is a thread, a process or a
stream replaced unless the tool starts. A release build has no runtime:
`verifyReleaseHasNoRuntime` and `verifyIosReleaseExcludesCapture` pass.

### On

Measured on an API 35 emulator with the sample app's debug build:

| What | Measured |
| --- | --- |
| Idle, 30 s | 0 wake-ups of both Hopi threads (`voluntary_ctxt_switches` unchanged) |
| `logcat` child process | 3,840 KB resident, 0:00.01 CPU time |
| `HopiLogs.log`, on the calling thread | 6.7, 5.8 and 5.4 µs per call (mean, 3 rounds of 20,000) |
| Hopi's thread, per line | 54, 57 and 59 µs of CPU: redaction, store, JSON log line and `Log.i` |
| 20,000 lines at once | no drops; 15,030 evicted from the 5,000 entry ring |

The numbers come from an interpreted, debuggable app on an emulator: read them as an upper range,
not as a device's. Memory is bounded by the queue (4 MiB) and the ring (4 MiB). The resident size
is the child's whole figure, shared pages included; its proportional size was not read.

Reproduce: start the sample app with `--es logsBench 20000` (Android) or `-logsBench 20000` (iOS).

## Out of V1

- `os_log`, `NSLog` and standard error on iOS.
- Adapters for logging libraries.
- Other processes of the app, and the device's other apps.
- Persistence between runs, and reading a crash after the process died.
- Regular expressions, saved filters, columns by choice in the viewer.
- Marks on the time line for performance events and accessibility findings.
- Redaction rules the app defines beyond the key list.

## Not verified

- The macOS viewer against an iOS app. On the iOS 27.0 simulator the sample's `println` and
  `HopiLogs.log` lines were read with `hopi logs`, and the module's tests run on a simulator.
- Physical devices, of either platform.
- The cost on iOS and the JVM.
