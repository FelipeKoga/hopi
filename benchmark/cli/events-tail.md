# Resuming an analytics tail

From the repository root, use JDK 17, an existing CLI installation and the cached compiler
JARs from Kotlin 2.2.21. Set `HOPI_CLI_LIB` if the distribution is outside
`hopi-cli/build/install/hopi-cli/lib`. The script compiles the selected `Main.kt` and the
benchmark directly, using the same installed libraries and JVM bridge for both runs.

```sh
benchmark/cli/events-tail.sh 4bd0cd59
benchmark/cli/events-tail.sh
```

Each run fills a real analytics store with synthetic events, then runs
`hopi events tail --since N --max (held - N) --duration 5s --json` in process over loopback.
Each sample checks the exit code, empty stderr and exact event lines. The table shows
protocol bytes from the two runs on macOS arm64, Corretto 17.0.13.

| Held | Label chars | Since | List reply before → after | All replies before → after | Both directions before → after |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 20 | 32 | 19 | 2,954 → 83 | 3,321 → 450 | 3,481 → 624 |
| 1,000 | 256 | 999 | 368,978 → 85 | 369,571 → 678 | 369,732 → 853 |
| 1,000 | 256 | 0 | 368,978 → 85 | 738,094 → 369,201 | 738,253 → 369,374 |

The list reply includes the status and `end`. The benchmark subtracts the hello reply and
the exact tail output from all replies to isolate it. Both directions include the token,
hello, requests, replies and newlines, excluding transport headers. The larger list cursor
adds 14 request bytes. Resuming just before the newest event saves 99.77% of the full-ring
exchange. Replaying from zero saves 49.97% because the tail still delivers every event.

The two JVM profiles advertise 2 processors with a 96 MiB heap cap and 1 with 32 MiB.
For each case the script prints median elapsed time and CLI-thread allocation over seven
runs after three warm-ups. Timing includes output checks and waiting for the bridge to
observe client EOF. Allocation includes the output capture and excludes the server threads.
With 1,000 events and `--since 999`, allocation fell from about 2.81 MB to 0.31 MB in both
profiles. Adding a 1 ms sleep per 8 KiB of replies on the constrained JVM took the median
from 105.9 ms to 19.5 ms. Local timings vary. Without the delay the same profile measured
25.5 ms before and 30.0 ms after. The bridge still scans the ring for the status query.
