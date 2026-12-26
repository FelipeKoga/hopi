# Matching accessibility findings in the macOS viewer

Run from the repository root on a Mac with Xcode. The optional revision replaces only
`AccessibilitySession.swift` so both builds use the same fixtures and supporting code.

```sh
benchmark/accessibility/run.sh 4bd0cd593f281e841dda1b711f380257253cdc49
benchmark/accessibility/run.sh
```

The benchmark decodes separate audit and tree replies before timing the main actor's
`AccessibilitySession.apply`. This includes matching, severity aggregation and session updates.
Each stale finding has moved down one pixel and can no longer match any node. The benchmark
checks every result outside the timer. It excludes the device walk, transport, decoding and UI
rendering. An entire screen of moved buttons is a stress case.

## Results

Apple M2, macOS 27.0.1, Swift 6.4 with `-O -whole-module-optimization`. Times in milliseconds,
median of five alternating runs per build. Each run discards three warmups and measures 15 calls.

| Nodes | Findings | Stale | Before p50 | After p50 | Before p90 | After p90 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100 | 10 | 0 | 0.00133 | 0.00133 | 0.00275 | 0.00292 |
| 100 | 10 | 10 | 0.00650 | 0.00662 | 0.00658 | 0.00667 |
| 500 | 100 | 0 | 0.00825 | 0.00813 | 0.01067 | 0.01008 |
| 500 | 100 | 100 | 0.30838 | 0.04733 | 0.31267 | 0.04904 |
| 2,000 | 1,999 | 0 | 0.15892 | 0.15621 | 0.16550 | 0.15892 |
| 2,000 | 1,999 | 1 | 0.16979 | 0.17150 | 0.17304 | 0.22158 |
| 2,000 | 1,999 | 199 | 2.59229 | 0.31721 | 3.00021 | 0.35546 |
| 2,000 | 1,999 | 1,999 | 26.29992 | 0.34558 | 31.47488 | 0.39750 |

Direct matches need no index. With one stale finding, indexing all 2,000 nodes cost about
0.30 ms versus 0.17 ms for a scan in a separate trial. The costs converged near 12 full scans.
The viewer allows up to 16 scans because some matches occur early. Beyond that it indexes the
first ID per class and bounds once, keeping expected work linear in nodes plus findings.

The temporary dictionary trades memory for fewer scans. In a separate run, the change in
`malloc_zone_statistics` bytes in use across construction was 144 KiB for 2,000 distinct keys.
The dictionary lives only for this lookup. The crossover and allocation depend on the hardware,
Swift runtime and tree contents. Repeated matches near the start can still favor scanning.
