# Memory used by `hopi curl`

Use a HotSpot JDK 17 (`java` on PATH) and two CLI installations, one from
`4bd0cd593f281e841dda1b711f380257253cdc49` and one from this change. Each installation
includes the matching JVM runtime. In separate checkouts the `:hopi-cli:installDist`
task produces `hopi-cli/build/install/hopi-cli`. From the candidate repository root,
pass the two classpaths in order. Keep the wildcards quoted.

```sh
base=../base/hopi-cli/build/install/hopi-cli
candidate=hopi-cli/build/install/hopi-cli
sh benchmark/cli/curl/run.sh "$base/lib/*" "$candidate/lib/*"
```

The runner uses the Kotlin 2.2.21 compiler JARs from the Gradle cache under
`GRADLE_USER_HOME` (default `~/.gradle`). It compiles [CurlMemory.kt](CurlMemory.kt)
and the CLI's [loopback test adapter](../../../hopi-cli/src/test/kotlin/dev/koga/hopi/cli/TestSupport.kt)
against the base installation in a temporary directory. It runs offline and needs no
system `kotlinc` or Gradle invocation once the installations and cache are ready.

Each row starts a fresh 128 MiB runtime and a separate CLI JVM on IPv4 loopback.
A synthetic JSON POST has a small request and a full response in `HopiStore`.
The client runs `hopi curl 1 --bridge-file …` through `runCli`. Every successful invocation
must match the same redacted output byte for byte, including the final LF, with empty stderr.
The runner checks that the stored transaction remains intact, including after a client failure.
Only the base CLI with the base runtime at 32 MiB may report a Java heap OOM.

The socket adapter counts the real `get` request and reply of `AgentBridgeServer`, including
each LF and excluding authentication and `hello`. The CLI and writer columns give median
allocated bytes from `ThreadMXBean` over five runs after two warmups. The CLI counter covers
`runCli` on the calling thread. Each connection has a new writer thread, counted from its
start through encoding the last reply slice, including `hello`. Allocation totals can vary
with socket buffering and the JVM. They do not measure peak heap or retained memory.

## Recorded run

The Kotlin benchmark ran on 2026-12-26 on macOS arm64 with Corretto 17.0.13 and two
active processors per JVM. The candidate used the base installation with the three
production sources from `f59b8ebe` compiled directly with Kotlin 2.2.21 and their classes
placed in the corresponding CLI and core JARs.

```text
cli/runtime response_KiB cli_heap_MiB get_B reply_B writer_alloc_B cli_alloc_B stdout_B
base/base 1 192 21 1957 58120 312392 174
candidate/candidate 1 192 45 578 42032 308048 174
base/base 256 192 21 319851 2657960 2468568 174
candidate/candidate 256 192 45 578 42032 306736 174
base/base 8192 192 21 10212937 77916008 58489680 174
candidate/candidate 8192 192 45 578 42032 306736 174
base/candidate 8192 192 21 10212937 77916008 58489624 174
candidate/base 8192 192 45 10212937 77916008 58489824 174
base/base 8192 32 OOM
candidate/candidate 8192 32 45 578 42032 306736 174
```

## Reading the request body

For `get 1 --body request`, use base `88889606` and the candidate. Both runtimes
already support omitting the response. The probe checks the same 35 redacted output
bytes without a newline and measures median wall time inside `runCli` in microseconds.

```sh
HOPI_BENCH_GET_REQUEST=1 sh benchmark/cli/curl/run.sh "$base/lib/*" "$candidate/lib/*"
```

On macOS arm64 with Corretto 17.0.13 and Kotlin 2.2.21, the candidate replaced
the CLI classes compiled from Main.kt in the base installation. The heap cap was
192 MiB. The request grew from 21 to 45 bytes. The store kept the full response.

| Response | Reply bytes before → after | CLI allocated bytes before → after | Median µs before → after |
| ---: | ---: | ---: | ---: |
| 1 KiB | 1,957 → 578 | 312,880 → 305,944 | 1,396 → 1,057 |
| 256 KiB | 319,851 → 578 | 2,466,408 → 304,632 | 7,380 → 1,285 |
| 8 MiB | 10,212,937 → 578 | 58,487,728 → 304,632 | 90,065 → 1,120 |

At 8 MiB with a 32 MiB CLI heap the base ran out of memory and the candidate
finished. Timings cover a warm local socket exchange and vary with the host.
