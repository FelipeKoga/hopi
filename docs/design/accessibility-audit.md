# Accessibility audit (design)

Status: v1 built (Android, API 34+) and the same checks built for iOS: `hopi-a11y`, `a11y.audit` and
`a11y.tree` on the bridge, `hopi a11y` and `hopi a11y tree`, the log line, and the macOS viewer's
Tree view. Android verified on the API 35 emulator (see "Measured"); host tests 35/35. iOS verified
on the iPhone 16 Pro simulator, iOS 18.2 only. Android 14 (API 34) verified on a physical device
(see "Measured"); the iOS path has no physical device run and no VoiceOver run.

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

## Checks

| Check (`check`) | Severity | Flag when |
|---|---|---|
| `missingLabel` | error | A visible, important node that is clickable (or has `ACTION_CLICK`), not editable, with no `text` and no `contentDescription` on itself or on a descendant that is not focusable, clickable or editable. The message says "image" for `ImageView` and `ImageButton` |
| `touchTarget` | warning | Clickable and under 48 dp on either side. Not flagged when a `TouchDelegate` rectangle of an ancestor is at least 48 x 48 dp and contains it. A side cut at a scrolling parent's edge is not judged. One pixel of rounding is allowed |
| `unlabeledInput` | error | Editable, with no `hintText`, no `contentDescription`, no `getLabeledBy()` node and no label in a child node (Compose puts a field's label there). The typed text is not a label |
| `focusOrder` | warning | Two neighbouring focusable siblings, in reading order, run against their screen order. Tops within 8 dp are one row. In a row, left to right (right to left in an RTL layout) |

Reading order is child order, moved where `traversalBefore` and `traversalAfter` chains lead from
one sibling to another; a cycle keeps child order. Android's `ViewGroup` already hands native
children over sorted by screen position, so on native screens a fault comes from those two
properties.

`focusOrder` is not judged among the children of a node that was not read to its end (cut by a
limit, or a child went away): an unread sibling or hint could change the reading order. On a
truncated screen this can hide real warnings, such as between the rows of a long list.

Each finding carries: `check`, `severity`, `message`, `class`, `bounds` (screen px), `text`,
`description` and `hint` when set (cut to 100 characters; a password's text is never written), and
`path` (class names and child positions from the root).

### What the checks cannot see

- **Compose widens small targets.** A small `clickable` reports 48 dp bounds, because Compose does
  extend its touch area. A 24 dp Compose clickable is therefore not flagged.
- **Compose's reading order needs a screen reader.** Compose publishes `traversalBefore` and
  `traversalAfter` only while an accessibility service is on. Without one the walk sees declaration
  order, so a `focusOrder` warning on a Compose screen can be false. Every reply carries
  `screenReader`, and the CLI's human output says to check with TalkBack when it is `false`.
- **Dialogs and popups** are separate windows whose list is hidden API: not walked.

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
- **macOS viewer:** the Tree view (⌘4) lists the platform tree of the screen in front, with fold
  and Refresh. There is no audit panel yet.

## Module

`hopi-a11y`, its own Gradle module and runtime (Android only), debug only, kept out of release
builds by `verifyReleaseHasNoRuntime`. It adds no public app API.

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
- **iOS, the parts not yet run.** The checks and the walk are built over `UIAccessibility`. SwiftUI
  publishes its nodes, some with a zero frame, only while VoiceOver runs. A zero-size node is not
  judged as a touch target, and when VoiceOver is off the CLI says the tree may be partial. Open:
  Compose Multiplatform may build its accessibility tree only while an accessibility service is active.
- **Automatic fixes.** The audit reports; it does not change the app.

## Open

- A TalkBack/VoiceOver toggle from the host.
- The audit panel in the viewer.
- Dialogs and popups.
- A right-to-left run on a device (unit tests only so far). API 34 is run (see "Measured"); its
  long-list cost is the open problem above.
- Whether findings should fail a CI check. Default: no, until there is a stable baseline.
- The touch target bar: 48 dp on Android; the iOS check uses 44 pt when it is built.
