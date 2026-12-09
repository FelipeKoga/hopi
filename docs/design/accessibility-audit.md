# Accessibility audit (design, exploration)

Status: explored, not built. Roadmap item "Accessibility audit". This doc records the decision on
the open question in the roadmap and the first version's scope. Nothing here is in the runtime yet.

## Decision

Read the platform's accessibility tree, the same one a screen reader reads, and check it. Do not
write a Compose semantics walker.

- **Why the platform tree.** On Android, Compose Multiplatform renders into an `AndroidComposeView`
  whose `AccessibilityNodeProvider` exposes the semantics tree as `AccessibilityNodeInfo`. Native
  Views and Compose screens come out of one walk, and what the audit flags is what TalkBack
  actually announces. On iOS, the same holds for `UIAccessibility` (`accessibilityElements`,
  `isAccessibilityElement`, `accessibilityLabel`, `accessibilityFrame`).
- **Why not a Compose walker.** The semantics owner is reachable only through Compose internals
  (`LocalSemanticsOwner` is internal). A walker would make the runtime depend on Compose, which it
  does not do today (Compose is in the sample only), and it would miss native Views in a mixed
  screen.
- **Trade-off accepted.** The platform tree has no colours and no font scale, so contrast and text
  scaling need a different source (see "Not in v1").

## Scope of v1 (Android only)

Checks, each on the nodes of the current window:

| Check | Source on `AccessibilityNodeInfo` | Flag when |
|---|---|---|
| Missing label on an actionable image or icon | `isClickable`, `className`, `contentDescription`, `text` | clickable, has no `contentDescription` and no `text` |
| Touch target too small | `boundsInScreen` (px) and display density | clickable and under 48 dp on either side |
| Unlabeled input | `isEditable`, `hintText`, `contentDescription`, labelled-by | editable with no hint and no label |
| Focus order | traversal order of the child list, `isFocusable` | a focusable node sits outside the reading order of its parent (reported as a warning, not an error) |

Each finding carries: the check name, the node's class, its bounds, its text or content
description (truncated), and its path from the root, so an agent can locate it.

## How it runs

- **On demand only.** Never on a timer, never on a frame. Zero cost when nothing asks.
- **Triggered from the bridge or the CLI.** No button in the app and no in-app screen (the rule in
  `ROADMAP.md`: the surfaces are the bridge/CLI, the macOS viewer and the log line).
- **Off the main thread where possible.** The walk must read nodes on the main thread (Android
  requires it for `AccessibilityNodeInfo`), so the walk is on the main thread and bounded: the cap
  is 2,000 nodes, and a walk that hits it reports "truncated" instead of running on.

```
agent / CLI                 app process
-----------                 -----------
a11y.audit  ──bridge──▶  runtime (debug only)
                           │ post to main thread
                           ▼
                         walk window roots (bounded)
                           │ findings
◀──────────── JSON ────────┘
```

Surfaces (v1): bridge command `a11y.audit`, CLI `hopi a11y`, and one NDJSON line per run. The
macOS viewer gets a panel only after the CLI output is settled.

## Cost

- Off: zero (no listener, no hook).
- On demand: one tree walk per request, on the main thread, bounded by the node cap. Measured
  target to be set in the design's "As built" section after the first run on the sample app
  (target: a 500-node screen under 5 ms on the emulator; a number, not a claim, until measured).

## Not in v1

- **Contrast.** Not in the accessibility tree. It needs the rendered pixels behind a text node. A
  later version can sample the screenshot under each text bounds; it is not free, so it stays
  on demand.
- **Font scaling.** Needs the text size and the system font scale per node. Report only after the
  tree exposes it reliably; not guessed from pixel height.
- **iOS.** Same checks over `UIAccessibility`, after Android works end to end on the sample.
- **Automatic fixes.** The audit reports; it does not change the app.

## Open for the owner

- Whether the 48 dp target is the bar (Material's guidance) or 44 pt on both platforms (Apple's).
  Default in v1: 48 dp on Android; the iOS check uses 44 pt when it is built.
- Whether findings should fail a CI check. Default: no. The audit is a dev tool, and a failing
  gate needs a stable baseline first.

## Verification plan

- Unit tests on a fake node tree: each check flags its case and not its neighbour.
- Sample app: a screen with known faults (an unlabeled icon button, a 24 dp clickable, an
  unlabeled text field) must produce exactly those findings, on a native screen and on a Compose
  screen.
- Emulator run (API 35): `hopi a11y` against the sample, output checked by hand.
