# Fragmented OkHttp response capture

On an 8 MiB response delivered 128 bytes at a time with Full Bodies enabled, the median
`ResponseBody.bytes()` call fell from 117.05 to 10.37 ms (11.3×) on the host JVM.
The gain depends on both fragmentation and retaining the earlier bytes in the same sink.
Draining the sink on every read or keeping the default 256 KiB cap leaves little to gain.

`Buffer.copyTo(OutputStream, offset, count)` walks from the head. Repeating that walk for
each append to a growing sink makes the work quadratic at a fixed fragment size. For an
append starting at or beyond 256 KiB, the candidate seeks from the nearer end with a
read-only Okio cursor. It closes the cursor on each take and reuses it for the next one.
Short offsets and interior ranges still use `copyTo`. Both paths copy through the same
bounded writer, including when a shared memory grant ends inside a fragment.

## Reproduce

Use JDK 17, the Android SDK and a checkout containing the base commit. From the repository root,
prepare the Android classes, Kotlin dependencies and JVM store once, then run the comparison.

```sh
./gradlew :hopi-network:compileAndroidMain :hopi-cli:installDist
benchmark/android-capture/bounded/run.sh > /tmp/hopi-bounded.csv
```

The script compiles [CaptureBench.kt](CaptureBench.kt) once, then builds two versions of
`BoundedCapture.kt` against identical dependencies. The first comes from the base commit
(optional first argument, default `4bd0cd593f281e841dda1b711f380257253cdc49`), the second
from the working tree. Each version goes first on its own JVM classpath.

`HOPI_BUILD_ROOT` can point at another checkout with compatible prepared outputs. The runner
uses `JAVA_HOME` or the `java` on `PATH`, and loads the Kotlin 2.2.21 compiler, Okio and
OkHttp from the Gradle cache under `GRADLE_USER_HOME` (default `~/.gradle`). It requires
no global `kotlinc`, device, running sample or server.

The [recorded CSV](results.csv) used an Apple M2, macOS 27.0.1, Corretto 17.0.13, Kotlin 2.2.21,
OkHttp 4.12.0 and Okio 3.6.0. The candidate source blob was
`71a3a115d0d6e21c5db61d9b3b2aea655c94b4d1`. Each timed JVM used `-Xmx128m` and
`-XX:ActiveProcessorCount=1` (one processor visible to JVM ergonomics, no OS affinity or CPU quota).
The three rounds ran base first, candidate first and base first again, in fresh JVMs for each
version and each benchmark. The tables show the median of the three round medians in milliseconds.
Each round has one untimed sample per cell followed by seven timed samples. The CSV also gives
the minimum and maximum per round. Small differences can reflect scheduling, JIT and GC noise.

## Direct capture

`retained` simulates accumulation in a single Okio buffer. `drained` skips each fragment after
capture. Both time the writes, `take` calls, any skips and `freeze` with a cap equal to the body
size. The block join and validation happen after timing. Each sample averages the individual
times for 16 passes at 64 KiB, four at 256 KiB and one for larger bodies.

| Sink | Body | Fragment | Base ms | Candidate ms | Base / candidate |
| --- | ---: | ---: | ---: | ---: | ---: |
| Retained | 64 KiB | 8 KiB | 0.0045 | 0.0044 | 1.02× |
| Retained | 256 KiB | 128 B | 0.0935 | 0.0937 | 1.00× |
| Retained | 2 MiB | 128 B | 4.7391 | 0.4985 | 9.51× |
| Retained | 8 MiB | 8 KiB | 2.4983 | 0.7629 | 3.27× |
| Retained | 8 MiB | 1 KiB | 13.7265 | 0.7850 | 17.49× |
| Retained | 8 MiB | 128 B | 106.1252 | 1.9201 | 55.27× |
| Drained | 2 MiB | 1 KiB | 0.1280 | 0.1385 | 0.92× |
| Drained | 8 MiB | 128 B | 1.6439 | 1.6375 | 1.00× |

Warm-up covers 100 passes per sink at 256 KiB / 1 KiB and 24 more at 2 MiB / 128 B.
This exercises both copy paths before measurement. Both benchmarks repeat a fragment
generated with `java.util.Random(4901L)` and check the length and sampled bytes after timing.

## OkHttp read

`bytes` times a single real `ResponseBody.bytes()` call. An in-memory source simulates a known-length
response and limits the size of each read. The request never executes. With capture enabled the
benchmark wraps the body through `OkHttpRecord`, runs the production response tee and submits its
record to `HopiStore`. Cap zero in this benchmark bypasses the wrapper. After timing it checks
the app bytes, waits for the store, then compares the entire saved prefix, total and truncation.
Warm-up covers 64 default-cap reads at 256 KiB / 1 KiB and 24 full reads at 2 MiB / 128 B.

| Body | Fragment | Cap | Base ms | Candidate ms | Base / candidate |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 64 KiB | 8 KiB | 256 KiB | 0.0158 | 0.0162 | 0.98× |
| 256 KiB | 8 KiB | 256 KiB | 0.0398 | 0.0398 | 1.00× |
| 256 KiB | 128 B | 256 KiB | 0.1563 | 0.1934 | 0.81× |
| 256 KiB | 128 B | Off | 0.0771 | 0.1168 | 0.66× |
| 2 MiB | 128 B | 8 MiB | 6.0616 | 1.0095 | 6.00× |
| 2 MiB | 128 B | 256 KiB | 0.8641 | 0.7493 | 1.15× |
| 2 MiB | 128 B | Off | 0.3446 | 0.6450 | 0.53× |
| 8 MiB | 8 KiB | 8 MiB | 5.8687 | 3.3198 | 1.77× |
| 8 MiB | 1 KiB | 8 MiB | 21.8363 | 8.2719 | 2.64× |
| 8 MiB | 128 B | 8 MiB | 117.0457 | 10.3743 | 11.28× |
| 8 MiB | 128 B | 256 KiB | 3.5153 | 3.4912 | 1.01× |
| 8 MiB | 128 B | Off | 2.2345 | 2.2327 | 1.00× |

These are synthetic host timings. They exclude sockets, TLS, server delays, parsing and Android
ART. In particular the 128 B stress case forces 65,536 reads for 8 MiB. A slow connection alone
does not imply that read pattern. At 256 KiB / 128 B the candidate took 37 µs longer with
capture enabled, while the unwrapped control took 40 µs longer. The cursor never runs at
that size. The unwrapped control at 2 MiB / 128 B also varied substantially between JVMs.
Treat small differences and individual ratios as specific to this run.
