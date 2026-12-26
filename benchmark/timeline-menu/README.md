# Timeline selection menu

Run from the repository root on macOS with the Swift toolchain.

```sh
benchmark/timeline-menu/run.sh -whole-module-optimization
benchmark/timeline-menu/run.sh
```

The baseline reproduces the menu logic in `LogsView` at `4bd0cd59`. The candidate calls
`Timeline.menuSelection`. Both filter the visible rows by selected ID, decide whether to enable
**Copy Logs as JSON** and look up the tag for **Show Only**. Each sample checks the selected
rows, order, enabled state and tag after timing. Building the timeline, drawing the SwiftUI
menu and executing the copy actions are outside the measurement.

The synthetic timelines contain 50 logs, 100 requests and 10 events, or 100 times as many
of each. The no-logs selection includes every request and event, leaving all logs visible
but unselected. A single selected log still requires scanning all visible rows.

## Results

Apple M2, macOS 27.0.1, Swift 6.4, 2026-12-26. Times in milliseconds, median of three
process medians per build. Each process warms up three times and times 15 preparations
per case with deterministic hashing. Both builds use `-O`. WMO adds `-whole-module-optimization`.

| Selection | Visible | WMO baseline | WMO candidate | Speedup | Baseline | Candidate | Speedup |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| All | 160 | 0.17167 | 0.01100 | 15.6× | 0.17238 | 0.01108 | 15.6× |
| Last log | 160 | 0.01717 | 0.00788 | 2.2× | 0.01604 | 0.00800 | 2.0× |
| No logs | 160 | 0.01450 | 0.00983 | 1.5× | 0.01333 | 0.00992 | 1.3× |
| All | 16,000 | 17.28537 | 1.23192 | 14.0× | 17.35112 | 1.25854 | 13.8× |
| Last log | 16,000 | 1.29825 | 0.92004 | 1.4× | 1.33204 | 0.92071 | 1.4× |
| No logs | 16,000 | 1.72325 | 1.27429 | 1.4× | 1.54800 | 1.28046 | 1.2× |
