# Idle tail disconnects

Does a client that disconnects from `events.tail` leave a writer and a subscription behind
until the next analytics event?

Use JDK 17 and Bash. The runner uses `JAVA_HOME` when set, otherwise `java` on `PATH`.
From the repository root, build the CLI distribution once to supply the runtime JARs and
populate the Gradle cache. Skip the build if both are available.

```sh
./gradlew :hopi-cli:installDist
benchmark/bridge/run.sh
```

The script compiles [TailLifecycle.kt](TailLifecycle.kt) once in a temporary directory with
the Kotlin 2.2.21 compiler from `GRADLE_USER_HOME` (default `~/.gradle`). It runs the same
probe in two fresh JVMs, first with default settings and then with
`-Xmx64m -XX:ActiveProcessorCount=1`. It needs no global `kotlinc` and runs no Gradle tasks.

To compare with `4bd0cd593f281e841dda1b711f380257253cdc49`, build the CLI distribution
at that revision in a separate checkout. Run this checkout's script against both classpaths.
Quote the wildcard so the script receives the whole classpath as one argument.

```sh
baseline=/path/to/baseline/hopi-cli/build/install/hopi-cli/lib
candidate="$PWD/hopi-cli/build/install/hopi-cli/lib"
benchmark/bridge/run.sh "$baseline/*"
benchmark/bridge/run.sh "$candidate/*"
```

The argument can also be a `lib` directory or a colon-separated classpath such as
`"$classes:$baseline/*"` for an isolated build. With no argument, the script uses
`HOPI_CLI_LIB` or the local CLI installation.

The probe runs 12 sequential `BridgeSession` readers per command over in-memory connections.
Each sends `hello` and a tail request against an empty store. The transport returns EOF after
the reader has handled both commands and the writer has sent `hello`. Further writes fail.
The probe joins the actual writer threads with a shared two-second observation window per
group. It reads each store's private `listeners` list by reflection under the store's
`lock` so it can count subscriptions consistently on both versions.
It then adds one analytics event and counts attempts to write to the disconnected clients.
These are resource counts. They do not estimate heap bytes or idle CPU time.

Both JVM configurations gave the same counts on JDK 17.0.13. Each row covers 12 disconnects.

| Version | Observation | Live writers | Listeners | Connections closed | Writes after EOF |
| --- | --- | ---: | ---: | ---: | ---: |
| Both | `logs.tail` control | 0 | 0 | 12 | 0 |
| Baseline | `events.tail` before the event | 12 | 12 | 0 | 0 |
| Baseline | After the event | 0 | 0 | 12 | 12 |
| Fixed | `events.tail` before the event | 0 | 0 | 12 | 0 |
| Fixed | After the event | 0 | 0 | 12 | 0 |

The regression tests also cover a half-close with queued events, a failed write and an
unavailable runtime. They check that a live queue overflow can still interrupt a blocked
write after the reader exits, both during backlog replay and during live delivery. The
tests synchronise on connection and thread completion, independently of the benchmark's
observation window.

```sh
./gradlew :hopi-core:jvmTest --tests '*EventsBridgeSessionTest'
```
