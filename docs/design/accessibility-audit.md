# Accessibility audit (design)

Status: v1 built for Android (API 34+) and iOS: `hopi-a11y`, `a11y.audit` and `a11y.tree` on the
bridge, `hopi a11y` and `hopi a11y tree`, the log line, and the macOS viewer's Accessibility view
(findings and tree). Android verified on the API 35 emulator and an Android 14 (API 34) device (see
"Measured"). iOS verified on simulators only (iPhone 16 Pro Max, iOS 18.2; iPhone 17, iOS 27.0, see "iOS"),
with UIKit, SwiftUI and Compose Multiplatform screens; no physical iPhone and no VoiceOver run (the
simulator has no VoiceOver).

## Decision

Read the platform's accessibility tree, the one a screen reader reads, and check it. Do not write
a Compose semantics walker as the primary route.

- **Why the platform tree.** On Android, Compose Multiplatform renders into an `AndroidComposeView`
  that exposes its semantics through an `AccessibilityNodeProvider`, so one walk covers native
  Views and Compose nodes in the same screen. On iOS, `UIAccessibility` (`accessibilityElements`,
  `isAccessibilityElement`, `accessibilityLabel`, `accessibilityFrame`) plays the same role.
- **Why not a Compose walker as the primary route.** The runtime does not depend on Compose, and a
  Compose walker would miss native Views in a mixed screen. The Compose semantics owner is
  reachable only through `RootForTest`, a test-facing interface with no stability promise.
- **Trade-off accepted.** The platform tree has no colours and no font scale, so contrast and text
  scaling need another source (see "Not in v1").

## Android mechanism and its API floor

Hopi's minSdk is 24. Reading the tree from inside the app is only public from API 34:

- `AccessibilityNodeInfo.getChild()` and `getLabeledBy()` throw `IllegalStateException` in the
  app's own process unless `setQueryFromAppProcessEnabled(view, true)` was called first, and that
  method exists only on API 34+. The runtime calls it by reflection, behind an explicit API check.
- Compose's children are virtual nodes whose ids (`getChildId`) are hidden API, so below API 34
  there is no public way to walk them.

So **v1 requires API 34+**. Below that, `a11y.audit` and `a11y.tree` answer `UNSUPPORTED` with the
reason, never a partial report that looks complete. Compose's nodes come out of the decor view's
tree with no accessibility service on (API 35; API 34 is not run).

## iOS mechanism

`hopi-a11y` has iOS targets. `Hopi.shared.start()` starts its tool when the KMP module declares
`hopi-a11y` (`debugImplementation`), through `HopiStartConfig.a11y`, which the Gradle plugin sets.
The walk reads `UIAccessibility` in the app's own process, on the main queue, in the same slices and
limits as Android:

- The root is the application; its children are every window of its scenes, frontmost first, so an
  alert or a sheet is read with the screen under it (`scope: "all-windows"`).
- A view's children are its `accessibilityElements` when set (the order VoiceOver takes), else its
  subviews. A hidden or fully transparent view, and one with `accessibilityElementsHidden`, has no
  children: VoiceOver reaches nothing inside it, so nothing there is judged.
- `clickable` is a button or link trait, or an enabled `UIControl`; `editable` is a `UITextField`
  or `UITextView`; a field's placeholder is its hint. There are no traversal hints on iOS.
- Positions are device pixels (points times the screen scale); the touch-target bar is 44 pt.
- A node's id (`resourceId` on the wire) is its `accessibilityIdentifier`, where a Compose `testTag`
  arrives too.
- **Without the accessibility runtime.** With no assistive technology on, some iOS versions do not
  load UIKit's accessibility runtime in the app (iOS 18.2 on the simulator; iOS 27.0 does). Then
  every `accessibilityFrame` is zero, no view is an accessibility element, and a SwiftUI hosting
  view answers an empty `accessibilityElements`. The walk detects it (the key window has no
  accessibility frame) and, only then, falls back on public UIKit: a view's frame is its bounds
  converted to screen coordinates, an empty element list means the subviews, and an enabled
  control or a field counts as focusable. The app's own choices cannot be told from the defaults
  then: a control it set `isAccessibilityElement = false`, or a container it emptied with
  `accessibilityElements = []`, is still read and can be reported, and a disabled control is not
  judged. With the runtime loaded, a zero frame and an empty element list are
  kept as the app published them (an empty list hides the children, as from VoiceOver). UIKit and Compose Multiplatform screens are then read in full; SwiftUI's own controls
  are not (they exist only as accessibility nodes), which the VoiceOver note covers.
- `screenReader` is `UIAccessibilityIsVoiceOverRunning()`. When it is false the CLI and the viewer
  say SwiftUI may have published only some nodes.

### Acceptance (iOS)

Each is proven by a test or by a run of the sample with its `-a11y uikit|swiftui` launch argument
and the commands in `docs/GUIDE.md`:

1. On the sample's UIKit screen, `hopi a11y` reports exactly one finding per check: the unlabeled
   image button, the 24 pt button, the field with no placeholder, the row whose
   `accessibilityElements` run right to left; and nothing for the labeled, 44 pt and placeholder
   controls (recorded run).
2. Nothing inside a hidden, transparent or `accessibilityElementsHidden` view is read or reported
   (`IosNodeSourceTest`, on the simulator, fails without the change; recorded run).
3. A window on screen reads as visible (`IosNodeSourceTest`).
4. The sample's Compose screen gives no `focusOrder` warning for its top bar, a title centred beside
   a taller button (`ChecksTest`; recorded run).
5. The CLI gives an iOS walk the VoiceOver note and not the TalkBack one (`A11yCliTest`); the viewer
   shows the VoiceOver note (`AuditTests`).
6. Without the accessibility runtime (iOS 18.2), the UIKit screen gives the same four findings as on
   iOS 27.0 and the Compose screen its whole tree (`IosNodeSourceTest`, whose test binary loads no
   runtime; recorded runs on both versions).

### Measured (iOS)

Debug sample, 2026-12-11, VoiceOver off. A simulator runs on the Mac's CPU: these are not a
phone's figures.

| Screen | iOS | Nodes | Wall | Main thread | Findings |
|---|---|---|---|---|---|
| UIKit (`-a11y uikit`) | 27.0 | 33 | 364 to 948 ms | 75 to 122 ms | 4, one per check (8 before the hidden-view fix) |
| UIKit | 18.2 | 34 | 45 to 98 ms | 13 to 30 ms | 4, one per check (5 nodes, none, before the runtime fallback) |
| SwiftUI (`-a11y swiftui`) | 27.0 | 22 | 176 to 1,995 ms | 54 to 685 ms | 10, see below |
| SwiftUI | 18.2 | 24 | 21 to 42 ms | 7 to 8 ms | 3, on the UIKit-backed text fields only |
| Compose (the sample's own screen) | 27.0 | 25 | 44 to 146 ms | 10 to 46 ms | none (1 `focusOrder` before the row fix) |
| Compose | 18.2 | 26 | 44 to 49 ms | 16 to 18 ms | none |

With VoiceOver off, iOS 27.0 loads the accessibility runtime, and SwiftUI and Compose Multiplatform
publish their nodes with frames. iOS 18.2 does not (see "Without the accessibility runtime"). SwiftUI
reports what is actually tappable: a `Button` whose label is a 24 pt image is a 24 pt target even
inside a larger `.frame`, and a rounded-border `TextField` is 34 pt tall, so the SwiftUI screen
gives more `touchTarget` warnings than the UIKit one, all of them real.

## Checks

| Check (`check`) | Severity | Flag when |
|---|---|---|
| `missingLabel` | error | A visible, important node that is clickable (or has `ACTION_CLICK`), not editable, with no `text` and no `contentDescription` on itself or on a descendant that is not focusable, clickable or editable. The message says "image" for `ImageView` and `ImageButton` |
| `touchTarget` | warning | Clickable and under 48 dp on either side (44 pt on iOS). Not flagged when a `TouchDelegate` rectangle of an ancestor is at least 48 x 48 dp and contains it. A side cut at a scrolling parent's edge is not judged. One pixel of rounding is allowed |
| `unlabeledInput` | error | Editable, with no `hintText`, no `contentDescription`, no `getLabeledBy()` node and no label in a child node (Compose puts a field's label there). The typed text is not a label |
| `focusOrder` | warning | Two neighbouring focusable siblings, in reading order, run against their screen order. Tops, or vertical centres, within 8 dp are one row (a title centred beside a taller button shares its row). In a row, left to right (right to left in an RTL layout) |

Reading order is child order, moved where `traversalBefore` and `traversalAfter` chains lead from
one sibling to another; a cycle keeps child order. Android's `ViewGroup` already hands native
children over sorted by screen position, so on native screens a fault comes from those two
properties.

`focusOrder` is not judged among the children of a node that was not read to its end (cut by a
limit, or a child went away): an unread sibling or hint could change the reading order. On a
truncated screen this can hide real warnings, such as between the rows of a long list.

Each finding carries: `check`, `severity`, `message`, `class`, `bounds` (screen px), `text`,
`description` and `hint` when set (cut to 100 characters; a password's text is never written),
`resourceId` when the view has an id, `node` (its node in `a11y.tree`) and `path` (class names and
child positions from the root).

### What the checks cannot see

- **Compose widens small targets.** A small `clickable` reports 48 dp bounds, because Compose does
  extend its touch area. A 24 dp Compose clickable is therefore not flagged.
- **Compose's reading order needs a screen reader.** Compose publishes `traversalBefore` and
  `traversalAfter` only while an accessibility service is on. Without one the walk sees declaration
  order, so a `focusOrder` warning on a Compose screen can be false. Every reply carries
  `screenReader`, and the CLI's human output says to check with TalkBack when it is `false`.
- **Dialogs and popups** on Android are separate windows whose list is hidden API: not walked. iOS
  reads every window of the app's scenes, frontmost first.

## How it runs

- **On demand only.** Never on a timer, never on a frame. Nothing is read until the bridge asks;
  meanwhile the runtime only keeps which Activity is resumed.
- **Triggered from the bridge, the CLI or the viewer.** No button and no screen in the app.
- **Main thread, in slices.** Each message reads nodes for at most 4 ms, then posts the next one
  after a pause of at least 16 ms and at least twice the slice it follows (so a slow device gets room
  to draw; about 33% of the main thread on a device). A slice overshoots by at most one node read,
  which cannot be split. The walk ends when the tree is done, at 2,000 nodes, or at 2 s of wall time.
  Then the reply has
  `truncated: true` and `truncatedBy` (`nodes` or `time`), and cut nodes are flagged `incomplete`:
  a check never reports a missing label for a node whose children were not read. Children the
  platform no longer had are counted in `unread`, which can be set without `truncated`; the CLI and
  the viewer warn about each on its own.
- **One walk at a time**, on the focused Activity's decor view. With no resumed Activity (app in
  the background) the command answers `NOT_FOUND`.

```
hopi a11y / viewer          app process (debug, API 34+)
------------------          ----------------------------
a11y.audit  --bridge-->     hopi-a11y
a11y.tree                     | post to main thread
                              v
                            walk focused decor view, 4 ms slices (2,000 nodes, 2 s)
                              | checks run off the main thread
<------- one JSON line -------+       (audit also writes one log line, tag HopiA11y)
```

## Surfaces

- **Setup:** `debugImplementation("io.github.felipekoga.hopi:hopi-a11y:<version>")` beside
  `hopi-network`. As every tool it is off by default: declaring the runtime turns it on. The Gradle
  plugin needs no DSL block, and the release guard refuses it in a non-debuggable variant.
- **Bridge:** `a11y.audit` and `a11y.tree`, after `hello` on the same connection; `hello` carries
  `"a11y": true` (`docs/ARCHITECTURE.md`, "Wire protocol").
- **CLI:** `hopi a11y` and `hopi a11y tree`; `--json` prints the one line. Findings do not change
  the exit code.
- **Log:** one line per audit under `HopiA11y` with counts, classes and bounds, no screen text.
- **macOS viewer:** the Accessibility view (⌘5): the findings on the left, the tree on the right
  with a mark on each node that has findings, and the same notes as the CLI (partial walk, focused
  window only on Android, VoiceOver off on iOS).

## Module

`hopi-a11y`, its own Gradle module and runtime (Android and iOS), debug only, kept out of release
builds by `verifyReleaseHasNoRuntime` and, on iOS, by the release guard and
`verifyIosReleaseExcludesCapture`. It adds no public app API; on iOS the Gradle plugin sets
`HopiStartConfig.a11y` (in `hopi-start`) when the KMP module declares `hopi-a11y`.

## Cost

Off: zero. Not declared: no code at all. On demand: one walk per request.

### Measured

API 35 emulator (`Grifo_API_35`), 2026-12-10, debug sample (`--es a11y native|compose|large`).
An emulator on a Mac is not a phone: compare on a device before relying on these.

| Screen | Nodes | Wall | Main thread | Longest slice |
|---|---|---|---|---|
| Native faults (6 runs) | 12 | 2 to 27 ms | 2.4 to 7.4 ms | 4.3 ms |
| Compose faults (6 runs) | 13 | 3 to 82 ms | 3.2 to 27.1 ms | 11.2 ms (first run), then 4.1 ms |
| 2,500-row list | 698 to 1,616 | 10.0 s (cut by time) | 2.0 to 2.1 s | 9.4 to 30.5 ms |

Android 14 (API 34) device, Wi-Fi ADB, the debug sample, 2026-12-11. The screens are the same as above:

| Screen | Nodes | Wall | Main thread | Longest slice |
|---|---|---|---|---|
| Native faults (1 run) | 12 | 76 ms | 26 to 30 ms | 5.4 ms |
| Compose faults, TalkBack on (1 run) | 13 | 290 ms | 86 ms | not recorded |
| Long list (2 runs) | 325 to 344 | 10.0 s (cut by time) | 4.2 s | 17.7 to 19.2 ms |

On the device the native and Compose screens gave the same findings as on the emulator, and with
TalkBack on the Compose `focusOrder` warning went away, as the emulator showed. The long list is the
problem: a device costs about 12 ms per node, against 1.3 to 3 ms on the emulator, so the time limit
cuts the walk at about 330 nodes, and the main thread is busy for 4.2 s of the 10 s (slices up to
19 ms). A screen that large will drop frames while it is audited.

**Change after that run (2026-12-11):** the wall limit is 2 s, and the pause between slices is at
least twice the slice before it. Same device, same sample, same long list: the walk stops at 46 to
55 nodes in 2.0 s, the main thread is busy 0.64 s (32%), and the slowest slice is 17.5 to 18.3 ms
(one node read, which cannot be split). The native screen still gives its four findings in 120 ms.
The cost is coverage: a long list is audited only in part, and the reply says so (`truncated`). A
higher wall limit (4 s, for example) would cover about 100 nodes at the same 32%.

A regression found on the way: the Android walk passed `System.nanoTime()` as the slice start while
the walker counts on `monotonicNanos()`. The two clocks have different origins, so no slice ever
ended and one slice read the whole screen to the node cap. Introduced with the move of the walker to
`commonMain` (commit `6386edb`); host tests did not catch it. Fixed by sharing the walker's clock.

The first walk after launch is the slow one. The times in the table do not include reading the
root, which `mainMs` and `maxSliceMs` now count. On the long list a node cost about 1.3 to 3 ms of
main-thread time (the low end is from two later CLI runs: 1,559 nodes at 1.3 ms and 1,067 at
2.1 ms), above the 0.6 to 0.9 ms the exploration estimated from one small screen, so the
**the time limit was reached long before the 2,000-node cap** (this table is from before the 2 s
change; on the device the limit is now reached at about 50 nodes): expect truncation on large screens. The cap is covered by unit tests only. A
single read can stretch a slice to about 30 ms, so a large screen can drop a frame while audited.
Node counts for the same list varied widely between runs; the cause is not established (the
main-thread time of the 1,616-node run, read from the viewer, was not recorded).

On the faulty sample screens: the native one gave exactly one finding per check. The Compose one
gave three (`missingLabel`, `unlabeledInput`, `focusOrder`) without a screen reader and two with
TalkBack on, where the reading order is geometric and the `focusOrder` warning goes away. Neither
flagged the 24 dp Compose box (see "What the checks cannot see").

## Not in v1

- **Contrast.** Not in the accessibility tree. It needs the rendered pixels behind a text node.
- **Font scaling.** Needs the text size and the system font scale per node.
- **Below API 34.** Answers `UNSUPPORTED`. A Compose-only fallback would depend on `RootForTest`.
- **iOS without VoiceOver.** On iOS 18.2 the accessibility runtime is not loaded, so SwiftUI's
  own controls are not read; UIKit and Compose Multiplatform are, through the fallback (see "iOS
  mechanism"). On iOS 27.0 everything is published (see "Measured (iOS)"). A zero-size node is not judged as a touch target, and when
  VoiceOver is off the CLI and the viewer say the tree may be partial. A run with VoiceOver on needs
  a physical iPhone.
- **Automatic fixes.** The audit reports; it does not change the app.

## Open

- A TalkBack/VoiceOver toggle from the host.
- Dialogs and popups on Android.
- iOS: a physical iPhone, VoiceOver on (`screenReader: true`), `accessibilityViewIsModal` (the
  siblings of a modal view are still read), and containers that publish their elements only through
  `accessibilityElementCount` and `accessibilityElement(at:)` (none seen in the sample's screens).
- A right-to-left run on a device (unit tests only so far). API 34 is run (see "Measured"); its
  long-list cost is the open problem above.
- Whether findings should fail a CI check. Default: no, until there is a stable baseline.
- The touch target bar: 48 dp on Android, 44 pt on iOS.
