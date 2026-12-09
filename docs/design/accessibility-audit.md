# Accessibility audit (design, exploration)

Status: explored, not built. Roadmap item "Accessibility audit". This doc records the decision on
the open question in the roadmap, the Android mechanism it depends on, and the first version's
scope. Nothing here is in the runtime yet. Android API facts are read from the SDK 34 source and
the Compose UI 1.12.1 artifact; only spikes 1 and 2 ran, on the API 35 emulator (see "Spikes").

## Decision

Read the platform's accessibility tree, the one a screen reader reads, and check it. Do not write
a Compose semantics walker as the primary route.

- **Why the platform tree.** On Android, Compose Multiplatform renders into an `AndroidComposeView`
  that exposes its semantics through an `AccessibilityNodeProvider`, so one walk can cover native
  Views and Compose nodes in the same screen. On iOS, `UIAccessibility` (`accessibilityElements`,
  `isAccessibilityElement`, `accessibilityLabel`, `accessibilityFrame`) plays the same role.
- **Why not a Compose walker as the primary route.** The runtime does not depend on Compose today
  (Compose is in the sample only), and a Compose walker would miss native Views in a mixed screen.
  The Compose semantics owner is reachable only through `RootForTest`, a Compose test-facing
  interface with no stability promise, so it is a fallback to evaluate, not the plan.
- **Trade-off accepted.** The platform tree has no colours and no font scale, so contrast and text
  scaling need another source (see "Not in v1").

## Android mechanism and its API floor

Hopi's minSdk is 24. Reading the tree from inside the app is only public from API 34:

- `AccessibilityNodeInfo.getChild()` and `getLabeledBy()` throw `IllegalStateException` in the
  app's own process unless `setQueryFromAppProcessEnabled(view, true)` was called first, and that
  method exists only on API 34+.
- Compose's children are virtual nodes whose ids (`getChildId`) are hidden API, so below API 34
  there is no public way to walk them.

So **v1 requires API 34+**. Below that, `a11y.audit` returns `unsupported` with the reason, and
never a partial report that looks complete.

Spike 1 (see "Spikes"): on API 35 with no accessibility service on, Compose's nodes do come out of
the decor view's tree. So the walk does not depend on a service on API 35. API 34 is not run yet.

## Scope of v1 (Android only, API 34+)

Checks, run on each node of the focused Activity's window (see "How it runs"):

| Check | Source on `AccessibilityNodeInfo` | Flag when |
|---|---|---|
| Missing label on an actionable image or icon | `isClickable`, `className`, `text`, `contentDescription`, `isVisibleToUser`, `importantForAccessibility` | clickable (or has `ACTION_CLICK`), and the node and its non-focusable descendants have no `text` and no `contentDescription`; skip nodes not visible or marked not important. `className` (`ImageView`, `ImageButton`) only names the finding "image" rather than "control" |
| Touch target too small | `isClickable`, `boundsInScreen` (px) and display density | clickable and under 48 dp on either side. A `TouchDelegate` can enlarge the target without changing its bounds, so a hit is a warning that says so |
| Unlabeled input | `isEditable`, `hintText`, `contentDescription`, `getLabeledBy()` | editable, with empty `hintText`, empty `contentDescription`, and no labelled-by node. `getLabeledBy()` is API 34+ like the rest |
| Focus order | `isFocusable`, `boundsInScreen`, child index | two sibling focusable nodes where the child order disagrees with their on-screen order. A row is two nodes whose tops are within 8 dp. In a left-to-right layout, the later child's top more than 8 dp above the earlier one's is out of order, and within a row the later child whose left edge is before the earlier one's is out of order; in right-to-left, use the right edge. Reported as a warning |

Each finding carries: the check name, the node's class, its bounds, its text or content
description (truncated), and its path from the root, so an agent can locate it.

## How it runs

- **On demand only.** Never on a timer, never on a frame. Zero cost when nothing asks.
- **Triggered from the bridge or the CLI.** No button in the app and no in-app screen (the rule in
  `ROADMAP.md`: the surfaces are the bridge/CLI, the macOS viewer and the log line).
- **Main thread, in slices.** Reading a node is a main-thread call, so the walk runs on the main
  thread. Each message reads nodes for at most 4 ms and posts the next slice for a later frame, so
  the UI keeps its frames. A slice can overshoot by at most one node read, since a single read
  cannot be split. The walk ends when the tree is done or when a limit is hit: 2,000 nodes or 10 s
  of wall time. Then the report says `truncated`, and a walk that stops early is never presented
  as a full audit. (The earlier single 8 ms budget per walk was wrong; spike 2 below.)
- **Windows.** v1 walks the focused Activity's decor view only. Dialogs and popups are separate
  windows and their list is hidden API, so they are not covered in v1 (see "Open for the owner").

```
agent / CLI                 app process (debug, API 34+)
-----------                 ----------------------------
a11y.audit  ──bridge──▶  hopi-a11y runtime
                           │ post to main thread
                           ▼
                         walk focused decor view, 4 ms slices (2,000 nodes, 10 s)
                           │ findings or "truncated"
◀──────────── JSON ────────┘
```

Surfaces (v1): bridge command `a11y.audit`, CLI `hopi a11y`, and one NDJSON line per run. The
macOS viewer panel is deferred (see "Open for the owner"), so v1 does not meet the three-surface
rule yet; the owner decides whether to accept that.

## Module

A new runtime module, `hopi-a11y`, in its own Gradle module like the other tools. It is off by
default, debug only, enabled through the Gradle plugin DSL, and kept out of release builds by the
existing `verifyReleaseHasNoRuntime` check. Its API surface (if any) goes in `hopi-api`, which does
nothing alone.

## Cost

- Off: zero (no listener, no hook, no module code reached).
- On demand: one tree walk per request. Measured (spike 2, API 35 emulator, a 22-node screen, eight
  walks): 12.8 to 19.8 ms each, so about 0.6 to 0.9 ms of main-thread time per node; the first walk
  after launch took 106 ms. These figures are extrapolated from one 22-node screen, and they include
  fixed per-walk costs, so the true per-node cost may be lower. At that rate a 2,000-node walk is
  about 1.2 to 1.8 s of main-thread time. Spread over frames at one 4 ms slice per 60 Hz frame,
  that is about 290 to 450 slices, or 4.8 to 7.5 s of wall time. On a 30 Hz device the same walk
  takes about twice as long, so the 10 s limit can stop it before 2,000 nodes. Per-device figures
  are not measured yet.

## Not in v1

- **Contrast.** Not in the accessibility tree. It needs the rendered pixels behind a text node. A
  later version can sample the screenshot under each text's bounds; it is not free, so it stays
  on demand.
- **Font scaling.** Needs the text size and the system font scale per node. Report only after the
  tree exposes it reliably; not guessed from pixel height.
- **Below API 34.** Returns `unsupported`. A Compose-only fallback is the only route left there,
  and it depends on `RootForTest`, so it is not planned.
- **iOS.** Same checks over `UIAccessibility`, after Android works end to end on the sample. Open
  question: Compose Multiplatform may build its accessibility tree only while an accessibility
  service is active; to check before the iOS phase.
- **Automatic fixes.** The audit reports; it does not change the app.

## Open for the owner

- Whether the 48 dp target is the bar (Material's guidance) or 44 pt on both platforms (Apple's).
  Default in v1: 48 dp on Android; the iOS check uses 44 pt when it is built.
- Whether findings should fail a CI check. Default: no. The audit is a dev tool, and a failing
  gate needs a stable baseline first.
- Whether v1 may ship without the macOS viewer panel (the bridge and the CLI first). Default: yes,
  the panel comes after the CLI output is settled.
- Whether dialogs and popups must be covered in v1. Their windows are hidden API; default: no.

## Spikes (before any code)

Done on the local API 35 emulator (`Grifo_API_35`, Google image). The spike was a throwaway branch
that read the tree from the sample's `MainActivity` and was never merged. API 34 is not run: no API
34 image is installed here.

1. **Compose without a service: passed on API 35.** `enabled_accessibility_services` was `null`.
   The walk from the decor view returned 22 nodes: a `ComposeView` host whose children are `View`,
   `TextView` and `Button` nodes, with the text of the buttons in child `TextView`s. So Compose is
   not gated on a service here. The same check on API 34 is still open.
2. **Walk cost: over budget.** `setQueryFromAppProcessEnabled(decor, true)` was set before the walk.
   Steady walks took 12.8 to 19.8 ms for 22 nodes; the first took 106 ms. The 8 ms per-walk budget
   fails already at 22 nodes, so the design now uses 4 ms slices (see "How it runs"). Not measured:
   the same walk with an accessibility service on, and a large screen (the 500-node case).
3. **Label rule needs descendants.** A clickable `Button` has no text of its own; its label is in a
   child `TextView`. The missing-label check therefore reads the text of non-focusable descendants,
   as the table says. A check on the node alone would flag every Compose button.

## Verification plan

- Unit tests on a fake node tree: each check flags its case and not its neighbour, including the
  focus-order rule's tolerance boundary.
- Sample app, after spike 1 passes: a screen with known faults (an unlabeled icon button, a 24 dp
  clickable, an unlabeled text field) must produce exactly those findings, on a native screen and
  on a Compose screen.
- Emulator run (API 34 and 35): `hopi a11y` against the sample, output checked by hand.
- Large screen: per-node cost on a long list (the sample's giant-list screen), to confirm the 4 ms
  slice, the 2,000-node cap and the 10 s wall limit. At 60 Hz, 2,000 nodes should take 4.8 to 7.5 s
  of wall time; record whether the walk reaches 2,000 nodes or stops on `truncated` first. Not run
  yet.
