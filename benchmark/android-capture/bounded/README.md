# Fragmented OkHttp response capture

On an 8 MiB response delivered 128 bytes at a time with Full Bodies enabled, the median
`ResponseBody.bytes()` call fell from 118.56 to 10.47 ms (11.3×) on the host JVM.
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

The script recompiles only `BoundedCapture.kt` from the base (optional first argument, default
`4bd0cd593f281e841dda1b711f380257253cdc49`) and the working tree against identical dependencies.
It puts each build first on its JVM classpath. `HOPI_BUILD_ROOT` can point at another checkout
with compatible prepared outputs. The compiler and Okio/OkHttp jars come from the Gradle
cache. No device, running sample or server is needed.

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
| Retained | 64 KiB | 8 KiB | 0.0047 | 0.0044 | 1.07× |
| Retained | 256 KiB | 128 B | 0.0931 | 0.0936 | 0.99× |
| Retained | 2 MiB | 128 B | 4.7504 | 0.4932 | 9.63× |
| Retained | 8 MiB | 8 KiB | 2.5173 | 0.7393 | 3.40× |
| Retained | 8 MiB | 1 KiB | 13.8458 | 0.7873 | 17.59× |
| Retained | 8 MiB | 128 B | 106.4372 | 2.0980 | 50.73× |
| Drained | 2 MiB | 1 KiB | 0.1323 | 0.1278 | 1.04× |
| Drained | 8 MiB | 128 B | 1.6595 | 1.6425 | 1.01× |

The initial reproduction warmed only the default prefix (100 passes per sink, 256 KiB in
1 KiB reads). Before any product edit the retained 8 MiB / 128 B median was 113.9267 ms,
then 2.1120 ms with the candidate. JIT logs showed recompilation during the first large cases.
The checked-in comparison also warms 24 passes per sink at 2 MiB / 128 B before collecting
results. It preserves the seed (4901), fragment sizes, pass counts and seven-sample median.

## OkHttp read

`bytes` times a single real `ResponseBody.bytes()` call. An in-memory source simulates a known-length
response and limits the size of each read. The request never executes. With capture enabled the
benchmark wraps the body through `OkHttpRecord`, runs the production response tee and submits its
record to `HopiStore`. Cap zero in this benchmark bypasses the wrapper. After timing it checks
the app bytes, waits for the store, then compares the entire saved prefix, total and truncation.
Warm-up covers 64 default-cap reads at 256 KiB / 1 KiB and 24 full reads at 2 MiB / 128 B.

| Body | Fragment | Cap | Base ms | Candidate ms | Base / candidate |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 64 KiB | 8 KiB | 256 KiB | 0.0162 | 0.0162 | 1.00× |
| 256 KiB | 8 KiB | 256 KiB | 0.0403 | 0.0395 | 1.02× |
| 256 KiB | 128 B | 256 KiB | 0.1485 | 0.1938 | 0.77× |
| 256 KiB | 128 B | Off | 0.0741 | 0.1164 | 0.64× |
| 2 MiB | 128 B | 8 MiB | 6.1775 | 0.9639 | 6.41× |
| 8 MiB | 8 KiB | 8 MiB | 6.2248 | 3.5705 | 1.74× |
| 8 MiB | 1 KiB | 8 MiB | 22.8742 | 8.4678 | 2.70× |
| 8 MiB | 128 B | 8 MiB | 118.5578 | 10.4660 | 11.33× |
| 8 MiB | 128 B | 256 KiB | 4.0101 | 3.5579 | 1.13× |
| 8 MiB | 128 B | Off | 2.4356 | 2.2398 | 1.09× |

These are synthetic host timings. They exclude sockets, TLS, server delays, parsing and Android
ART. In particular the 128 B stress case forces 65,536 reads for 8 MiB. A slow connection alone
does not imply that read pattern. At 256 KiB / 128 B the candidate took 45 µs longer with
capture enabled. The unwrapped control also took 42 µs longer across the same JVMs. The
cursor never runs at that size, and this comparison cannot resolve such small differences.
