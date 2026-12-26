# Hopi for macOS

Hopi's viewer: a native SwiftUI app (macOS 26 or later, Liquid Glass). It talks to an app's
bridge over the same NDJSON protocol as the CLI (docs/ARCHITECTURE.md, "Wire protocol").

Reaches apps on Android emulators and devices (`adb forward`, with the app's proof), booted iOS
simulators and JVM apps (`bridge.json` plus token). Five views, ⌘1 to ⌘5 (Rules is a choice inside
Requests):

- **Requests**: the live list, filtered by search, status and method, the selected one in the inspector.
  Right-click a request to mock its response. Select two (⌘-click or ⇧-click) to compare them:
  method, URL, status, headers and bodies, with what differs marked. "Open in Editor" in the Body
  section opens the captured body in the default app for its type, from a private temporary file
  (`$TMPDIR/hopi-bodies/<pid>`, one folder per viewer, removed when that viewer quits).
- **Rules** (inside Requests): mock, fail, delay or edit matching requests; hits, limits, enable
  and remove.
- **Performance**: CPU, memory, frames per second and janky frames as live charts, and hangs,
  janky frames, stalls and memory signals with their stacks. Monitors started here stop when the
  viewer leaves.
- **Events**: the analytics events the app tracked (`hopi-analytics`), with their parameters.
- **Timeline** (⌘4): the app's log lines (`hopi-logs`), a colour per level, with requests and analytics
  events between them by time. Each source works independently. Filter by source, level or tag,
  search or follow the newest activity. The inspector
  shows the whole message, the JSON inside it and what happened within 2 seconds. Copy, export as
  text, or copy and export logs as NDJSON. Clear removes logs only. The view combines up to
  5,000 lines, 10,000 requests and 1,000 events. Nearby rows may be unrelated.
- **Accessibility**: the audit of the app's screen in front (apps with `hopi-a11y`: Android
  API 34+ and iOS): the findings, and the platform accessibility tree with a mark on each node that
  has one, with folding. Read when the view opens and on Refresh.

Launched with `--app <id>` (and optionally `--platform android|ios|jvm`, `--device <serial or
UDID>`), as `hopi viewer --app <id>` does, it attaches that app as soon as a scan finds it, and
no other one meanwhile.

## Filter requests

Use ⌘F to search for part of a URL, a whole method or a status code. Choose a response group
in **Status**. The counts above the table reflect these two filters. Click **GET** to isolate it,
then **POST** to include both. Option-click a method to isolate it again. **All** or deselecting
the last method removes only the method filter. You can select methods with zero matches.

**More** holds methods that do not fit, followed by HEAD, OPTIONS, CONNECT, TRACE and any
additional methods in the session, such as PROPFIND. Its number counts active choices inside.
Toggle several, then press Escape to close it. Only visible requests stay selected, and HAR
and NDJSON export the visible list. If nothing matches, **Reset Filters** shows all traffic.
With no traffic the viewer waits for new requests, keeping the filters even after ⌘K.

## Capture larger bodies

**Full Bodies** starts off on each connection. In **Requests**, turn it on beside the method
filters before making a request. The switch appears when the app supports it. While enabled,
it raises the app's memory budget for new requests and responses. The limit for this mode is
8–64 MiB per body depending on the app's memory. Larger bodies can still be truncated, and later
traffic can evict requests. The viewer fetches details on demand.

The setting stays on across tabs. Turn it off when done. Switching apps, disconnecting or
reconnecting also ends this session's hold. The app returns to its configured limits once the
last client releases them, including any CLI running `tail --full-bodies`.

## Save an export

In **Requests**, export the visible requests as HAR or NDJSON. In **Timeline**, save the
visible rows as text or just the logs as NDJSON. Choose a private local folder outside your
repository. Bodies and log messages can contain sensitive data.

These safeguards apply from 0.3.0. Choose a new name or a writable
regular file. Hopi rejects symbolic links, directories and
special files. It creates a temporary file with mode `0600` in the same folder and replaces
the destination atomically after a successful write. A connection failure, invalid reply,
mismatched request ID or write error leaves the previous export intact. Requests already
removed by the app are skipped and counted.

Each HAR entry includes the request ID in `_hopiId`. When the app reports a rule, `_rule`
and `_ruleApplied` identify the rule and its actions, as in the CLI.

## Build

The [0.4.1 DMG](https://github.com/FelipeKoga/hopi/releases/download/v0.4.1/Hopi-0.4.1.dmg) is distributed without Apple Developer ID signing or notarization. On managed Macs,
use the CLI or build from source if your organization permits it.

```bash
cd hopi-mac
xcodegen generate     # Hopi.xcodeproj from project.yml
xcodebuild -project Hopi.xcodeproj -scheme Hopi -configuration Release -derivedDataPath build build
open build/Build/Products/Release/Hopi.app
```

To read or drive the running viewer from a script or an agent (accessibility tree, click, keys,
wait), use `scripts/viewer-ax` (`scripts/viewer-ax --help`).

## End-to-end tests

The UI tests drive the viewer against a real app: run a debug build with Hopi (the sample works),
keep it making the request named below (the sample's Items screen, Reload; on an emulator the
sample reaches its dev server through `adb reverse tcp:8765 tcp:8765`), then:

```bash
TEST_RUNNER_HOPI_E2E_APP=dev.koga.hopi.sample TEST_RUNNER_HOPI_E2E_PATH=/items \
  xcodebuild test -project Hopi.xcodeproj -scheme Hopi -destination 'platform=macOS'
```

Use a dedicated debug target with synthetic traffic. The rule tests add a one-shot rule named
`hopi-e2e-<UUID>` and wait for its own hit. The mock starts from a completed response. Both
tests check the request marked with the new rule's ID, leaving earlier requests and **Keep
After Restart** untouched. XCTest teardown looks up the exact label even after a failed assertion. If the app
stays disconnected or the label is ambiguous, cleanup fails and reports the label. Check that
label on the original target when it returns. Rule IDs can change after a restart.

To exercise removal against a simulated bridge, including concurrent additions, reused IDs
and disconnection between listing and removing, run these tests without a device.

```bash
xcodebuild test -project Hopi.xcodeproj -scheme Hopi -destination 'platform=macOS' \
  -only-testing:HopiTests/ReconnectTests/testRuleRemovalKeepsTheSentinelAndConcurrentAddition \
  -only-testing:HopiTests/ReconnectTests/testRuleRemovalRejectsReusedIDsAndDisconnectionAfterListing
```

To check teardown on the sample without generating traffic, run the test below. It creates
two rules with the same match, simulates an error after the second save and checks that the
first rule survives cleanup of the second. It then removes the first rule.

```bash
TEST_RUNNER_HOPI_E2E_APP=dev.koga.hopi.sample TEST_RUNNER_HOPI_E2E_PATH=/items \
  xcodebuild test -project Hopi.xcodeproj -scheme Hopi -destination 'platform=macOS' \
    -only-testing:HopiUITests/RulesPerfUITests/testRuleCleanupAfterFailureKeepsTheSentinel
```

To verify persistence, use a sample with **Keep After Restart** already on. Create a disabled
rule with a distinct label, run the test, then restart the sample. Confirm that the disabled
rule is still listed as restored and that the two temporary labels are gone.

The HAR test saves to a private temporary folder owned by the test runner, checks that the
file is nonempty and removes the folder in teardown. It never confirms an overwrite.
To run the UI tests unattended, allow UI automation without a password once with
`sudo automationmodetool enable-automationmode-without-authentication`.
